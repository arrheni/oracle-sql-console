package com.intra.sqlconsole.features.auth;

import com.intra.sqlconsole.platform.db.Db;
import java.sql.Connection;
import java.util.List;
import java.util.Map;

/** 用户表的唯一数据访问入口。 */
public final class UserRepository {

    private UserRepository() {}

    private static final String COLUMNS =
            "USERNAME, DISPLAY_NAME, USER_ROLE, IS_ENABLED, CREATED_AT, CREATED_BY, UPDATED_AT";

    public static Map<String, Object> findByUsername(String username) {
        Connection c = Db.borrow();
        try {
            return Db.one(c, "SELECT " + COLUMNS + ", PASSWORD_HASH FROM APP_USERS WHERE USERNAME = ?", username);
        } finally {
            Db.release(c);
        }
    }

    public static Db.Page list(int page, int size, String keyword) {
        Connection c = Db.borrow();
        try {
            String base = "SELECT " + COLUMNS + " FROM APP_USERS";
            Object[] params = new Object[0];
            if (keyword != null && !keyword.isEmpty()) {
                base += " WHERE UPPER(USERNAME) LIKE UPPER(?) ESCAPE '\\' OR UPPER(DISPLAY_NAME) LIKE UPPER(?) ESCAPE '\\'";
                String like = "%" + escapeLike(keyword) + "%";
                params = new Object[]{like, like};
            }
            return Db.paged(c, base, " ORDER BY CREATED_AT DESC, USERNAME", page, size, params);
        } finally {
            Db.release(c);
        }
    }

    public static boolean exists(String username) {
        Connection c = Db.borrow();
        try {
            return Db.count(c, "SELECT COUNT(*) AS N FROM APP_USERS WHERE USERNAME = ?", username) > 0;
        } finally {
            Db.release(c);
        }
    }

    public static void insert(String username, String passwordHash, String displayName,
                              String role, String createdBy) {
        Connection c = Db.borrow();
        try {
            Db.update(c, "INSERT INTO APP_USERS (USERNAME, PASSWORD_HASH, DISPLAY_NAME, USER_ROLE, " +
                    "IS_ENABLED, CREATED_AT, CREATED_BY, UPDATED_AT) " +
                    "VALUES (?, ?, ?, ?, 'Y', SYSTIMESTAMP, ?, SYSTIMESTAMP)",
                    username, passwordHash, displayName, role, createdBy);
        } finally {
            Db.release(c);
        }
    }

    public static void update(String username, String displayName, String role, String enabled) {
        Connection c = Db.borrow();
        try {
            Db.update(c, "UPDATE APP_USERS SET DISPLAY_NAME = ?, USER_ROLE = ?, IS_ENABLED = ?, " +
                    "UPDATED_AT = SYSTIMESTAMP WHERE USERNAME = ?", displayName, role, enabled, username);
        } finally {
            Db.release(c);
        }
    }

    public static void updatePassword(String username, String passwordHash) {
        Connection c = Db.borrow();
        try {
            Db.update(c, "UPDATE APP_USERS SET PASSWORD_HASH = ?, UPDATED_AT = SYSTIMESTAMP WHERE USERNAME = ?",
                    passwordHash, username);
        } finally {
            Db.release(c);
        }
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
