package com.intra.sqlconsole.features.auth;

import com.intra.sqlconsole.platform.config.AppConfig;
import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import com.intra.sqlconsole.platform.http.HttpSupport;
import com.intra.sqlconsole.platform.http.Request;
import com.intra.sqlconsole.platform.http.Response;
import com.intra.sqlconsole.platform.util.Maps;
import com.intra.sqlconsole.platform.validation.Validator;
import java.util.LinkedHashMap;
import java.util.Map;

public final class AuthController {

    private final AuthService service;
    private final AppConfig config;

    public AuthController(AuthService service, AppConfig config) {
        this.service = service;
        this.config = config;
    }

    public Response login(Request req) {
        Map<String, Object> body = HttpSupport.body(req);
        String username = Validator.username(Validator.str(body, "username", 64));
        String password = Validator.str(body, "password", 128);
        Map<String, Object> result = service.login(username, password, req.clientIp);

        String name = config.get("security.cookie.name", "DSC_SESSION");
        boolean secure = config.getBool("security.cookie.secure", false);
        int maxAge = config.getInt("security.session.ttl.minutes", 480) * 60;
        String cookie = name + "=" + result.get("token") +
                "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + maxAge + (secure ? "; Secure" : "");
        return Response.ok(result).cookie(cookie);
    }

    public Response logout(Request req) {
        String token = req.cookie(config.get("security.cookie.name", "DSC_SESSION"));
        service.logout(token);
        String name = config.get("security.cookie.name", "DSC_SESSION");
        return Response.ok(Maps.of("ok", true)).cookie(name + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
    }

    public Response changePassword(Request req) {
        Map<String, Object> body = HttpSupport.body(req);
        String oldPassword = Validator.str(body, "oldPassword", 128);
        String newPassword = Validator.password(Validator.str(body, "newPassword", 128));
        // username 只取会话，绝不信任请求体——防止越权改他人口令
        int killed = service.changePassword(req.username(), oldPassword, newPassword, req.clientIp);
        String name = config.get("security.cookie.name", "DSC_SESSION");
        return Response.ok(Maps.of("passwordChanged", true, "sessionsInvalidated", killed))
                .cookie(name + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
    }

    public Response me(Request req) {
        if (req.session == null) {
            throw new AppException(ErrorCode.UNAUTHORIZED, "未登录或会话已过期");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("username", req.session.username);
        result.put("role", req.session.role);
        result.put("displayName", req.session.displayName);
        return Response.ok(result);
    }
}
