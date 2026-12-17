package com.intra.sqlconsole.platform.db;

import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import java.io.StringReader;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JDBC 查询辅助。所有 SQL 均为内部预编译语句，用户输入只作为绑定参数。 */
public final class Db {

    private static DbManager manager;

    private Db() {}

    public static void init(DbManager m) {
        manager = m;
    }

    /** 用于 CLOB 列的大文本绑定参数。 */
    public static final class ClobValue {
        public final String text;
        public ClobValue(String text) {
            this.text = text == null ? "" : text;
        }
    }

    /** 元数据库（用户表、审计表所在库）连接。 */
    public static Connection borrow() {
        return borrow(DbManager.META);
    }

    public static void release(Connection c) {
        release(DbManager.META, c);
    }

    /** 指定名称的目标库连接，用于执行用户提交的补录脚本。 */
    public static Connection borrow(String dbName) {
        if (manager == null) {
            throw new AppException(ErrorCode.DB_ERROR, "数据库尚未初始化");
        }
        return manager.borrow(dbName);
    }

    public static void release(String dbName, Connection c) {
        if (manager != null) {
            manager.release(dbName, c);
        }
    }

    /** 丢弃已损坏的连接（socket 读超时、断连等），避免脏连接回到池里。 */
    public static void discard(String dbName, Connection c) {
        if (manager != null) {
            manager.discard(dbName, c);
        } else if (c != null) {
            try { c.close(); } catch (SQLException ignored) { }
        }
    }

    /** 实际生效的 socket 读超时（毫秒），用于给用户明确的超时提示。 */
    public static int readTimeoutMs() {
        return manager == null ? 10000 : manager.readTimeoutMs();
    }

    /**
     * 判断异常是否意味着连接已不可信：socket 读超时、对端关闭、协议错乱等。
     * 这类连接必须丢弃（discard），不能放回连接池给下一个请求复用。
     */
    public static boolean isConnectionBroken(SQLException e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException) {
                String state = ((SQLException) t).getSQLState();
                // SQLSTATE 08xxx = connection exception
                if (state != null && state.startsWith("08")) {
                    return true;
                }
            }
            String m = t.getMessage();
            if (m == null) {
                continue;
            }
            String u = m.toUpperCase(java.util.Locale.ROOT);
            if (u.contains("SOCKET READ TIMED OUT") || u.contains("TIMED OUT")
                    || u.contains("ORA-17002") || u.contains("ORA-17008") || u.contains("ORA-17009")
                    || u.contains("ORA-17041") || u.contains("ORA-17410")
                    || u.contains("ORA-03113") || u.contains("ORA-03114") || u.contains("ORA-01012")
                    || u.contains("ORA-01041") || u.contains("BROKEN PIPE")
                    || u.contains("CONNECTION RESET") || u.contains("IO 错误")
                    || u.contains("SOCKET")) {
                return true;
            }
        }
        return false;
    }

    /** 是否为超时类错误（socket 读超时或语句超时 ORA-01013）。 */
    public static boolean isTimeout(SQLException e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            String m = t.getMessage();
            if (m == null) {
                continue;
            }
            String u = m.toUpperCase(java.util.Locale.ROOT);
            if (u.contains("TIMED OUT") || u.contains("超时") || u.contains("ORA-01013")) {
                return true;
            }
        }
        return false;
    }

    public static List<Map<String, Object>> list(Connection c, String sql, Object... params) {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                int cols = md.getColumnCount();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= cols; i++) {
                        row.put(md.getColumnLabel(i).toLowerCase(), jdbcValue(rs, i));
                    }
                    rows.add(row);
                }
            }
        } catch (SQLException e) {
            throw dbError("查询失败", e);
        }
        return rows;
    }

    public static Map<String, Object> one(Connection c, String sql, Object... params) {
        List<Map<String, Object>> rows = list(c, sql, params);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public static long count(Connection c, String sql, Object... params) {
        Map<String, Object> row = one(c, sql, params);
        if (row == null) {
            return 0;
        }
        Object v = row.values().iterator().next();
        return v instanceof Number ? ((Number) v).longValue() : 0;
    }

    public static int update(Connection c, String sql, Object... params) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw dbError("写入失败", e);
        }
    }

    /**
     * Oracle 11g 兼容性分页：外层 ROWNUM + 内层排序。
     * @param baseSql 不含 ORDER BY 的查询
     * @param orderSql 例如 " ORDER BY started_at DESC"
     */
    public static Page paged(Connection c, String baseSql, String orderSql, int page, int size, Object... params) {
        long total = count(c, "SELECT COUNT(*) AS N FROM (" + baseSql + ") T", params);
        String sql = "SELECT * FROM (" +
                " SELECT T2.*, ROWNUM AS RN FROM (" + baseSql + orderSql + ") T2" +
                " WHERE ROWNUM <= ?) WHERE RN > ?";
        Object[] all = new Object[params.length + 2];
        System.arraycopy(params, 0, all, 0, params.length);
        all[params.length] = (long) page * size;
        all[params.length + 1] = (long) (page - 1) * size;
        List<Map<String, Object>> rows = list(c, sql, all);
        return new Page(total, rows);
    }

    /**
     * 把 JDBC 原始值转成可直接 JSON 序列化的类型。
     * Oracle 的 CLOB、RAW、TIMESTAMP WITH TIME ZONE 等驱动私有类型无法被零依赖序列化器识别，
     * 必须在这里统一转成字符串，否则前端会显示 [object Object] 或类名。
     */
    public static Object jdbcValue(ResultSet rs, int i) throws SQLException {
        Object v = rs.getObject(i);
        if (v == null) {
            return null;
        }
        if (v instanceof Clob) {
            return ((Clob) v).getSubString(1, (int) ((Clob) v).length());
        }
        if (v instanceof Timestamp) {
            return v.toString();
        }
        if (v instanceof String || v instanceof Number || v instanceof Boolean) {
            return v;
        }
        if (v instanceof byte[]) {
            return hex((byte[]) v);
        }
        // SYSTIMESTAMP / TIMESTAMPTZ / ROWID 等驱动私有类型：交给驱动格式化
        return rs.getString(i);
    }

    private static String hex(byte[] raw) {
        StringBuilder sb = new StringBuilder(raw.length * 2);
        for (byte b : raw) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            Object v = params[i];
            int idx = i + 1;
            if (v instanceof ClobValue) {
                String text = ((ClobValue) v).text;
                ps.setCharacterStream(idx, new StringReader(text), text.length());
            } else if (v == null) {
                ps.setNull(idx, Types.VARCHAR);
            } else {
                ps.setObject(idx, v);
            }
        }
    }

    private static AppException dbError(String prefix, SQLException e) {
        return new AppException(ErrorCode.DB_ERROR, prefix + "（" + safeMessage(e) + "）", e);
    }

    private static String safeMessage(SQLException e) {
        String m = e.getMessage();
        if (m == null) {
            return e.getSQLState() == null ? "未知数据库错误" : e.getSQLState();
        }
        return m.length() > 500 ? m.substring(0, 500) : m;
    }

    public static final class Page {
        public final long total;
        public final List<Map<String, Object>> rows;

        public Page(long total, List<Map<String, Object>> rows) {
            this.total = total;
            this.rows = rows;
        }

        /** 显式转换为 Map，避免依赖序列化器对 POJO 的兜底逻辑。 */
        public Map<String, Object> asMap() {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("total", total);
            body.put("rows", rows);
            return body;
        }
    }

    /** 供 Service 使用的事务执行器模板，保证连接必定归还。 */
    public interface Work<T> {
        T run(Connection c) throws Exception;
    }

    public static <T> T transact(Work<T> work) {
        Connection c = borrow();
        try {
            c.setAutoCommit(false);
            T result = work.run(c);
            c.commit();
            return result;
        } catch (Exception e) {
            try { c.rollback(); } catch (SQLException ignored) { }
            if (e instanceof AppException) {
                throw (AppException) e;
            }
            throw new AppException(ErrorCode.DB_ERROR, "事务执行失败", e);
        } finally {
            release(c);
        }
    }
}
