import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import com.intra.sqlconsole.platform.db.Db;
import com.intra.sqlconsole.platform.json.Json;
import com.intra.sqlconsole.platform.http.HttpSupport;
import com.intra.sqlconsole.platform.security.PasswordHasher;
import com.intra.sqlconsole.features.executor.SqlGuard;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 离线自测：不连接 Oracle 即可验证 SQL 闸门、JSON 与密码散列。 */
public final class SelfTest {

    private static int failed = 0;

    public static void main(String[] args) {
        SqlGuard guard = new SqlGuard(8000, 20, true);

        expectOk(guard, "UPDATE demo_order SET status='CLOSED' WHERE order_no='SO001'");
        expectOk(guard, "INSERT INTO demo_order (id, status) VALUES (1, 'NEW')");
        expectOk(guard, "UPDATE t SET note='; DROP TABLE users' WHERE id=1");
        expectOk(guard, "UPDATE t SET a=1 WHERE id=1;\nDELETE FROM t WHERE id=2;");
        expectCode(guard, "DELETE FROM demo_order", ErrorCode.WHERE_REQUIRED);
        expectCode(guard, "UPDATE t SET a=1 -- WHERE id=1", ErrorCode.WHERE_REQUIRED);
        expectCode(guard, "UPDATE t SET a=1 /* WHERE id=1 */", ErrorCode.WHERE_REQUIRED);
        expectCode(guard, "DELETE FROM t WHERE 1=1", ErrorCode.TAUTOLOGY_WHERE);
        expectCode(guard, "DELETE FROM t WHERE 'a'='a'", ErrorCode.TAUTOLOGY_WHERE);
        // 恒真只查 WHERE 本身：SET 字面量与 WHERE 字符串值都是数据，不应误伤
        expectOk(guard, "UPDATE t SET note='1=1' WHERE id=1");
        expectOk(guard, "UPDATE t SET note='a'='a' WHERE id=1");
        expectOk(guard, "DELETE FROM t WHERE note='1=1' AND id=5");
        expectOk(guard, "DELETE FROM t WHERE note=q'[1=1]' AND id=5");
        expectCode(guard, "UPDATE t SET a=1 WHERE 1=1", ErrorCode.TAUTOLOGY_WHERE);
        expectCode(guard, "DROP TABLE t", ErrorCode.UNSUPPORTED_SQL);
        expectCode(guard, "UPDATE t SET a=1 WHERE id=1; DELETE FROM t", ErrorCode.WHERE_REQUIRED);

        // 查询通道：SELECT 放行且判定为查询；加锁查询、PL/SQL 赋值、查询与补录混提交一律阻断
        expectQuery(guard, "SELECT * FROM demo_order");
        expectQuery(guard, "SELECT a, b FROM t WHERE id = 1 ORDER BY created_at DESC");
        expectQuery(guard, "SELECT COUNT(*) FROM t");
        check("SELECT 无 WHERE 不触发 WHERE 校验", isQuery(guard, "SELECT * FROM t"));
        check("多行 UPDATE 仍是写入通道",
                !isQuery(guard, "UPDATE t SET a=1 WHERE id=1;\nUPDATE t SET b=2 WHERE id=3;"));
        expectCode(guard, "SELECT * FROM t FOR UPDATE", ErrorCode.UNSUPPORTED_SQL);
        expectCode(guard, "SELECT * FROM t\nFOR\n  UPDATE NOWAIT", ErrorCode.UNSUPPORTED_SQL);
        expectCode(guard, "SELECT * INTO x FROM t", ErrorCode.UNSUPPORTED_SQL);
        expectCode(guard, "SELECT * FROM t; DELETE FROM t WHERE id=1",
                ErrorCode.UNSUPPORTED_SQL);

        String json = "{\"sql\":\"UPDATE t SET a='中文' WHERE id=1\",\"n\":12,\"ok\":true}";
        @SuppressWarnings("unchecked")
        Map<String, Object> parsed = (Map<String, Object>) Json.parse(json);
        check("JSON 解析", "UPDATE t SET a='中文' WHERE id=1".equals(parsed.get("sql")));
        check("JSON 序列化", Json.stringify(parsed).contains("\\u") == false);

        String hash = PasswordHasher.hash("Admin@123456");
        check("密码校验正确口令", PasswordHasher.verify("Admin@123456", hash));
        check("密码校验错误口令", !PasswordHasher.verify("wrong", hash));

        // 回归：Db.Page 曾因 JSON 序列化器不认识 POJO 而被输出成字符串，
        // 导致 /api/logs 返回 200 但前端永远显示「暂无记录」。
        List<Map<String, Object>> sampleRows = new ArrayList<>();
        Map<String, Object> logRow = new LinkedHashMap<>();
        logRow.put("log_id", 7L);
        logRow.put("exec_status", "SUCCESS");
        sampleRows.add(logRow);
        Db.Page page = new Db.Page(1, sampleRows);
        check("Page.asMap 含 total", Long.valueOf(1).equals(page.asMap().get("total")));
        check("Page.asMap 含 rows", page.asMap().get("rows") == sampleRows);
        String pageJson = Json.stringify(page);
        check("分页 POJO 序列化为对象而非字符串",
                pageJson.startsWith("{") && pageJson.contains("\"total\":1")
                        && pageJson.contains("\"rows\":["));
        @SuppressWarnings("unchecked")
        Map<String, Object> pageParsed = (Map<String, Object>) Json.parse(pageJson);
        check("分页 JSON total 可解析", ((Number) pageParsed.get("total")).longValue() == 1);
        check("分页 JSON rows 为数组", pageParsed.get("rows") instanceof List);
        check("Page.asMap 与 POJO 序列化结果一致",
                Json.stringify(page.asMap()).equals(pageJson));
        String beanJson = Json.stringify(new SampleBean());
        check("通用 POJO 的 getter 被序列化",
                beanJson.contains("\"code\":7") && beanJson.contains("\"name\":\"demo\"")
                        && beanJson.contains("\"active\":true"));

        // X-Forwarded-For 可信边界
        java.util.List<String> proxies = java.util.Arrays.asList("127.0.0.1", "10.0.0.0/8");
        java.util.List<String> none = java.util.Collections.emptyList();
        check("无可信代理时忽略 XFF",
                "192.168.1.1".equals(HttpSupport.clientIp("192.168.1.1", "203.0.113.9", none)));
        check("可信代理时取链尾客户端",
                "203.0.113.9".equals(HttpSupport.clientIp("127.0.0.1",
                        "198.51.100.7, 203.0.113.9", proxies)));
        check("链中代理被跳过、取左边客户端",
                "198.51.100.7".equals(HttpSupport.clientIp("10.1.2.3",
                        "198.51.100.7, 10.5.5.5", proxies)));
        check("整条链都是代理时回退远端地址",
                "127.0.0.1".equals(HttpSupport.clientIp("127.0.0.1",
                        "10.1.1.1, 10.2.2.2", proxies)));
        check("不可信直连地址即使带 XFF 也用远端",
                "172.16.0.9".equals(HttpSupport.clientIp("172.16.0.9",
                        "203.0.113.9", proxies)));
        check("CIDR 网段匹配",
                "203.0.113.9".equals(HttpSupport.clientIp("10.5.5.5", "203.0.113.9", proxies)));
        check("非法 XFF 段不生效",
                "127.0.0.1".equals(HttpSupport.clientIp("127.0.0.1", "not-an-ip", proxies)));

        if (failed > 0) {
            System.err.println("自测失败：" + failed + " 项");
            System.exit(1);
        }
        System.out.println("全部自测通过");
    }

    private static void expectOk(SqlGuard guard, String sql) {
        try {
            SqlGuard.Plan plan = guard.analyze(sql);
            check("允许执行: " + preview(sql), plan.statements.size() >= 1);
        } catch (AppException e) {
            check("允许执行: " + preview(sql), false);
            System.out.println("  实际错误码: " + e.code().code());
        }
    }

    private static void expectQuery(SqlGuard guard, String sql) {
        try {
            SqlGuard.Plan plan = guard.analyze(sql);
            check("允许查询: " + preview(sql), plan.isQuery());
        } catch (AppException e) {
            check("允许查询: " + preview(sql), false);
            System.out.println("  实际错误码: " + e.code().code());
        }
    }

    private static boolean isQuery(SqlGuard guard, String sql) {
        try {
            return guard.analyze(sql).isQuery();
        } catch (AppException e) {
            return false;
        }
    }

    private static void expectCode(SqlGuard guard, String sql, ErrorCode expected) {
        try {
            guard.analyze(sql);
            check("阻断 " + expected.code() + ": " + preview(sql), false);
        } catch (AppException e) {
            check("阻断 " + expected.code() + ": " + preview(sql), e.code() == expected);
        }
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "[PASS] " : "[FAIL] ") + name);
        if (!ok) failed++;
    }

    private static String preview(String s) {
        return s.length() > 55 ? s.substring(0, 55) + "…" : s;
    }

    /** 只有 getter、没有 public 字段的 POJO，用于验证反射兜底。 */
    public static final class SampleBean {
        public int getCode() { return 7; }
        public String getName() { return "demo"; }
        public boolean isActive() { return true; }
    }
}
