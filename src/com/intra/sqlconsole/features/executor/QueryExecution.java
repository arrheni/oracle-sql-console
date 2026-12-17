package com.intra.sqlconsole.features.executor;

import com.intra.sqlconsole.platform.db.Db;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 只读查询执行器：把用户 SELECT 包进 Oracle 11g 兼容的 ROWNUM 分页壳里，
 * 只取当前页数据，并多取一行判断是否还有下一页（避免每次都跑 COUNT(*) 全表扫描）。
 *
 * <pre>
 * SELECT * FROM (
 *   SELECT T2.*, ROWNUM AS "__RN__" FROM ( 用户SQL ) T2 WHERE ROWNUM &lt;= :end
 * ) WHERE "__RN__" &gt; :start
 * </pre>
 */
final class QueryExecution {

    /** 分页壳附加的伪列，读取结果时会剔除，不会出现在返回的列清单里。 */
    private static final String PAGE_COLUMN = "__RN__";

    static final class Result {
        final List<Map<String, Object>> columns = new ArrayList<Map<String, Object>>();
        final List<List<Object>> rows = new ArrayList<List<Object>>();
        boolean hasMore;

        int rowCount() {
            return rows.size();
        }
    }

    private QueryExecution() {}

    static Result run(Connection c, String sql, int page, int pageSize, int timeoutSeconds)
            throws SQLException {
        long start = (long) (page - 1) * pageSize;
        long end = (long) page * pageSize + 1;
        // 用户 SQL 末尾换行：防止结尾的 "--" 行注释把分页壳的右括号吞掉
        String paged = "SELECT * FROM (SELECT T2.*, ROWNUM AS \"" + PAGE_COLUMN + "\" FROM ("
                + sql + "\n) T2 WHERE ROWNUM <= ?) WHERE \"" + PAGE_COLUMN + "\" > ?";

        Result result = new Result();
        try (PreparedStatement ps = c.prepareStatement(paged)) {
            ps.setQueryTimeout(timeoutSeconds);
            try {
                ps.setFetchSize(pageSize + 1);
            } catch (SQLException ignored) {
                // 少数驱动不支持分批取数，忽略即可
            }
            ps.setLong(1, end);
            ps.setLong(2, start);
            try (ResultSet rs = ps.executeQuery()) {
                int[] keep = readColumns(rs.getMetaData(), result);
                while (rs.next()) {
                    List<Object> row = new ArrayList<Object>(keep.length);
                    for (int index : keep) {
                        row.add(Db.jdbcValue(rs, index));
                    }
                    result.rows.add(row);
                }
            }
        }
        if (result.rows.size() > pageSize) {
            result.hasMore = true;
            while (result.rows.size() > pageSize) {
                result.rows.remove(result.rows.size() - 1);
            }
        }
        return result;
    }

    /** 记录列名与 Oracle 类型名，返回需要读取的列下标（剔除分页伪列）。 */
    private static int[] readColumns(ResultSetMetaData md, Result result) throws SQLException {
        int count = md.getColumnCount();
        List<Integer> keep = new ArrayList<Integer>(count);
        for (int i = 1; i <= count; i++) {
            String label = md.getColumnLabel(i);
            if (label != null && PAGE_COLUMN.equalsIgnoreCase(label)) {
                continue;
            }
            Map<String, Object> column = new LinkedHashMap<String, Object>();
            column.put("name", label == null ? ("COL" + i) : label);
            column.put("type", typeName(md, i));
            result.columns.add(column);
            keep.add(i);
        }
        int[] indexes = new int[keep.size()];
        for (int i = 0; i < keep.size(); i++) {
            indexes[i] = keep.get(i);
        }
        return indexes;
    }

    private static String typeName(ResultSetMetaData md, int i) {
        try {
            String name = md.getColumnTypeName(i);
            return name == null || name.isEmpty() ? "UNKNOWN" : name;
        } catch (SQLException e) {
            return "UNKNOWN";
        }
    }
}
