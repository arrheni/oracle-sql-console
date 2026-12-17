package com.intra.sqlconsole;

import com.intra.sqlconsole.features.admin.AdminController;
import com.intra.sqlconsole.features.admin.AdminService;
import com.intra.sqlconsole.features.auth.AuthController;
import com.intra.sqlconsole.features.auth.AuthService;
import com.intra.sqlconsole.features.auth.LoginGuard;
import com.intra.sqlconsole.features.auth.SessionVerifier;
import com.intra.sqlconsole.features.executor.ExecutionController;
import com.intra.sqlconsole.features.executor.ExecutionService;
import com.intra.sqlconsole.features.maintenance.AuditRetentionService;
import com.intra.sqlconsole.platform.config.AppConfig;
import com.intra.sqlconsole.platform.log.StructuredLogger;
import com.intra.sqlconsole.platform.security.SessionStore;

/** 依赖装配：启动时创建一次，路由层只做分发。 */
public final class AppServices {

    public final AppConfig config;
    public final StructuredLogger logger;
    public final SessionStore sessions;
    public final SessionVerifier sessionVerifier;
    public final AuditRetentionService retention;
    public final AuthController auth;
    public final ExecutionController executions;
    public final AdminController admin;

    public AppServices() {
        this.config = AppConfig.load();
        this.logger = new StructuredLogger(config.get("log.level", "INFO"));
        this.sessions = new SessionStore(config.getInt("security.session.ttl.minutes", 480));
        // 每个请求都回查一次账号状态（默认 30 秒窗口内复用），禁用账号/改角色不能等到会话过期
        this.sessionVerifier = new SessionVerifier(sessions,
                config.getInt("security.session.recheck.seconds", 30));
        LoginGuard guard = new LoginGuard(
                config.getInt("security.login.max.failures", 5),
                config.getInt("security.login.lock.minutes", 10));
        this.auth = new AuthController(new AuthService(sessions, guard, logger), config);
        ExecutionService executionService = new ExecutionService(config, logger);
        this.executions = new ExecutionController(executionService, config, logger);
        this.retention = new AuditRetentionService(config, logger);
        this.admin = new AdminController(new AdminService(sessions), retention, config, logger);
    }
}
