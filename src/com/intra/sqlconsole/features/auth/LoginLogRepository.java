package com.intra.sqlconsole.features.auth;

import com.intra.sqlconsole.platform.db.Db;
import java.sql.Connection;

/**
 * 登录审计：每一次登录尝试（成功 / 失败 / 被锁定）都写一行 APP_LOGIN_LOG。
 *
 * <p>写入失败不能影响登录本身——调用方负责捕获异常并记日志，
 * 否则元数据库抖动会让人连登录页都进不去。
 */
public final class LoginLogRepository {

    private LoginLogRepository() {}

    public static void record(String username, String clientIp, boolean success, String reason) {
        Connection c = Db.borrow();
        try {
            Db.update(c,
                    "INSERT INTO APP_LOGIN_LOG (LOG_ID, USERNAME, CLIENT_IP, SUCCESS, REASON, ATTEMPTED_AT) " +
                    "VALUES (APP_LOGIN_LOG_SEQ.NEXTVAL, ?, ?, ?, ?, SYSTIMESTAMP)",
                    trim(username, 64), trim(clientIp, 64), success ? "Y" : "N", trim(reason, 128));
        } finally {
            Db.release(c);
        }
    }

    private static String trim(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
