package com.intra.sqlconsole.features.admin;

import com.intra.sqlconsole.features.auth.UserRepository;
import com.intra.sqlconsole.features.executor.ExecutionController;
import com.intra.sqlconsole.features.executor.ExecutionRepository;
import com.intra.sqlconsole.features.maintenance.AuditRetentionService;
import com.intra.sqlconsole.platform.config.AppConfig;
import com.intra.sqlconsole.platform.db.Db;
import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.http.HttpSupport;
import com.intra.sqlconsole.platform.http.Request;
import com.intra.sqlconsole.platform.http.Response;
import com.intra.sqlconsole.platform.log.StructuredLogger;
import com.intra.sqlconsole.platform.validation.Validator;
import java.util.Map;

public final class AdminController {

    private final AdminService service;
    private final AuditRetentionService retention;
    private final AppConfig config;
    private final StructuredLogger logger;

    public AdminController(AdminService service, AuditRetentionService retention,
                           AppConfig config, StructuredLogger logger) {
        this.service = service;
        this.retention = retention;
        this.config = config;
        this.logger = logger;
    }

    public Response users(Request req) {
        int page = Validator.positiveInt(req.query("page", "1"), "page", 1, 100000);
        int size = Validator.positiveInt(req.query("size", "20"), "size", 20, 100);
        return Response.ok(UserRepository.list(page, size, req.query("keyword", null)).asMap());
    }

    public Response createUser(Request req) {
        return Response.created(service.createUser(HttpSupport.body(req), req.username()));
    }

    public Response updateUser(Request req, String username) {
        return Response.ok(service.updateUser(username, HttpSupport.body(req), req.username()));
    }

    public Response resetPassword(Request req, String username) {
        return Response.ok(service.resetPassword(username, HttpSupport.body(req)));
    }

    public Response disableUser(Request req, String username) {
        return Response.ok(service.disableUser(username, req.username()));
    }

    public Response logs(Request req) {
        ExecutionRepository.LogQuery q = ExecutionController.LogQueryParser.parse(req);
        Db.Page page = ExecutionRepository.list(q);
        ExecutionController.logListed(logger, "all", q, page);
        return Response.ok(page.asMap());
    }

    /**
     * 归档记录查询：归档不删除数据，这里让管理员无需连库就能查 APP_EXEC_LOG_ARCHIVE。
     * 筛选条件与热表列表一致，额外支持按记录 ID 精确查找。
     */
    public Response archiveLogs(Request req) {
        ExecutionRepository.LogQuery q = ExecutionController.LogQueryParser.parse(req);
        Db.Page page = ExecutionRepository.listArchive(q);
        logger.info("archive_logs_listed", StructuredLogger.fields(
                "scope", "archive",
                "username", req.username() == null ? "-" : req.username(),
                "total", page.total,
                "returned", page.rows.size(),
                "page", q.page,
                "size", q.size));
        return Response.ok(page.asMap());
    }

    /** 导出全量审计记录为 CSV（筛选条件与列表一致）。 */
    public Response exportLogs(Request req) {
        ExecutionRepository.LogQuery q = ExecutionController.LogQueryParser.parseFilters(req);
        return ExecutionController.exportCsv(q,
                config.getInt("audit.export.max.rows", 5000), "all", logger);
    }

    public Response stats(Request req) {
        ExecutionRepository.StatsQuery q = new ExecutionRepository.StatsQuery();
        q.range = req.query("range", "week");
        q.from = req.query("from", null);
        q.to = req.query("to", null);
        q.top = Validator.positiveInt(req.query("top", "8"), "top", 8, 50);
        return Response.ok(ExecutionRepository.stats(q));
    }

    /** 手动触发一次审计归档；{@code ?days=N} 可临时覆盖保留天数（0 表示全部归档）。 */
    public Response archiveAudit(Request req) {
        Integer days = null;
        String raw = req.query("days", null);
        if (raw != null && !raw.trim().isEmpty()) {
            try {
                int v = Integer.parseInt(raw.trim());
                if (v < 0 || v > 3650) {
                    throw AppException.validation("days 必须在 0-3650 之间");
                }
                days = v;
            } catch (NumberFormatException e) {
                throw AppException.validation("days 必须为整数");
            }
        }
        return Response.ok(retention.runOnce(days));
    }
}
