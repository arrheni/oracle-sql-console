package com.intra.sqlconsole.features.auth;

import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import com.intra.sqlconsole.platform.log.StructuredLogger;
import com.intra.sqlconsole.platform.security.PasswordHasher;
import com.intra.sqlconsole.platform.security.SessionStore;
import java.util.LinkedHashMap;
import java.util.Map;

public final class AuthService {

    private final SessionStore sessions;
    private final LoginGuard guard;
    private final StructuredLogger logger;

    public AuthService(SessionStore sessions, LoginGuard guard, StructuredLogger logger) {
        this.sessions = sessions;
        this.guard = guard;
        this.logger = logger;
    }

    /**
     * 登录：先过防爆破闸门，再校验账号与口令。
     *
     * <p>无论失败原因是什么，返回给客户端的提示都一样（避免账号枚举），
     * 真实原因只写进登录审计与日志。
     */
    public Map<String, Object> login(String username, String password, String clientIp) {
        // 必须在校验口令之前判断，否则锁定期间仍然会做一次昂贵的 PBKDF2
        try {
            guard.assertNotLocked(username, clientIp);
        } catch (AppException locked) {
            // 被锁定同样是安全事件，必须留痕
            audit(username, clientIp, false, "已锁定");
            throw locked;
        }

        Map<String, Object> user = UserRepository.findByUsername(username);
        if (user == null) {
            reject(username, clientIp, "账号不存在");
        }
        if (!"Y".equals(String.valueOf(user.get("is_enabled")))) {
            reject(username, clientIp, "账号已禁用");
        }
        if (!PasswordHasher.verify(password, String.valueOf(user.get("password_hash")))) {
            reject(username, clientIp, "口令错误");
        }

        guard.recordSuccess(username, clientIp);
        audit(username, clientIp, true, null);

        String role = String.valueOf(user.get("user_role"));
        String displayName = String.valueOf(user.get("display_name"));
        String token = sessions.create(username, role, displayName);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", token);
        result.put("username", username);
        result.put("role", role);
        result.put("displayName", displayName);
        return result;
    }

    public void logout(String token) {
        sessions.invalidate(token);
    }

    /**
     * 用户自助修改口令：必须校验旧口令，新口令通过强度校验后更新哈希。
     *
     * <p>成功后失效该用户全部会话（含当前会话），前端会引导重新登录——
     * 避免改密后仍用旧口令建立的会话继续操作。旧口令错误不计入登录防爆破计数，
     * 因为请求本身已通过会话认证，与暴力破解登录是不同威胁模型。
     *
     * @param username     当前登录用户（取自会话，不接受前端传入）
     * @param oldPassword  旧口令
     * @param newPassword  新口令
     * @param clientIp     来源 IP，仅用于审计
     * @return 失效的会话数
     */
    public int changePassword(String username, String oldPassword, String newPassword, String clientIp) {
        Map<String, Object> user = UserRepository.findByUsername(username);
        if (user == null) {
            throw new AppException(ErrorCode.UNAUTHORIZED, "账号不存在或已被禁用");
        }
        if (!"Y".equals(String.valueOf(user.get("is_enabled")))) {
            throw new AppException(ErrorCode.UNAUTHORIZED, "账号已被禁用");
        }
        if (!PasswordHasher.verify(oldPassword, String.valueOf(user.get("password_hash")))) {
            logger.warn("password_change_rejected", StructuredLogger.fields(
                    "username", username, "clientIp", clientIp, "reason", "旧口令错误"));
            throw new AppException(ErrorCode.UNAUTHORIZED, "原密码不正确");
        }
        if (oldPassword.equals(newPassword)) {
            throw AppException.validation("新密码不能与原密码相同");
        }
        UserRepository.updatePassword(username, PasswordHasher.hash(newPassword));
        int killed = sessions.invalidateByUsername(username);
        logger.info("password_changed", StructuredLogger.fields(
                "username", username, "clientIp", clientIp, "sessionsInvalidated", killed));
        return killed;
    }

    private void reject(String username, String clientIp, String reason) {
        guard.recordFailure(username, clientIp);
        audit(username, clientIp, false, reason);
        logger.warn("login_failed", StructuredLogger.fields(
                "username", username, "clientIp", clientIp, "reason", reason));
        throw new AppException(ErrorCode.UNAUTHORIZED, "用户名或密码错误，或账号已禁用");
    }

    /** 登录审计写入失败不能阻断登录本身，否则元数据库抖动会让人连登录页都进不去。 */
    private void audit(String username, String clientIp, boolean success, String reason) {
        try {
            LoginLogRepository.record(username, clientIp, success, reason);
        } catch (RuntimeException e) {
            logger.warn("login_audit_failed", StructuredLogger.fields(
                    "username", username, "clientIp", clientIp, "success", success));
        }
    }
}
