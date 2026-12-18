package com.intra.sqlconsole.platform.http;

import com.intra.sqlconsole.AppServices;
import com.intra.sqlconsole.platform.db.Db;
import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import com.intra.sqlconsole.platform.log.StructuredLogger;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** HTTP 适配层：请求解析、认证/权限、路由分发、错误处理、静态托管。 */
public final class ApiRouter implements HttpHandler {

    private final AppServices app;
    private final Path webroot;
    private final String csrfHeader;
    private final String cookieName;

    public ApiRouter(AppServices app) {
        this.app = app;
        this.webroot = app.config.home().resolve("webroot");
        this.csrfHeader = app.config.get("security.csrf.header", "X-Requested-With");
        this.cookieName = app.config.get("security.cookie.name", "DSC_SESSION");
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        long started = System.currentTimeMillis();
        Request req = null;
        int status = 0;
        try {
            req = HttpSupport.read(ex, app.config.getInt("limits.body.max.bytes", 65536), csrfHeader,
                    app.config.trustedProxies());
            if ("/health".equals(req.path) || "/ready".equals(req.path)) {
                Response health = health(req.path);
                HttpSupport.write(ex, health);
                status = health.status;
                return;
            }
            if (!req.path.startsWith("/api/")) {
                status = HttpSupport.staticFile(ex, webroot, req.path);
                return;
            }
            Response response = route(req);
            HttpSupport.write(ex, response);
            status = response.status;
        } catch (Throwable t) {
            String rid = req == null ? java.util.UUID.randomUUID().toString() : req.requestId;
            Response error = HttpSupport.errorResponse(t, rid, app.logger, "request_failed");
            try {
                HttpSupport.write(ex, error);
                status = error.status;
            } catch (Exception writeError) {
                app.logger.error("response_write_failed",
                        StructuredLogger.fields("requestId", rid), writeError);
            }
        } finally {
            ex.close();
            if (req != null) {
                app.logger.info("request", StructuredLogger.fields(
                        "requestId", req.requestId,
                        "method", req.method,
                        "path", req.path,
                        "status", status,
                        "durationMs", System.currentTimeMillis() - started,
                        "username", req.username() == null ? "-" : req.username()));
            }
        }
    }

    private Response route(Request req) {
        if (!"/api/auth/login".equals(req.path)) {
            // 不只查内存 token：账号被禁用 / 删除 / 改角色后，旧 token 必须立刻失效
            req.session = app.sessionVerifier.verify(req.cookie(cookieName));
            if (req.session == null) {
                throw new AppException(ErrorCode.UNAUTHORIZED, "未登录、会话已过期或账号已被禁用，请重新登录");
            }
        }

        String p = req.path.toLowerCase(Locale.ROOT);
        String m = req.method;

        if ("/api/auth/login".equals(p) && "POST".equals(m)) return app.auth.login(req);
        if ("/api/auth/logout".equals(p) && "POST".equals(m)) return app.auth.logout(req);
        if ("/api/auth/change-password".equals(p) && "POST".equals(m)) return app.auth.changePassword(req);
        if ("/api/auth/me".equals(p) && "GET".equals(m)) return app.auth.me(req);
        if ("/api/databases".equals(p) && "GET".equals(m)) return app.executions.databases(req);

        if ("/api/execute".equals(p) && "POST".equals(m)) return app.executions.execute(req);
        // 导出必须排在 /api/logs/{id} 之前：否则 "export" 会被当成记录 ID 去解析
        if ("/api/logs/export".equals(p) && "GET".equals(m)) return app.executions.exportLogs(req);
        if (p.startsWith("/api/logs/") && "GET".equals(m)) {
            return app.executions.logDetail(req, parseId(p.substring("/api/logs/".length())));
        }
        if ("/api/logs".equals(p) && "GET".equals(m)) return app.executions.myLogs(req);

        if (p.startsWith("/api/admin/")) {
            if (!req.isAdmin()) {
                throw new AppException(ErrorCode.FORBIDDEN, "需要管理员权限");
            }
            if ("/api/admin/users".equals(p) && "GET".equals(m)) return app.admin.users(req);
            if ("/api/admin/users".equals(p) && "POST".equals(m)) return app.admin.createUser(req);
            if (p.startsWith("/api/admin/users/") && p.endsWith("/password") && "POST".equals(m)) {
                String rest = p.substring("/api/admin/users/".length(), p.length() - "/password".length());
                return app.admin.resetPassword(req, decodeSegment(rest));
            }
            if (p.startsWith("/api/admin/users/") && "PUT".equals(m)) {
                return app.admin.updateUser(req, decodeSegment(p.substring("/api/admin/users/".length())));
            }
            if (p.startsWith("/api/admin/users/") && "DELETE".equals(m)) {
                return app.admin.disableUser(req, decodeSegment(p.substring("/api/admin/users/".length())));
            }
            if ("/api/admin/logs".equals(p) && "GET".equals(m)) return app.admin.logs(req);
            if ("/api/admin/logs/export".equals(p) && "GET".equals(m)) return app.admin.exportLogs(req);
            if ("/api/admin/archive/logs".equals(p) && "GET".equals(m)) return app.admin.archiveLogs(req);
            if ("/api/admin/stats".equals(p) && "GET".equals(m)) return app.admin.stats(req);
            if ("/api/admin/maintenance/archive".equals(p) && "POST".equals(m)) {
                return app.admin.archiveAudit(req);
            }
        }
        throw new AppException(ErrorCode.NOT_FOUND, "接口不存在：" + req.path);
    }

    private Response health(String path) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "OK");
        body.put("app", "oracle-dml-console");
        // 升级后 curl /health 即可确认线上运行的构建版本
        body.put("version", com.intra.sqlconsole.platform.Build.version());
        body.put("builtAt", com.intra.sqlconsole.platform.Build.builtAt());
        if ("/ready".equals(path)) {
            probeDatabase(null);
            body.put("database", "OK");
            java.util.List<String> checked = new java.util.ArrayList<>();
            for (String name : app.config.targets().keySet()) {
                probeDatabase(name);
                checked.add(name);
            }
            body.put("targets", checked);
        }
        return Response.ok(body);
    }

    private static void probeDatabase(String dbName) {
        java.sql.Connection c = Db.borrow(dbName);
        try (java.sql.Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery("SELECT 1 FROM DUAL")) {
            if (!rs.next()) {
                throw new AppException(ErrorCode.DB_ERROR, "数据库就绪检查失败");
            }
        } catch (java.sql.SQLException e) {
            throw new AppException(ErrorCode.DB_ERROR, "数据库不可用", e);
        } finally {
            Db.release(dbName, c);
        }
    }

    private static long parseId(String raw) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw AppException.validation("记录 ID 必须为数字");
        }
    }

    private static String decodeSegment(String raw) {
        try {
            return java.net.URLDecoder.decode(raw, "UTF-8");
        } catch (Exception e) {
            return raw;
        }
    }
}
