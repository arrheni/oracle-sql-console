package com.intra.sqlconsole.features.auth;

import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录防爆破：按「用户名 + 来源 IP」统计连续失败次数，达到阈值后临时锁定。
 *
 * <p>计数保存在内存里，重启即清零——这是内网运维工具的合理取舍：
 * 真正的口令强度与账号启停由数据库里的用户表负责，这里只挡高频撞库。
 * 失败与成功都会写入 APP_LOGIN_LOG（见 LoginLogRepository），锁定本身不会丢审计。
 */
public final class LoginGuard {

    private static final class Attempt {
        int failures;
        long lockedUntil;
        long lastAt;
    }

    /** 计数器上限，超过后清理长期不活跃的条目，避免被随机用户名撑爆内存。 */
    private static final int PURGE_THRESHOLD = 1024;

    private final int maxFailures;
    private final long lockMillis;
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();

    /**
     * @param maxFailures 连续失败多少次后锁定；<=0 表示关闭防爆破
     * @param lockMinutes 锁定时长（分钟）
     */
    public LoginGuard(int maxFailures, int lockMinutes) {
        this.maxFailures = maxFailures;
        this.lockMillis = Math.max(1, lockMinutes) * 60_000L;
    }

    public boolean enabled() {
        return maxFailures > 0;
    }

    /** 已锁定时抛出 429；必须在校验口令之前调用，否则锁定期间仍会做一次昂贵的 PBKDF2。 */
    public void assertNotLocked(String username, String clientIp) {
        if (!enabled()) {
            return;
        }
        Attempt a = attempts.get(key(username, clientIp));
        if (a == null) {
            return;
        }
        long now = System.currentTimeMillis();
        long until;
        synchronized (a) {
            until = a.lockedUntil;
        }
        if (until > now) {
            long minutes = (until - now + 59_999) / 60_000;
            throw new AppException(ErrorCode.LOGIN_LOCKED,
                    "登录失败次数过多，已临时锁定，请约 " + minutes + " 分钟后重试");
        }
    }

    public void recordFailure(String username, String clientIp) {
        if (!enabled()) {
            return;
        }
        purgeIfNeeded();
        Attempt a = attempts.computeIfAbsent(key(username, clientIp), k -> new Attempt());
        synchronized (a) {
            long now = System.currentTimeMillis();
            if (a.lockedUntil > 0 && a.lockedUntil <= now) {
                // 上一轮锁定已过期，重新计数
                a.failures = 0;
                a.lockedUntil = 0;
            }
            a.failures++;
            a.lastAt = now;
            if (a.failures >= maxFailures) {
                a.lockedUntil = now + lockMillis;
            }
        }
    }

    public void recordSuccess(String username, String clientIp) {
        attempts.remove(key(username, clientIp));
    }

    /** 当前是否处于锁定状态（测试与排查用，不抛异常）。 */
    public boolean isLocked(String username, String clientIp) {
        Attempt a = attempts.get(key(username, clientIp));
        if (a == null) {
            return false;
        }
        synchronized (a) {
            return a.lockedUntil > System.currentTimeMillis();
        }
    }

    private static String key(String username, String clientIp) {
        String u = username == null ? "" : username.toLowerCase(Locale.ROOT);
        String ip = clientIp == null ? "" : clientIp;
        return u + "|" + ip;
    }

    private void purgeIfNeeded() {
        if (attempts.size() < PURGE_THRESHOLD) {
            return;
        }
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Attempt>> it = attempts.entrySet().iterator();
        while (it.hasNext()) {
            Attempt a = it.next().getValue();
            synchronized (a) {
                boolean idle = a.lockedUntil <= now && now - a.lastAt > lockMillis * 2;
                if (idle) {
                    it.remove();
                }
            }
        }
    }
}
