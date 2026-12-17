package com.intra.sqlconsole.features.executor;

import com.intra.sqlconsole.platform.config.AppConfig;
import com.intra.sqlconsole.platform.config.AppConfig.DbSpec;
import com.intra.sqlconsole.platform.db.Db;
import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import com.intra.sqlconsole.platform.log.StructuredLogger;
import com.intra.sqlconsole.platform.util.Texts;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 数据补录执行：SQL 在用户选定的目标库事务中执行；审计先写元数据库（RUNNING），
 * 事务结束后回填 SUCCESS/FAILED。跨库无法使用单一本地事务，采用“审计先行”确保不漏记。
 * 单条 SELECT 走只读通道：不开写事务、结果按页返回，同样写入审计。
 */
public final class ExecutionService {

    private final AppConfig config;
    private final SqlGuard guard;
    private final int queryTimeout;
    /** 单次提交中 UPDATE / DELETE 允许变更的最大行数；<=0 表示不限制。 */
    private final int maxWriteRows;
    private final StructuredLogger logger;

    public ExecutionService(AppConfig config, StructuredLogger logger) {
        this.config = config;
        this.guard = new SqlGuard(
                config.getInt("limits.sql.max.chars", 8000),
                config.getInt("limits.sql.max.statements", 20),
                config.getBool("exec.block.tautology.where", true));
        this.queryTimeout = config.getInt("db.query.timeout.seconds", 30);
        this.maxWriteRows = config.getInt("exec.max.affected.rows", 50);
        this.logger = logger;
    }

    /** 供前端展示阈值提示，与服务端强制校验使用同一配置值。 */
    public int maxWriteRows() {
        return maxWriteRows;
    }

    public Map<String, Object> execute(String username, String dbName, String sql,
                                       String clientIp, String requestId) {
        return execute(username, dbName, sql, clientIp, requestId, 1, 200);
    }

    public Map<String, Object> execute(String username, String dbName, String sql,
                                       String clientIp, String requestId, int page, int pageSize) {
        DbSpec target = config.target(dbName);
        if (target == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "未知的数据库标识：" + dbName + "，可选：" + config.targets().keySet());
        }

        SqlGuard.Plan plan;
        try {
            plan = guard.analyze(sql);
        } catch (AppException e) {
            logAudit(username, dbName, sql == null ? "" : sql, "BLOCKED", "BLOCKED", 0,
                    e.getMessage(), clientIp, requestId, 0);
            throw e;
        }

        if (plan.isQuery()) {
            return query(username, target, plan, clientIp, requestId, page, pageSize);
        }

        long logId = logAudit(username, dbName, plan.fullText, "RUNNING", types(plan),
                plan.statements.size(), null, clientIp, requestId, 0);
        if (logId <= 0) {
            throw new AppException(ErrorCode.DB_ERROR, "无法写入审计记录，已拒绝执行");
        }

        long started = System.currentTimeMillis();
        Connection c = Db.borrow(dbName);
        boolean broken = false;
        try {
            c.setAutoCommit(false);
            int affected = 0;
            int writeRows = 0;
            for (SqlGuard.Statement statement : plan.statements) {
                int rows;
                try (Statement st = c.createStatement()) {
                    st.setQueryTimeout(queryTimeout);
                    rows = st.executeUpdate(statement.text);
                }
                affected += rows;
                if (!isMassWrite(statement.type)) {
                    continue;
                }
                writeRows += rows;
                // 逐条 + 累计双重判定：拆成多条小语句绕过单条阈值同样会被拦下
                if (maxWriteRows > 0 && (rows > maxWriteRows || writeRows > maxWriteRows)) {
                    throw new RowLimitExceeded(buildRowLimitMessage(statement, rows, writeRows), rows, writeRows);
                }
            }
            c.commit();
            long duration = System.currentTimeMillis() - started;
            ExecutionRepository.finishLog(logId, "SUCCESS", affected, null, duration);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", "SUCCESS");
            result.put("database", dbName);
            result.put("databaseLabel", target.label);
            result.put("statementCount", plan.statements.size());
            result.put("affectedRows", affected);
            result.put("requestId", requestId);
            // 审计记录主键，便于执行后直接确认记录已落库、按 ID 定位
            result.put("logId", logId);
            result.put("durationMs", duration);
            logger.info("sql_executed", StructuredLogger.fields(
                    "requestId", requestId, "username", username, "database", dbName,
                    "logId", logId,
                    "statements", plan.statements.size(), "rows", affected, "durationMs", duration));
            return result;
        } catch (RowLimitExceeded e) {
            rollbackQuietly(c);
            long duration = System.currentTimeMillis() - started;
            String message = e.getMessage();
            ExecutionRepository.finishLog(logId, "BLOCKED", 0, message, duration);
            logger.warn("sql_row_limit_blocked", StructuredLogger.fields(
                    "requestId", requestId, "username", username, "database", dbName,
                    "logId", logId, "limit", maxWriteRows,
                    "statementRows", e.statementRows, "totalWriteRows", e.totalWriteRows));
            throw new AppException(ErrorCode.ROW_LIMIT_EXCEEDED, message, e);
        } catch (SQLException e) {
            rollbackQuietly(c);
            // socket 读超时 / 断连后连接上可能残留未读完的协议数据，不能放回池里复用
            broken = Db.isConnectionBroken(e);
            String message = describe(e);
            long duration = System.currentTimeMillis() - started;
            ExecutionRepository.finishLog(logId, "FAILED", 0, message, duration);
            logger.warn("sql_rejected", StructuredLogger.fields(
                    "requestId", requestId, "username", username, "database", dbName,
                    "connectionDiscarded", broken,
                    "reason", preview(message)));
            throw new AppException(ErrorCode.SQL_EXEC_FAILED,
                    "SQL 执行失败，事务已回滚：" + preview(message), e);
        } finally {
            if (broken) {
                Db.discard(dbName, c);
            } else {
                Db.release(dbName, c);
            }
        }
    }

    private static boolean isMassWrite(String type) {
        return "UPDATE".equals(type) || "DELETE".equals(type);
    }

    private static void rollbackQuietly(Connection c) {
        try { c.rollback(); } catch (SQLException ignored) { }
    }

    /** 事务内判定超限：抛出前必须回滚，审计记 BLOCKED，不留任何已提交变更。 */
    private static final class RowLimitExceeded extends RuntimeException {
        private final int statementRows;
        private final int totalWriteRows;

        RowLimitExceeded(String message, int statementRows, int totalWriteRows) {
            super(message);
            this.statementRows = statementRows;
            this.totalWriteRows = totalWriteRows;
        }
    }

    private String buildRowLimitMessage(SqlGuard.Statement statement, int rows, int total) {
        StringBuilder sb = new StringBuilder();
        sb.append(statement.type).append(" 语句变更 ").append(rows).append(" 行");
        if (total > rows) {
            sb.append("（本次提交累计 ").append(total).append(" 行）");
        }
        sb.append("，超过单次允许的上限 ").append(maxWriteRows)
          .append(" 行，已阻断并回滚，请缩小 WHERE 范围或拆批处理：")
          .append(preview(statement.text));
        return sb.toString();
    }

    /** 只读查询：不开写事务、不提交，按页取数，返回列定义 + 行数组（同名列不会被覆盖）。 */
    private Map<String, Object> query(String username, DbSpec target, SqlGuard.Plan plan,
                                      String clientIp, String requestId, int page, int pageSize) {
        long logId = logAudit(username, target.name, plan.fullText, "RUNNING", "SELECT",
                plan.statements.size(), null, clientIp, requestId, 0);
        if (logId <= 0) {
            throw new AppException(ErrorCode.DB_ERROR, "无法写入审计记录，已拒绝执行");
        }
        long started = System.currentTimeMillis();
        Connection c = Db.borrow(target.name);
        boolean broken = false;
        try {
            QueryExecution.Result data = QueryExecution.run(c, plan.statements.get(0).text,
                    page, pageSize, queryTimeout);
            long duration = System.currentTimeMillis() - started;
            ExecutionRepository.finishLog(logId, "SUCCESS", data.rowCount(), null, duration);
            logger.info("sql_queried", StructuredLogger.fields(
                    "requestId", requestId, "username", username, "database", target.name,
                    "logId", logId, "page", page, "pageSize", pageSize,
                    "rows", data.rowCount(), "hasMore", data.hasMore, "durationMs", duration));

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", "SUCCESS");
            result.put("kind", "QUERY");
            result.put("database", target.name);
            result.put("databaseLabel", target.label);
            result.put("statementCount", plan.statements.size());
            result.put("columns", data.columns);
            result.put("rows", data.rows);
            result.put("rowCount", data.rowCount());
            result.put("hasMore", data.hasMore);
            result.put("page", page);
            result.put("pageSize", pageSize);
            // 查询不改数据，影响行数固定 0；审计里的 AFFECTED_ROWS 记录的是返回行数
            result.put("affectedRows", 0);
            result.put("requestId", requestId);
            result.put("logId", logId);
            result.put("durationMs", duration);
            return result;
        } catch (SQLException e) {
            broken = Db.isConnectionBroken(e);
            String message = describe(e);
            long duration = System.currentTimeMillis() - started;
            ExecutionRepository.finishLog(logId, "FAILED", 0, message, duration);
            logger.warn("sql_query_failed", StructuredLogger.fields(
                    "requestId", requestId, "username", username, "database", target.name,
                    "logId", logId, "connectionDiscarded", broken,
                    "reason", preview(message)));
            throw new AppException(ErrorCode.SQL_EXEC_FAILED,
                    "查询执行失败：" + preview(message), e);
        } finally {
            if (broken) {
                Db.discard(target.name, c);
            } else {
                Db.release(target.name, c);
            }
        }
    }

    private long logAudit(String username, String dbName, String sql, String status, String sqlTypes,
                          int statementCount, String error, String ip, String requestId, long duration) {
        Connection c = Db.borrow();
        try {
            return ExecutionRepository.insertLog(c, username, dbName, sql, sqlTypes, statementCount,
                    status, 0, error, ip, requestId, duration);
        } catch (Exception e) {
            logger.error("audit_write_failed", StructuredLogger.fields(
                    "requestId", requestId, "username", username, "database", dbName), e);
            return 0;
        } finally {
            Db.release(c);
        }
    }

    private static String types(SqlGuard.Plan plan) {
        StringBuilder sb = new StringBuilder();
        for (SqlGuard.Statement s : plan.statements) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(s.type);
        }
        return sb.toString();
    }

    private static String preview(String s) {
        String p = s.replaceAll("\\s+", " ").trim();
        return p.length() > 300 ? p.substring(0, 300) + "…" : p;
    }

    /**
     * 把驱动原始错误翻译成可操作的提示。
     * socket 读超时（IO 错误: Socket read timed out）最容易被误读成「SQL 有问题」，
     * 这里明确说明是等待数据库响应超时，并给出可调的配置项。
     */
    private String describe(SQLException e) {
        String raw = e.getMessage() == null ? "数据库执行失败" : e.getMessage();
        String message = raw;
        if (Db.isTimeout(e)) {
            int seconds = Math.max(1, Db.readTimeoutMs() / 1000);
            message = "等待数据库响应超时（已超过 " + seconds + " 秒没有返回）。"
                    + "大表或慢语句可调大 db.read.timeout.ms / db.query.timeout.seconds，"
                    + "或缩小 WHERE 范围、分批执行。原始错误：" + raw;
        }
        return Texts.truncateBytes(message, 3900);
    }
}
