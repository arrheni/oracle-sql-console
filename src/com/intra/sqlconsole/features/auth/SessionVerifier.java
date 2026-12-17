package com.intra.sqlconsole.features.auth;

import com.intra.sqlconsole.platform.security.SessionStore;
import java.util.Map;

/**
 * 会话有效性回查：把「内存里的 token」和「数据库里的账号状态」重新对齐。
 *
 * <p>没有这一层时，管理员禁用账号、改角色、重置密码之后，旧 token 在会话 TTL 内
 * （默认 8 小时）仍然可以继续执行 SQL——Session 里缓存的 role 也不会变。
 *
 * <p>回查有频率限制（{@code security.session.recheck.seconds}，默认 30 秒）：
 * 窗口内直接放行，避免每个请求都多一次数据库往返。管理员通过接口做的变更会
 * 立即失效该用户的全部会话（见 SessionStore#invalidateByUsername），不受窗口影响；
 * 直接改数据库表的情况最多延迟一个窗口。
 *
 * <p>回查失败（数据库不可用）时按失败处理并抛出异常——宁可拒绝，也不能在
 * 无法确认账号状态时放行。
 */
public final class SessionVerifier {

    private final SessionStore sessions;
    private final long recheckMillis;

    public SessionVerifier(SessionStore sessions, int recheckSeconds) {
        this.sessions = sessions;
        this.recheckMillis = Math.max(0, recheckSeconds) * 1000L;
    }

    /**
     * @return 仍然有效的会话；token 无效、已过期、账号被禁用或已删除时返回 null
     */
    public SessionStore.Session verify(String token) {
        SessionStore.Session session = sessions.get(token);
        if (session == null) {
            return null;
        }
        if (recheckMillis > 0 && System.currentTimeMillis() - session.verifiedAt < recheckMillis) {
            return session;
        }
        Map<String, Object> user = UserRepository.findByUsername(session.username);
        if (user == null || !"Y".equals(String.valueOf(user.get("is_enabled")))) {
            sessions.invalidate(token);
            return null;
        }
        session.refresh(String.valueOf(user.get("user_role")), String.valueOf(user.get("display_name")));
        return session;
    }
}
