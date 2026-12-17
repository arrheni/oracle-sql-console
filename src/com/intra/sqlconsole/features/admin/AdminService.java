package com.intra.sqlconsole.features.admin;

import com.intra.sqlconsole.features.auth.UserRepository;
import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import com.intra.sqlconsole.platform.security.PasswordHasher;
import com.intra.sqlconsole.platform.security.SessionStore;
import com.intra.sqlconsole.platform.util.Maps;
import com.intra.sqlconsole.platform.validation.Validator;
import java.util.Map;

public final class AdminService {

    private final SessionStore sessions;

    public AdminService(SessionStore sessions) {
        this.sessions = sessions;
    }

    public Map<String, Object> createUser(Map<String, Object> body, String createdBy) {
        String username = Validator.username(Validator.str(body, "username", 64));
        String password = Validator.password(Validator.str(body, "password", 128));
        String displayName = Validator.optionalStr(body, "displayName", 128, username);
        String role = Validator.role(Validator.optionalStr(body, "role", 16, "USER"));
        if (UserRepository.exists(username)) {
            throw new AppException(ErrorCode.CONFLICT, "用户名已存在：" + username);
        }
        UserRepository.insert(username, PasswordHasher.hash(password), displayName, role, createdBy);
        return Maps.of("username", username, "role", role, "displayName", displayName);
    }

    public Map<String, Object> updateUser(String username, Map<String, Object> body, String currentUser) {
        Map<String, Object> existing = requireUser(username);
        String displayName = Validator.optionalStr(body, "displayName", 128,
                String.valueOf(existing.get("display_name")));
        String role = Validator.role(Validator.optionalStr(body, "role", 16,
                String.valueOf(existing.get("user_role"))));
        boolean enabled = Validator.bool(body, "enabled", "Y".equals(String.valueOf(existing.get("is_enabled"))));

        if (currentUser.equalsIgnoreCase(username) && (!enabled || !"ADMIN".equals(role))) {
            throw AppException.validation("不能禁用自己，也不能降级自己的管理员角色");
        }
        UserRepository.update(username, displayName, role, enabled ? "Y" : "N");
        // 禁用或改角色必须立刻让该用户的旧 token 失效，否则最长还能继续执行 SQL 8 小时
        boolean roleChanged = !role.equalsIgnoreCase(String.valueOf(existing.get("user_role")));
        int killed = (!enabled || roleChanged) ? sessions.invalidateByUsername(username) : 0;
        return Maps.of("username", username, "role", role, "displayName", displayName,
                "enabled", enabled, "sessionsInvalidated", killed);
    }

    public Map<String, Object> resetPassword(String username, Map<String, Object> body) {
        requireUser(username);
        String password = Validator.password(Validator.str(body, "password", 128));
        UserRepository.updatePassword(username, PasswordHasher.hash(password));
        // 口令重置后旧会话一律作废：拿到旧 token 的人不应该继续用旧口令的会话
        int killed = sessions.invalidateByUsername(username);
        return Maps.of("username", username, "passwordReset", true, "sessionsInvalidated", killed);
    }

    public Map<String, Object> disableUser(String username, String currentUser) {
        Map<String, Object> user = requireUser(username);
        if (currentUser.equalsIgnoreCase(username)) {
            throw AppException.validation("不能禁用当前登录账号");
        }
        UserRepository.update(username, String.valueOf(user.get("display_name")),
                String.valueOf(user.get("user_role")), "N");
        int killed = sessions.invalidateByUsername(username);
        return Maps.of("username", username, "enabled", false, "sessionsInvalidated", killed);
    }

    private Map<String, Object> requireUser(String username) {
        Map<String, Object> user = UserRepository.findByUsername(Validator.username(username));
        if (user == null) {
            throw new AppException(ErrorCode.NOT_FOUND, "用户不存在：" + username);
        }
        return user;
    }
}
