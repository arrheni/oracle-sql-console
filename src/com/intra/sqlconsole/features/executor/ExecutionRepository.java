package com.intra.sqlconsole.features.executor;

import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import com.intra.sqlconsole.platform.db.Db;
import com.intra.sqlconsole.platform.util.Csv;
import com.intra.sqlconsole.platform.util.Texts;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ExecutionRepository {

    private ExecutionRepository() {}

    public static final class LogQuery {
        public String username;
        public String status;
        public String type;
        public String dbName;
        public String from;
        public String to;
        public String keyword;
        /** 精确按记录 ID 筛选；null 表示不过滤。 */
        public Long logId;
        public int page = 1;
        public int size = 20;
    }

    private static final String COLUMNS =
            "LOG_ID, USERNAME, DB_NAME, SQL_PREVIEW, SQL_TYPES, STATEMENT_COUNT, EXEC_STATUS, " +
            "AFFECTED_ROWS, ERROR_MESSAGE, CLIENT_IP, REQUEST_ID, STARTED_AT, FINISHED_AT, DURATION_MS";

    /** 导出比列表多取 SQL_TEXT：审计留档需要完整语句，而不是 4000 字节的预览。 */
    private static final String EXPORT_COLUMNS = COLUMNS + ", SQL_TEXT";

    /** 归档列表多带一个 ARCHIVED_AT，便于按归档时间核对。 */
    private static final String ARCHIVE_COLUMNS = COLUMNS + ", ARCHIVED_AT";

    private static final String DETAIL_COLUMNS =
            "LOG_ID, USERNAME, DB_NAME, SQL_TEXT, SQL_PREVIEW, SQL_TYPES, EXEC_STATUS, " +
            "AFFECTED_ROWS, ERROR_MESSAGE, CLIENT_IP, REQUEST_ID, STARTED_AT, FINISHED_AT, DURATION_MS";

    /** 写入初始审计行（RUNNING / SUCCESS / FAILED / BLOCKED），返回记录 ID。 */
    public static long insertLog(Connection c, String username, String dbName, String sqlText,
                                 String sqlTypes, int statementCount, String status, int affectedRows,
                                 String errorMessage, String clientIp, String requestId, long durationMs) {
        // SQL_PREVIEW / ERROR_MESSAGE 是 VARCHAR2(n BYTE)：必须按字节截断，按字符截断遇到中文会 ORA-12899。
        String preview = Texts.truncateBytes(sqlText == null ? "" : sqlText, 4000);
        String error = Texts.truncateBytes(errorMessage, 3900);
        // SQL_TEXT（CLOB）必须放在最后一个绑定参数：Oracle 不允许在 LONG/LOB 列之后
        // 再出现扩展的非 LONG 绑定数据，否则报 ORA-24816，审计写不进去就会拒绝执行。
        Db.update(c,
                "INSERT INTO APP_EXEC_LOG (LOG_ID, USERNAME, DB_NAME, SQL_PREVIEW, SQL_TYPES, " +
                "STATEMENT_COUNT, EXEC_STATUS, AFFECTED_ROWS, ERROR_MESSAGE, CLIENT_IP, REQUEST_ID, " +
                "STARTED_AT, FINISHED_AT, DURATION_MS, SQL_TEXT) " +
                "VALUES (APP_EXEC_LOG_SEQ.NEXTVAL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, SYSTIMESTAMP, SYSTIMESTAMP, ?, ?)",
                username, trim(dbName, 64), preview, sqlTypes, statementCount, status, affectedRows, error,
                trim(clientIp, 64), trim(requestId, 64), durationMs,
                new Db.ClobValue(sqlText == null ? "" : sqlText));
        Map<String, Object> row = Db.one(c,
                "SELECT LOG_ID FROM APP_EXEC_LOG WHERE REQUEST_ID = ?", trim(requestId, 64));
        return row == null ? 0 : ((Number) row.get("log_id")).longValue();
    }

    /** 目标库事务结束后回填最终状态到元数据库。 */
    public static void finishLog(long logId, String status, int affectedRows, String error, long durationMs) {
        if (logId <= 0) {
            return;
        }
        Connection c = Db.borrow();
        try {
            Db.update(c, "UPDATE APP_EXEC_LOG SET EXEC_STATUS = ?, AFFECTED_ROWS = ?, ERROR_MESSAGE = ?, " +
                    "FINISHED_AT = SYSTIMESTAMP, DURATION_MS = ? WHERE LOG_ID = ?",
                    status, affectedRows, Texts.truncateBytes(error, 3900),
                    durationMs, logId);
        } finally {
            Db.release(c);
        }
    }

    /**
     * 按 ID 取完整记录：热表优先，未命中时回退归档表。
     *
     * <p>归档后前端点「查看」不能 404——记录只是搬到了 APP_EXEC_LOG_ARCHIVE，原文仍在。
     * 命中归档表时补一个 {@code archived=true} 标记，供界面提示来源。
     */
    public static Map<String, Object> findById(long id) {
        Map<String, Object> row = findOne(id, "APP_EXEC_LOG");
        if (row == null) {
            row = findOne(id, "APP_EXEC_LOG_ARCHIVE");
            if (row != null) {
                row.put("archived", true);
            }
        }
        return row;
    }

    private static Map<String, Object> findOne(long id, String table) {
        Connection c = Db.borrow();
        try {
            // table 只来自上面两处内部常量，不接收外部输入；ID 走绑定参数
            return Db.one(c, "SELECT " + DETAIL_COLUMNS + " FROM " + table + " WHERE LOG_ID = ?", id);
        } finally {
            Db.release(c);
        }
    }

    public static Db.Page list(LogQuery q) {
        List<Object> params = new ArrayList<>();
        String base = "SELECT " + COLUMNS + " FROM APP_EXEC_LOG" + where(q, params);
        Connection c = Db.borrow();
        try {
            return Db.paged(c, base, " ORDER BY STARTED_AT DESC, LOG_ID DESC",
                    q.page, q.size, params.toArray());
        } finally {
            Db.release(c);
        }
    }

    /** 归档表查询：与热表同样的筛选条件，多返回 ARCHIVED_AT 列。 */
    public static Db.Page listArchive(LogQuery q) {
        List<Object> params = new ArrayList<>();
        String base = "SELECT " + ARCHIVE_COLUMNS + " FROM APP_EXEC_LOG_ARCHIVE" + where(q, params);
        Connection c = Db.borrow();
        try {
            return Db.paged(c, base, " ORDER BY STARTED_AT DESC, LOG_ID DESC",
                    q.page, q.size, params.toArray());
        } finally {
            Db.release(c);
        }
    }

    /** 列表、导出与归档共用的筛选条件，避免多处条件写法漂移。 */
    private static String where(LogQuery q, List<Object> params) {
        StringBuilder base = new StringBuilder(" WHERE 1=1");
        if (q.logId != null) {
            base.append(" AND LOG_ID = ?");
            params.add(q.logId);
        }
        if (q.username != null && !q.username.isEmpty()) {
            base.append(" AND USERNAME = ?");
            params.add(q.username);
        }
        if (q.dbName != null && !q.dbName.isEmpty()) {
            base.append(" AND DB_NAME = ?");
            params.add(q.dbName);
        }
        if (q.status != null && !q.status.isEmpty()) {
            base.append(" AND EXEC_STATUS = ?");
            params.add(q.status.toUpperCase());
        }
        if (q.type != null && !q.type.isEmpty()) {
            base.append(" AND INSTR(UPPER(SQL_TYPES), UPPER(?)) > 0");
            params.add(q.type.toUpperCase());
        }
        if (q.from != null && !q.from.isEmpty()) {
            base.append(" AND STARTED_AT >= ?");
            params.add(toTimestamp(q.from, false));
        }
        if (q.to != null && !q.to.isEmpty()) {
            base.append(" AND STARTED_AT < ?");
            params.add(toTimestamp(q.to, true));
        }
        if (q.keyword != null && !q.keyword.isEmpty()) {
            base.append(" AND UPPER(SQL_PREVIEW) LIKE UPPER(?) ESCAPE '\\'");
            params.add("%" + escapeLike(q.keyword) + "%");
        }
        return base.toString();
    }

    /**
     * 导出用查询：与列表同样的筛选条件，但取完整 SQL 原文（SQL_TEXT）并一次性取回最多 limit 行。
     *
     * <p>不做分页（前端一次性下载），用 {@code ROWNUM <= ?} 兜住上限，避免无界结果集把内存打满。
     * 导出走的是普通查询，CLOB 由 {@link Db#jdbcValue} 读成字符串，不涉及绑定顺序问题。
     */
    public static List<Map<String, Object>> exportRows(LogQuery q, int limit) {
        List<Object> params = new ArrayList<>();
        String base = "SELECT " + EXPORT_COLUMNS + " FROM APP_EXEC_LOG" + where(q, params);
        params.add((long) Math.max(1, limit));
        Connection c = Db.borrow();
        try {
            return Db.list(c, "SELECT * FROM (" + base
                    + " ORDER BY STARTED_AT DESC, LOG_ID DESC) WHERE ROWNUM <= ?", params.toArray());
        } finally {
            Db.release(c);
        }
    }

    /** 导出 CSV：UTF-8 BOM + 全字段加引号，文本列做公式注入防护。 */
    public static String exportCsv(List<Map<String, Object>> rows) {
        List<String> header = Arrays.asList("记录ID", "用户", "数据库", "语句类型", "状态", "影响行数",
                "耗时(ms)", "来源IP", "请求号", "开始时间", "结束时间", "错误信息", "SQL");
        List<List<String>> body = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            body.add(Arrays.asList(
                    Csv.cell(text(row.get("log_id")), false),
                    Csv.cell(text(row.get("username"))),
                    Csv.cell(text(row.get("db_name"))),
                    Csv.cell(text(row.get("sql_types"))),
                    Csv.cell(text(row.get("exec_status"))),
                    Csv.cell(text(row.get("affected_rows")), false),
                    Csv.cell(text(row.get("duration_ms")), false),
                    Csv.cell(text(row.get("client_ip"))),
                    Csv.cell(text(row.get("request_id"))),
                    Csv.cell(text(row.get("started_at"))),
                    Csv.cell(text(row.get("finished_at"))),
                    Csv.cell(text(row.get("error_message"))),
                    Csv.cell(text(row.get("sql_text")))));
        }
        return Csv.build(header, body);
    }

    private static String text(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    public static Map<String, Object> stats() {
        return stats(new StatsQuery());
    }

    /** 统计查询条件：时间维度 + Top N 条数。 */
    public static final class StatsQuery {
        /** week / month / year / custom。 */
        public String range = "week";
        public String from;
        public String to;
        /** 按用户 / 按数据库列表最多返回多少行，其余折叠成「其他」。 */
        public int top = 8;
    }

    /** 统计时间窗：左闭右开 [from, to)，bucket 决定趋势分桶粒度。 */
    private static final class Window {
        final Timestamp from;
        final Timestamp to;
        final String bucket;
        final String label;

        Window(Timestamp from, Timestamp to, String bucket, String label) {
            this.from = from;
            this.to = to;
            this.bucket = bucket;
            this.label = label;
        }
    }

    public static Map<String, Object> stats(StatsQuery q) {
        Window win = resolveWindow(q);
        int top = Math.max(1, Math.min(q.top, 50));
        String where = " WHERE STARTED_AT >= ? AND STARTED_AT < ?";
        Object[] params = new Object[] { win.from, win.to };

        Connection c = Db.borrow();
        try {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("range", q.range);
            result.put("rangeLabel", win.label);
            result.put("from", win.from.toString());
            result.put("to", win.to.toString());
            result.put("bucket", win.bucket);

            Map<String, Object> sum = Db.one(c,
                    "SELECT COUNT(*) AS TOTAL,"
                            + " NVL(SUM(CASE WHEN EXEC_STATUS = 'SUCCESS' THEN 1 ELSE 0 END), 0) AS OK_CNT,"
                            + " NVL(SUM(CASE WHEN EXEC_STATUS = 'FAILED' THEN 1 ELSE 0 END), 0) AS FAIL_CNT,"
                            + " NVL(SUM(CASE WHEN EXEC_STATUS = 'BLOCKED' THEN 1 ELSE 0 END), 0) AS BLOCK_CNT,"
                            + " NVL(SUM(CASE WHEN EXEC_STATUS = 'RUNNING' THEN 1 ELSE 0 END), 0) AS RUN_CNT,"
                            + " NVL(SUM(CASE WHEN EXEC_STATUS = 'SUCCESS' THEN AFFECTED_ROWS ELSE 0 END), 0) AS ROWS_SUM,"
                            + " NVL(ROUND(AVG(CASE WHEN EXEC_STATUS = 'SUCCESS' THEN DURATION_MS END), 0), 0) AS AVG_MS,"
                            + " COUNT(DISTINCT USERNAME) AS USER_CNT,"
                            + " COUNT(DISTINCT DB_NAME) AS DB_CNT"
                            + " FROM APP_EXEC_LOG" + where, params);

            long total = num(sum, "total");
            long ok = num(sum, "ok_cnt");
            long fail = num(sum, "fail_cnt");
            long blocked = num(sum, "block_cnt");
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("total", total);
            summary.put("success", ok);
            summary.put("failed", fail);
            summary.put("blocked", blocked);
            summary.put("running", num(sum, "run_cnt"));
            summary.put("affectedRows", num(sum, "rows_sum"));
            summary.put("avgDurationMs", num(sum, "avg_ms"));
            summary.put("activeUsers", num(sum, "user_cnt"));
            summary.put("activeDatabases", num(sum, "db_cnt"));
            summary.put("successRate", total == 0 ? 0 : Math.round(ok * 1000.0 / total) / 10.0);
            summary.put("totalUsers", Db.count(c, "SELECT COUNT(*) AS N FROM APP_USERS"));
            result.put("summary", summary);
            // 兼容旧字段：早期前端与测试直接读顶层 success/failed/blocked/totalUsers/activeUsers
            result.put("success", ok);
            result.put("failed", fail);
            result.put("blocked", blocked);
            result.put("totalUsers", summary.get("totalUsers"));
            result.put("activeUsers", summary.get("activeUsers"));

            result.put("byType", byType(c, where, params));
            result.put("trend", trend(c, where, params, win.bucket));
            long rowsSum = num(sum, "rows_sum");
            result.put("byUser", ranking(c, where, params, "USERNAME", "username", top, total, rowsSum));
            result.put("byDatabase", ranking(c, where, params, "DB_NAME", "db_name", top, total, rowsSum));
            return result;
        } finally {
            Db.release(c);
        }
    }

    /** 各语句类型次数：SQL_TYPES 是逗号拼接的多类型列表，用 INSTR 做包含匹配。 */
    private static List<Map<String, Object>> byType(Connection c, String where, Object[] params) {
        Map<String, Object> row = Db.one(c,
                "SELECT NVL(SUM(CASE WHEN INSTR(UPPER(NVL(SQL_TYPES, '')), 'SELECT') > 0 THEN 1 ELSE 0 END), 0) AS SELECT_CNT,"
                        + " NVL(SUM(CASE WHEN INSTR(UPPER(NVL(SQL_TYPES, '')), 'INSERT') > 0 THEN 1 ELSE 0 END), 0) AS INSERT_CNT,"
                        + " NVL(SUM(CASE WHEN INSTR(UPPER(NVL(SQL_TYPES, '')), 'UPDATE') > 0 THEN 1 ELSE 0 END), 0) AS UPDATE_CNT,"
                        + " NVL(SUM(CASE WHEN INSTR(UPPER(NVL(SQL_TYPES, '')), 'DELETE') > 0 THEN 1 ELSE 0 END), 0) AS DELETE_CNT"
                        + " FROM APP_EXEC_LOG" + where, params);
        List<Map<String, Object>> items = new ArrayList<>();
        appendType(items, "SELECT", num(row, "select_cnt"));
        appendType(items, "INSERT", num(row, "insert_cnt"));
        appendType(items, "UPDATE", num(row, "update_cnt"));
        appendType(items, "DELETE", num(row, "delete_cnt"));
        return items;
    }

    private static void appendType(List<Map<String, Object>> items, String type, long cnt) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", type);
        item.put("cnt", cnt);
        items.add(item);
    }

    /** 趋势分桶：按天或按月聚合，只返回有数据的桶，前端负责补齐空桶。 */
    private static List<Map<String, Object>> trend(Connection c, String where, Object[] params, String bucket) {
        String fmt = "month".equals(bucket) ? "YYYY-MM" : "YYYY-MM-DD";
        List<Map<String, Object>> rows = Db.list(c,
                "SELECT TO_CHAR(STARTED_AT, '" + fmt + "') AS BUCKET,"
                        + " COUNT(*) AS TOTAL,"
                        + " NVL(SUM(CASE WHEN EXEC_STATUS = 'SUCCESS' THEN 1 ELSE 0 END), 0) AS OK_CNT,"
                        + " NVL(SUM(CASE WHEN EXEC_STATUS = 'FAILED' THEN 1 ELSE 0 END), 0) AS FAIL_CNT,"
                        + " NVL(SUM(CASE WHEN EXEC_STATUS = 'BLOCKED' THEN 1 ELSE 0 END), 0) AS BLOCK_CNT"
                        + " FROM APP_EXEC_LOG" + where
                        + " GROUP BY TO_CHAR(STARTED_AT, '" + fmt + "')"
                        + " ORDER BY BUCKET", params);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("bucket", String.valueOf(row.get("bucket")));
            item.put("total", num(row, "total"));
            item.put("success", num(row, "ok_cnt"));
            item.put("failed", num(row, "fail_cnt"));
            item.put("blocked", num(row, "block_cnt"));
            items.add(item);
        }
        return items;
    }

    /**
     * 排行榜：只取 Top N，其余折叠为「其他」，避免用户/库很多时页面被长表格撑爆。
     * 返回 items（Top N）+ distinct（总条目数）+ others（被折叠的条目数与次数）。
     */
    private static Map<String, Object> ranking(Connection c, String where, Object[] params,
                                               String column, String alias, int top,
                                               long total, long totalRows) {
        Object[] withTop = new Object[params.length + 1];
        System.arraycopy(params, 0, withTop, 0, params.length);
        withTop[params.length] = (long) top;
        List<Map<String, Object>> rows = Db.list(c,
                "SELECT * FROM ("
                        + " SELECT " + column + " AS NAME,"
                        + " COUNT(*) AS TOTAL,"
                        + " NVL(SUM(CASE WHEN EXEC_STATUS = 'SUCCESS' THEN 1 ELSE 0 END), 0) AS OK_CNT,"
                        + " NVL(SUM(CASE WHEN EXEC_STATUS = 'FAILED' THEN 1 ELSE 0 END), 0) AS FAIL_CNT,"
                        + " NVL(SUM(CASE WHEN EXEC_STATUS = 'BLOCKED' THEN 1 ELSE 0 END), 0) AS BLOCK_CNT,"
                        + " NVL(SUM(CASE WHEN EXEC_STATUS = 'SUCCESS' THEN AFFECTED_ROWS ELSE 0 END), 0) AS ROWS_SUM"
                        + " FROM APP_EXEC_LOG" + where
                        + " GROUP BY " + column
                        + " ORDER BY COUNT(*) DESC, " + column
                        + ") WHERE ROWNUM <= ?", withTop);
        long distinct = Db.count(c,
                "SELECT COUNT(DISTINCT " + column + ") AS N FROM APP_EXEC_LOG" + where, params);

        List<Map<String, Object>> items = new ArrayList<>();
        long shownTotal = 0;
        long shownRows = 0;
        for (Map<String, Object> row : rows) {
            Object rawName = row.get("name");
            long cnt = num(row, "total");
            long rowsSum = num(row, "rows_sum");
            shownTotal += cnt;
            shownRows += rowsSum;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put(alias, rawName == null ? "-" : String.valueOf(rawName));
            item.put("cnt", cnt);
            item.put("success", num(row, "ok_cnt"));
            item.put("failed", num(row, "fail_cnt"));
            item.put("blocked", num(row, "block_cnt"));
            item.put("rows", rowsSum);
            item.put("share", total == 0 ? 0 : Math.round(cnt * 1000.0 / total) / 10.0);
            items.add(item);
        }

        Map<String, Object> others = new LinkedHashMap<>();
        others.put("count", Math.max(0, distinct - items.size()));
        others.put("cnt", Math.max(0, total - shownTotal));
        others.put("rows", Math.max(0, totalRows - shownRows));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("distinct", distinct);
        body.put("others", others);
        body.put("top", top);
        return body;
    }

    /**
     * 把早于 keepDays 的审计记录分批搬迁到 APP_EXEC_LOG_ARCHIVE，让热表体积保持可控。
     *
     * <p>每批先 {@code INSERT ... SELECT} 再 {@code DELETE}，同一事务内提交，并按 LOG_ID
     * 精确定位，不会误删本批之外的数据。单次最多处理 maxBatches 批，剩余留待下次运行，
     * 避免一次归档占住过多 undo / 锁时间。
     *
     * <p>SQL_TEXT 是 CLOB，但这里走的是 {@code INSERT ... SELECT}，没有绑定参数，
     * 不存在 ORA-24816 的绑定顺序问题。
     *
     * @param keepDays    保留最近多少天；0 表示全部归档
     * @param batchSize   每批条数，上限 500（Oracle IN 列表上限 1000）
     * @param maxBatches  单次最多处理多少批
     * @return cutoff / archived / batches / truncated
     */
    public static Map<String, Object> archiveOlderThan(int keepDays, int batchSize, int maxBatches) {
        int keep = Math.max(0, keepDays);
        int batch = Math.max(1, Math.min(batchSize, 500));
        int max = Math.max(1, maxBatches);
        Timestamp cutoff = Timestamp.valueOf(LocalDateTime.now().minusDays(keep));
        long moved = 0;
        int batches = 0;

        Connection c = Db.borrow();
        try {
            boolean autoCommit;
            try {
                autoCommit = c.getAutoCommit();
                c.setAutoCommit(false);
            } catch (SQLException e) {
                throw new AppException(ErrorCode.DB_ERROR, "无法开启归档事务：" + e.getMessage(), e);
            }
            try {
                while (batches < max) {
                    List<Map<String, Object>> idRows = Db.list(c,
                            "SELECT LOG_ID FROM (SELECT LOG_ID FROM APP_EXEC_LOG WHERE STARTED_AT < ?"
                                    + " ORDER BY LOG_ID) WHERE ROWNUM <= ?",
                            cutoff, (long) batch);
                    if (idRows.isEmpty()) {
                        break;
                    }
                    List<Object> ids = new ArrayList<>();
                    for (Map<String, Object> row : idRows) {
                        Object v = row.get("log_id");
                        if (v instanceof Number) {
                            ids.add(((Number) v).longValue());
                        }
                    }
                    if (ids.isEmpty()) {
                        break;
                    }
                    String in = placeholders(ids.size());
                    Db.update(c,
                            "INSERT INTO APP_EXEC_LOG_ARCHIVE (LOG_ID, USERNAME, DB_NAME, SQL_TEXT, SQL_PREVIEW, "
                                    + "SQL_TYPES, STATEMENT_COUNT, EXEC_STATUS, AFFECTED_ROWS, ERROR_MESSAGE, "
                                    + "CLIENT_IP, REQUEST_ID, STARTED_AT, FINISHED_AT, DURATION_MS, ARCHIVED_AT) "
                                    + "SELECT LOG_ID, USERNAME, DB_NAME, SQL_TEXT, SQL_PREVIEW, SQL_TYPES, "
                                    + "STATEMENT_COUNT, EXEC_STATUS, AFFECTED_ROWS, ERROR_MESSAGE, CLIENT_IP, "
                                    + "REQUEST_ID, STARTED_AT, FINISHED_AT, DURATION_MS, SYSTIMESTAMP "
                                    + "FROM APP_EXEC_LOG WHERE LOG_ID IN (" + in + ")",
                            ids.toArray());
                    Db.update(c, "DELETE FROM APP_EXEC_LOG WHERE LOG_ID IN (" + in + ")", ids.toArray());
                    c.commit();
                    moved += ids.size();
                    batches++;
                }
            } catch (SQLException e) {
                rollbackQuietly(c);
                throw new AppException(ErrorCode.DB_ERROR, "审计归档失败：" + e.getMessage(), e);
            } catch (RuntimeException e) {
                rollbackQuietly(c);
                throw e;
            } finally {
                try {
                    c.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // 连接已坏，release 时会被丢弃
                }
            }
        } finally {
            Db.release(c);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cutoff", cutoff.toString());
        result.put("archived", moved);
        result.put("batches", batches);
        result.put("truncated", batches >= max);
        return result;
    }

    private static void rollbackQuietly(Connection c) {
        try {
            c.rollback();
        } catch (SQLException ignored) {
            // 回滚失败无需处理，连接会在 release 时被丢弃
        }
    }

    private static String placeholders(int n) {
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('?');
        }
        return sb.toString();
    }

    private static long num(Map<String, Object> row, String key) {
        if (row == null) {
            return 0;
        }
        Object v = row.get(key);
        return v instanceof Number ? ((Number) v).longValue() : 0;
    }

    /**
     * 解析统计时间窗：本周（周一起）/ 本月 / 本年 / 自定义。
     * 自定义缺省结束日期时取今天；跨度过长时趋势自动降为按月，避免几百个日桶。
     */
    private static Window resolveWindow(StatsQuery q) {
        String range = q.range == null ? "week" : q.range.trim().toLowerCase(java.util.Locale.ROOT);
        LocalDate today = LocalDate.now();
        LocalDate start;
        LocalDate end;
        String label;
        if ("month".equals(range)) {
            start = today.withDayOfMonth(1);
            end = start.plusMonths(1);
            label = "本月（" + start + " 起）";
        } else if ("year".equals(range)) {
            start = today.withDayOfYear(1);
            end = start.plusYears(1);
            label = "本年（" + start.getYear() + " 年）";
        } else if ("custom".equals(range)) {
            if (q.from == null || q.from.trim().isEmpty()) {
                throw AppException.validation("自定义统计必须提供开始日期");
            }
            start = toTimestamp(q.from, false).toLocalDateTime().toLocalDate();
            end = (q.to == null || q.to.trim().isEmpty())
                    ? today.plusDays(1) : toTimestamp(q.to, true).toLocalDateTime().toLocalDate();
            if (!end.isAfter(start)) {
                throw AppException.validation("结束日期不能早于开始日期");
            }
            label = "自定义（" + start + " 至 " + end.minusDays(1) + "）";
        } else if ("week".equals(range)) {
            start = today.with(java.time.DayOfWeek.MONDAY);
            end = start.plusWeeks(1);
            label = "本周（" + start + " 起）";
        } else {
            throw AppException.validation("统计维度仅支持 week / month / year / custom");
        }
        long days = java.time.temporal.ChronoUnit.DAYS.between(start, end);
        String bucket = days > 62 ? "month" : "day";
        return new Window(Timestamp.valueOf(start.atStartOfDay()),
                Timestamp.valueOf(end.atStartOfDay()), bucket, label);
    }

    private static Timestamp toTimestamp(String raw, boolean endOfPeriod) {
        try {
            String s = raw.trim().replace('Z', ' ').replace('T', ' ');
            LocalDateTime dt;
            if (s.length() == 10) {
                dt = LocalDate.parse(s).atStartOfDay();
                if (endOfPeriod) {
                    dt = dt.plusDays(1);
                }
            } else if (s.length() == 16 || s.length() == 19) {
                dt = LocalDateTime.parse(s);
            } else {
                dt = LocalDateTime.parse(s.substring(0, 19));
            }
            return Timestamp.valueOf(dt);
        } catch (Exception e) {
            throw AppException.validation("时间格式应为 yyyy-MM-dd 或 yyyy-MM-ddTHH:mm:ss");
        }
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String trim(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() > max ? s.substring(0, max) : s;
    }
}
