package com.intra.sqlconsole.platform.security;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 内存会话表。重启后需重新登录，符合内网运维工具的安全预期。 */
public final class SessionStore {

    public static final class Session {
        public final String username;
        public final Instant expiresAt;
        /**
         * 角色与显示名会在请求时按数据库刷新（见 SessionVerifier），
         * 因此必须是可变字段——管理员改角色后不应等到会话过期才生效。
         */
        public volatile String role;
        public volatile String displayName;
        /** 上次回查数据库的时间戳（毫秒），用于限制回查频率。 */
        public volatile long verifiedAt;

        Session(String username, String role, String displayName, Instant expiresAt) {
            this.username = username;
            this.role = role;
            this.displayName = displayName;
            this.expiresAt = expiresAt;
            this.verifiedAt = System.currentTimeMillis();
        }

        public boolean expired() {
            return Instant.now().isAfter(expiresAt);
        }

        /** 用数据库里的最新值刷新会话，并记录回查时间。 */
        public void refresh(String role, String displayName) {
            this.role = role;
            this.displayName = displayName;
            this.verifiedAt = System.currentTimeMillis();
        }
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final long ttlMinutes;

    public SessionStore(long ttlMinutes) {
        this.ttlMinutes = ttlMinutes;
    }

    public String create(String username, String role, String displayName) {
        purgeIfNeeded();
        String token = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        sessions.put(token, new Session(username, role, displayName, Instant.now().plusSeconds(ttlMinutes * 60)));
        return token;
    }

    public Session get(String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        Session s = sessions.get(token);
        if (s == null) {
            return null;
        }
        if (s.expired()) {
            sessions.remove(token);
            return null;
        }
        return s;
    }

    public void invalidate(String token) {
        if (token != null) {
            sessions.remove(token);
        }
    }

    /**
     * 使某个用户的全部会话立即失效。
     *
     * <p>用于管理员禁用账号、改角色、重置密码之后——否则旧 token 在会话 TTL 内
     * （默认 8 小时）仍然可以继续执行 SQL。
     *
     * @return 实际失效的会话数
     */
    public int invalidateByUsername(String username) {
        if (username == null || username.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (Map.Entry<String, Session> e : sessions.entrySet()) {
            String owner = e.getValue().username;
            if (owner != null && owner.equalsIgnoreCase(username)
                    && sessions.remove(e.getKey()) != null) {
                removed++;
            }
        }
        return removed;
    }

    /** 当前会话数，供排查使用。 */
    public int size() {
        return sessions.size();
    }

    /** 该用户名是否仍有未过期会话（测试与排查用）。 */
    public boolean hasSession(String username) {
        if (username == null) {
            return false;
        }
        for (Session s : sessions.values()) {
            if (username.equalsIgnoreCase(s.username) && !s.expired()) {
                return true;
            }
        }
        return false;
    }

    private void purgeIfNeeded() {
        if (sessions.size() < 512) {
            return;
        }
        for (Map.Entry<String, Session> e : sessions.entrySet()) {
            if (e.getValue().expired()) {
                sessions.remove(e.getKey());
            }
        }
    }
}
