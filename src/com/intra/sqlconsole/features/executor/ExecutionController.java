package com.intra.sqlconsole.features.executor;

import com.intra.sqlconsole.platform.config.AppConfig;
import com.intra.sqlconsole.platform.config.AppConfig.DbSpec;
import com.intra.sqlconsole.platform.db.Db;
import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import com.intra.sqlconsole.platform.http.HttpSupport;
import com.intra.sqlconsole.platform.http.Request;
import com.intra.sqlconsole.platform.http.Response;
import com.intra.sqlconsole.platform.log.StructuredLogger;
import com.intra.sqlconsole.platform.validation.Validator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ExecutionController {

    private final ExecutionService service;
    private final AppConfig config;
    private final StructuredLogger logger;

    public ExecutionController(ExecutionService service, AppConfig config, StructuredLogger logger) {
        this.service = service;
        this.config = config;
        this.logger = logger;
    }

    /** 供前端渲染目标数据库下拉框。 */
    public Response databases(Request req) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (DbSpec spec : config.targets().values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", spec.name);
            item.put("label", spec.label);
            items.add(item);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("default", config.defaultTarget().name);
        body.put("items", items);
        // 查询分页参数下发给前端，翻页与提示文案保持一致
        body.put("queryPageSize", queryPageSize());
        body.put("queryMaxRows", maxRows());
        // UPDATE / DELETE 行数阈值：前端提示与服务端强制校验用同一个值
        body.put("maxWriteRows", service.maxWriteRows());
        return Response.ok(body);
    }

    private int maxRows() {
        return Math.max(1, config.getInt("query.max.rows", 2000));
    }

    private int queryPageSize() {
        return Math.min(Math.max(1, config.getInt("query.page.size", 200)), maxRows());
    }

    @SuppressWarnings("unchecked")
    public Response execute(Request req) {
        Map<String, Object> body = HttpSupport.body(req);
        String sql = Validator.str(body, "sql", config.getInt("limits.sql.max.chars", 8000));
        Object rawDb = body.get("db");
        String dbName = rawDb instanceof String && !((String) rawDb).trim().isEmpty()
                ? ((String) rawDb).trim() : config.defaultTarget().name;
        int page = intValue(body.get("page"), "page", 1, 100000);
        int pageSize = intValue(body.get("pageSize"), "pageSize", queryPageSize(), maxRows());
        Map<String, Object> result = service.execute(req.username(), dbName, sql,
                req.clientIp, req.requestId, page, pageSize);
        return Response.ok(result);
    }

    /** 查询翻页参数：允许缺省，同时防止越界（pageSize 受 query.max.rows 限制）。 */
    private static int intValue(Object raw, String name, int def, int max) {
        if (raw == null) {
            return def;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return def;
        }
        try {
            int value = Integer.parseInt(text);
            if (value < 1 || value > max) {
                throw AppException.validation(name + " 必须在 1-" + max + " 之间");
            }
            return value;
        } catch (NumberFormatException e) {
            throw AppException.validation(name + " 必须为整数");
        }
    }

    public Response myLogs(Request req) {
        ExecutionRepository.LogQuery q = LogQueryParser.parse(req);
        q.username = req.username();
        Db.Page page = ExecutionRepository.list(q);
        logListed(logger, "self", q, page);
        return Response.ok(page.asMap());
    }

    /** 导出本人执行记录为 CSV（筛选条件与列表完全一致）。 */
    public Response exportLogs(Request req) {
        ExecutionRepository.LogQuery q = LogQueryParser.parseFilters(req);
        q.username = req.username();
        return exportCsv(q, config.getInt("audit.export.max.rows", 5000), "self", logger);
    }

    /**
     * 导出审计记录为 CSV 文本响应。
     *
     * <p>用 {@code Content-Disposition: attachment} 让浏览器直接下载；文件名只用 ASCII，
     * 避免不同浏览器对中文文件名的编码分歧。
     *
     * @param limit 单次最多导出行数，超出部分静默截断（前端会提示按条件缩小范围）
     */
    public static Response exportCsv(ExecutionRepository.LogQuery q, int limit,
                                     String scope, StructuredLogger logger) {
        java.util.List<Map<String, Object>> rows = ExecutionRepository.exportRows(q, limit);
        String csv = ExecutionRepository.exportCsv(rows);
        if (logger != null) {
            logger.info("logs_exported", StructuredLogger.fields(
                    "scope", scope,
                    "username", q.username == null ? "-" : q.username,
                    "rows", rows.size(),
                    "limit", limit,
                    "filters", describe(q)));
        }
        String name = "exec-logs-" + scope + "-"
                + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date()) + ".csv";
        return Response.text(200, csv)
                .header("Content-Type", "text/csv; charset=utf-8")
                .header("Content-Disposition", "attachment; filename=\"" + name + "\"");
    }

    /**
     * 审计列表查询结果落一条日志：日志本身就能说明"确实 0 条"还是"被筛选条件过滤掉了"，
     * 不必再靠页面现象反推服务端发生了什么。
     */
    public static void logListed(StructuredLogger logger, String scope,
                                 ExecutionRepository.LogQuery q, Db.Page page) {
        if (logger == null) {
            return;
        }
        logger.info("logs_listed", StructuredLogger.fields(
                "scope", scope,
                "username", q.username == null ? "-" : q.username,
                "total", page.total,
                "returned", page.rows.size(),
                "page", q.page,
                "size", q.size,
                "filters", describe(q)));
    }

    private static String describe(ExecutionRepository.LogQuery q) {
        StringBuilder sb = new StringBuilder();
        append(sb, "status", q.status);
        append(sb, "type", q.type);
        append(sb, "db", q.dbName);
        append(sb, "from", q.from);
        append(sb, "to", q.to);
        append(sb, "keyword", q.keyword);
        return sb.length() == 0 ? "-" : sb.toString();
    }

    private static void append(StringBuilder sb, String key, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append('&');
        }
        sb.append(key).append('=').append(value);
    }

    public Response logDetail(Request req, long id) {
        Map<String, Object> row = ExecutionRepository.findById(id);
        if (row == null) {
            throw new AppException(ErrorCode.NOT_FOUND, "执行记录不存在");
        }
        if (!req.isAdmin() && !String.valueOf(row.get("username")).equals(req.username())) {
            throw new AppException(ErrorCode.FORBIDDEN, "无权查看他人的执行记录");
        }
        return Response.ok(row);
    }

    /** 供管理员接口复用，避免重复解析查询参数。 */
    public static final class LogQueryParser {
        public static ExecutionRepository.LogQuery parse(Request req) {
            ExecutionRepository.LogQuery q = parseFilters(req);
            q.page = Validator.positiveInt(req.query("page", "1"), "page", 1, 100000);
            q.size = Validator.positiveInt(req.query("size", "20"), "size", 20, 100);
            return q;
        }

        /** 只解析筛选条件（导出与归档查询不复用列表的 page/size 校验）。 */
        public static ExecutionRepository.LogQuery parseFilters(Request req) {
            ExecutionRepository.LogQuery q = new ExecutionRepository.LogQuery();
            String rawId = req.query("logId", null);
            if (rawId != null && !rawId.trim().isEmpty()) {
                try {
                    q.logId = Long.parseLong(rawId.trim());
                } catch (NumberFormatException e) {
                    throw AppException.validation("记录 ID 必须为数字");
                }
            }
            q.username = req.query("username", null);
            q.status = req.query("status", null);
            q.type = req.query("type", null);
            q.dbName = req.query("db", null);
            q.from = req.query("from", null);
            q.to = req.query("to", null);
            q.keyword = req.query("keyword", null);
            return q;
        }
    }
}
