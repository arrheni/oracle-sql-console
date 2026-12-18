import com.intra.sqlconsole.AppServices;
import com.intra.sqlconsole.platform.config.AppConfig;
import com.intra.sqlconsole.platform.db.Db;
import com.intra.sqlconsole.platform.db.DbManager;
import com.intra.sqlconsole.platform.http.ApiRouter;
import com.intra.sqlconsole.platform.json.Json;
import com.intra.sqlconsole.platform.security.PasswordHasher;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 离线 HTTP 端到端回归：用伪 JDBC 驱动模拟 Oracle，验证
 * 登录 -> 选择目标库 -> 执行 DML -> 审计列表可见 的完整链路。
 *
 * 重点回归：/api/logs 与 /api/admin/users 必须返回 JSON 对象（含 total/rows），
 * 而不是把分页 POJO 序列化成一个字符串，导致页面「执行成功但没有记录」。
 */
public final class HttpAuditTest {

    private static final int PORT = 18083;
    private static final String BASE = "http://127.0.0.1:" + PORT;
    private static final String ADMIN_HASH =
            "$PBKDF2$120000$8ZTdD/tWl6qxBOiGaJsyNA==$1P89oOvB2lvS5NBAb1MwWbWwKSM/QSIGA9qSzcoHcwE=";

    private static final List<Map<String, Object>> LOGS = new ArrayList<Map<String, Object>>();
    private static long logSeq = 100;

    /** 伪用户表：admin / tester / operator，后两者的口令散列在启动时现算。 */
    private static final List<Map<String, Object>> USERS = new ArrayList<Map<String, Object>>();
    /** 伪登录审计表 APP_LOGIN_LOG。 */
    private static final List<Map<String, Object>> LOGIN_LOGS = new ArrayList<Map<String, Object>>();
    private static long loginSeq = 0;
    /** 伪归档表 APP_EXEC_LOG_ARCHIVE。 */
    private static final List<Map<String, Object>> ARCHIVE = new ArrayList<Map<String, Object>>();

    private static final List<String> EXEC_COLUMNS = Arrays.asList(
            "LOG_ID", "USERNAME", "DB_NAME", "SQL_TEXT", "SQL_PREVIEW", "SQL_TYPES",
            "STATEMENT_COUNT", "EXEC_STATUS", "AFFECTED_ROWS", "ERROR_MESSAGE",
            "CLIENT_IP", "REQUEST_ID", "STARTED_AT", "FINISHED_AT", "DURATION_MS");
    /** 归档表比热表多一个 ARCHIVED_AT。 */
    private static final List<String> ARCHIVE_COLUMNS = Arrays.asList(
            "LOG_ID", "USERNAME", "DB_NAME", "SQL_TEXT", "SQL_PREVIEW", "SQL_TYPES",
            "STATEMENT_COUNT", "EXEC_STATUS", "AFFECTED_ROWS", "ERROR_MESSAGE",
            "CLIENT_IP", "REQUEST_ID", "STARTED_AT", "FINISHED_AT", "DURATION_MS", "ARCHIVED_AT");
    private static final List<String> USER_COLUMNS = Arrays.asList(
            "USERNAME", "DISPLAY_NAME", "USER_ROLE", "IS_ENABLED", "CREATED_AT",
            "CREATED_BY", "UPDATED_AT", "PASSWORD_HASH");

    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        DriverManager.registerDriver(fakeDriver());
        seedUsers();

        Path home = Files.createTempDirectory("dml-audit-");
        Files.createDirectories(home.resolve("config"));
        Files.createDirectories(home.resolve("lib"));
        Files.createDirectories(home.resolve("webroot"));
        Files.write(home.resolve("webroot/console.html"),
                "<html><body>console</body></html>".getBytes(StandardCharsets.UTF_8));
        Files.write(home.resolve("lib/ojdbc8.jar"), new byte[0]);
        Files.write(home.resolve("config/app.properties"), config().getBytes(StandardCharsets.UTF_8));
        System.setProperty("app.home", home.toAbsolutePath().toString());

        AppConfig config = AppConfig.load();
        DbManager databases = new DbManager(config);
        Db.init(databases);
        AppServices app = new AppServices();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
        server.createContext("/", new ApiRouter(app));
        server.start();
        try {
            run();
        } finally {
            server.stop(0);
            databases.close();
        }

        System.out.println();
        if (failed > 0) {
            System.out.println("审计链路测试失败：" + failed + " 项");
            System.exit(1);
        }
        System.out.println("审计链路测试全部通过");
    }

    private static void run() throws Exception {
        // 静态资源与构建版本：路径带空白不应 404，缺失文件必须如实返回 404
        Resp page = call("GET", "/console.html", null, null, false);
        check("静态页面可访问", page.code == 200 && page.body.contains("console"),
                page.code + " " + page.body);
        check("响应头带构建版本", page.version != null && !page.version.trim().isEmpty(),
                String.valueOf(page.version));

        Resp spaced = call("GET", "/%20console.html", null, null, false);
        check("路径前导空格被规范化", spaced.code == 200, spaced.code + " " + spaced.body);

        Resp missing = call("GET", "/no-such-file.js", null, null, false);
        check("缺失静态资源返回 404", missing.code == 404, String.valueOf(missing.code));

        Map<String, Object> healthBody = asObject(call("GET", "/health", null, null, false), "健康检查");
        check("健康检查带版本号", String.valueOf(healthBody.get("version")).matches("[0-9].*"),
                String.valueOf(healthBody.get("version")));

        // 口令错误必须稳定返回 401（线上日志出现 401 属于正常现象，不是故障）
        Resp badLogin = call("POST", "/api/auth/login",
                "{\"username\":\"admin\",\"password\":\"wrong-password\"}", null, true);
        check("错误口令返回 401", badLogin.code == 401, badLogin.code + " " + badLogin.body);
        check("401 带稳定错误码", badLogin.body.contains("UNAUTHORIZED"), badLogin.body);

        Resp login = call("POST", "/api/auth/login",
                "{\"username\":\"admin\",\"password\":\"Admin@123456\"}", null, true);
        Map<String, Object> loginBody = asObject(login, "登录");
        check("登录成功", login.code == 200 && "ADMIN".equals(loginBody.get("role")),
                login.code + " " + login.body);
        String cookie = firstCookie(login.setCookie);
        check("返回会话 Cookie", cookie != null && cookie.startsWith("DSC_SESSION="),
                String.valueOf(login.setCookie));

        asObject(call("GET", "/api/auth/me", null, cookie, false), "当前用户");
        Map<String, Object> dbs = asObject(call("GET", "/api/databases", null, cookie, false), "数据库列表");
        check("目标库列表包含 FAKEDB", ((List<?>) dbs.get("items")).size() == 1, String.valueOf(dbs));

        Map<String, Object> before = asObject(call("GET", "/api/logs?page=1&size=10", null, cookie, false),
                "执行前日志");
        check("执行前日志 total=0", total(before) == 0, String.valueOf(before.get("total")));
        check("执行前 rows 是空数组", rows(before).isEmpty(), String.valueOf(before.get("rows")));

        String sql = "UPDATE demo_order SET status = 'CLOSED' WHERE order_no = 'SO001'";
        Map<String, Object> exec = asObject(call("POST", "/api/execute",
                "{\"sql\":\"" + sql + "\",\"db\":\"FAKEDB\"}", cookie, true), "执行结果");
        check("执行返回 SUCCESS", "SUCCESS".equals(exec.get("status")), String.valueOf(exec));
        check("执行影响 1 行", number(exec.get("affectedRows")) == 1, String.valueOf(exec.get("affectedRows")));
        long logId = number(exec.get("logId"));
        check("执行结果返回审计记录号", logId > 0, String.valueOf(exec.get("logId")));

        Map<String, Object> after = asObject(call("GET", "/api/logs?page=1&size=10", null, cookie, false),
                "执行后日志");
        List<Map<String, Object>> rows = rows(after);
        check("执行后日志 total>=1", total(after) >= 1, String.valueOf(after.get("total")));
        check("执行后日志列表非空", !rows.isEmpty(), String.valueOf(after));
        if (!rows.isEmpty()) {
            Map<String, Object> row = rows.get(0);
            check("最新记录状态 SUCCESS", "SUCCESS".equals(row.get("exec_status")),
                    String.valueOf(row.get("exec_status")));
            check("最新记录带目标库 FAKEDB", "FAKEDB".equals(row.get("db_name")),
                    String.valueOf(row.get("db_name")));
            check("最新记录 ID 与执行结果一致", String.valueOf(logId).equals(String.valueOf(row.get("log_id"))),
                    row.get("log_id") + " vs " + logId);
            check("时间列已转为字符串", row.get("started_at") instanceof String,
                    String.valueOf(row.get("started_at")));
            check("时间列内容可读", "2026-11-30 15:45:03".equals(row.get("started_at")),
                    String.valueOf(row.get("started_at")));
        }

        Map<String, Object> detail = asObject(call("GET", "/api/logs/" + logId, null, cookie, false), "日志详情");
        check("日志详情包含 SQL 原文", String.valueOf(detail.get("sql_text")).contains("demo_order"),
                String.valueOf(detail.get("sql_text")));

        Resp blocked = call("POST", "/api/execute",
                "{\"sql\":\"DELETE FROM demo_order\",\"db\":\"FAKEDB\"}", cookie, true);
        check("无 WHERE 的 DELETE 被服务端阻断", blocked.code == 422, blocked.code + " " + blocked.body);

        Map<String, Object> afterBlocked = asObject(
                call("GET", "/api/logs?page=1&size=10", null, cookie, false), "阻断后日志");
        check("被阻断的语句也写入审计", total(afterBlocked) == 2, String.valueOf(afterBlocked.get("total")));
        boolean hasBlocked = false;
        for (Map<String, Object> row : rows(afterBlocked)) {
            if ("BLOCKED".equals(row.get("exec_status"))) {
                hasBlocked = true;
            }
        }
        check("审计中存在 BLOCKED 状态", hasBlocked, String.valueOf(afterBlocked.get("rows")));

        Map<String, Object> adminLogs = asObject(
                call("GET", "/api/admin/logs?page=1&size=10", null, cookie, false), "管理员审计");
        check("管理员审计列表非空", rows(adminLogs).size() == 2, String.valueOf(adminLogs.get("total")));

        Map<String, Object> users = asObject(
                call("GET", "/api/admin/users?page=1&size=10", null, cookie, false), "用户列表");
        check("用户列表是对象且非空", rows(users).size() == 3, String.valueOf(users));

        Map<String, Object> stats = asObject(call("GET", "/api/admin/stats", null, cookie, false), "统计");
        check("统计 success 计数>=1", number(stats.get("success")) >= 1, String.valueOf(stats.get("success")));
        check("统计 blocked 计数>=1", number(stats.get("blocked")) >= 1, String.valueOf(stats.get("blocked")));
        check("统计默认维度为本周", "week".equals(stats.get("range")), String.valueOf(stats.get("range")));
        check("统计含时间窗", stats.get("from") != null && stats.get("to") != null, String.valueOf(stats));
        check("统计含按库排行榜对象", stats.get("byDatabase") instanceof Map
                && ((Map<?, ?>) stats.get("byDatabase")).get("items") instanceof List,
                String.valueOf(stats.get("byDatabase")));
        check("统计含按用户排行榜对象", stats.get("byUser") instanceof Map
                && ((Map<?, ?>) stats.get("byUser")).get("items") instanceof List,
                String.valueOf(stats.get("byUser")));
        check("统计含类型分布", stats.get("byType") instanceof List
                && ((List<?>) stats.get("byType")).size() == 4, String.valueOf(stats.get("byType")));
        check("统计含趋势分桶", stats.get("trend") instanceof List, String.valueOf(stats.get("trend")));

        Map<String, Object> monthStats = asObject(
                call("GET", "/api/admin/stats?range=month", null, cookie, false), "本月统计");
        check("支持本月维度", "month".equals(monthStats.get("range")), String.valueOf(monthStats.get("range")));
        Map<String, Object> yearStats = asObject(
                call("GET", "/api/admin/stats?range=year", null, cookie, false), "本年统计");
        check("支持本年维度", "year".equals(yearStats.get("range")), String.valueOf(yearStats.get("range")));
        check("本年趋势按月分桶", "month".equals(yearStats.get("bucket")), String.valueOf(yearStats.get("bucket")));
        Map<String, Object> customStats = asObject(
                call("GET", "/api/admin/stats?range=custom&from=2026-11-01&to=2026-11-30", null, cookie, false),
                "自定义统计");
        check("支持自定义维度", "custom".equals(customStats.get("range")), String.valueOf(customStats.get("range")));
        Resp badRange = call("GET", "/api/admin/stats?range=quarter", null, cookie, false);
        check("非法维度返回 400", badRange.code == 400, badRange.code + " " + badRange.body);

        // 行数阈值：DELETE 影响 60 行（> 上限 50）必须整体回滚并记 BLOCKED
        long beforeBig = total(asObject(call("GET", "/api/logs?page=1&size=50", null, cookie, false), "阈值前日志"));
        Resp tooMany = call("POST", "/api/execute",
                "{\"sql\":\"DELETE FROM big_table WHERE flag = 'X'\",\"db\":\"FAKEDB\"}", cookie, true);
        check("超行数阈值返回 422", tooMany.code == 422, tooMany.code + " " + tooMany.body);
        check("超行数阈值带稳定错误码", tooMany.body.contains("ROW_LIMIT_EXCEEDED"), tooMany.body);
        long afterBig = total(asObject(call("GET", "/api/logs?page=1&size=50", null, cookie, false), "阈值后日志"));
        check("超阈值同样写入审计", afterBig == beforeBig + 1, beforeBig + " -> " + afterBig);

        Map<String, Object> dbs2 = asObject(call("GET", "/api/databases", null, cookie, false), "数据库列表2");
        check("前端可读取行数阈值", number(dbs2.get("maxWriteRows")) == 50, String.valueOf(dbs2.get("maxWriteRows")));

        String querySql = "SELECT ORDER_NO, ORDER_CODE, STATUS, CREATED_AT FROM demo_order ORDER BY ORDER_NO";
        Map<String, Object> q1 = asObject(call("POST", "/api/execute",
                "{\"sql\":\"" + querySql + "\",\"db\":\"FAKEDB\",\"page\":1,\"pageSize\":2}",
                cookie, true), "查询第一页");
        check("查询返回 kind=QUERY", "QUERY".equals(q1.get("kind")), String.valueOf(q1.get("kind")));
        check("查询不影响行数", number(q1.get("affectedRows")) == 0, String.valueOf(q1.get("affectedRows")));
        check("查询结果带审计记录号", number(q1.get("logId")) > 0, String.valueOf(q1.get("logId")));

        List<?> columns = q1.get("columns") instanceof List ? (List<?>) q1.get("columns") : null;
        check("返回列定义不含分页伪列", columns != null && columns.size() == 4, String.valueOf(columns));
        check("列定义带名称与类型", columns != null && columns.size() == 4
                && ((Map<?, ?>) columns.get(0)).get("name") != null
                && ((Map<?, ?>) columns.get(0)).get("type") != null, String.valueOf(columns));

        List<?> page1 = q1.get("rows") instanceof List ? (List<?>) q1.get("rows") : null;
        check("第一页按 pageSize 返回 2 行", page1 != null && page1.size() == 2, String.valueOf(page1));
        check("还有下一页 hasMore=true", Boolean.TRUE.equals(q1.get("hasMore")),
                String.valueOf(q1.get("hasMore")));

        Map<String, Object> q3 = asObject(call("POST", "/api/execute",
                "{\"sql\":\"" + querySql + "\",\"db\":\"FAKEDB\",\"page\":3,\"pageSize\":2}",
                cookie, true), "查询第三页");
        List<?> page3 = q3.get("rows") instanceof List ? (List<?>) q3.get("rows") : null;
        check("最后一页只返回剩余 1 行", page3 != null && page3.size() == 1, String.valueOf(page3));
        check("末页 hasMore=false", Boolean.FALSE.equals(q3.get("hasMore")), String.valueOf(q3.get("hasMore")));

        Map<String, Object> q2 = asObject(call("POST", "/api/execute",
                "{\"sql\":\"" + querySql + "\",\"db\":\"FAKEDB\",\"page\":2,\"pageSize\":2}",
                cookie, true), "查询第二页");
        List<?> page2 = q2.get("rows") instanceof List ? (List<?>) q2.get("rows") : null;
        check("第二页返回 2 行", page2 != null && page2.size() == 2, String.valueOf(page2));
        check("NULL 值保持为 null 交给前端灰显", page2 != null && page2.size() == 2
                && ((List<?>) page2.get(1)).get(2) == null, String.valueOf(page2));

        Resp forUpdate = call("POST", "/api/execute",
                "{\"sql\":\"SELECT * FROM demo_order FOR UPDATE\",\"db\":\"FAKEDB\"}", cookie, true);
        check("SELECT FOR UPDATE 被服务端阻断", forUpdate.code == 422,
                forUpdate.code + " " + forUpdate.body);

        Map<String, Object> afterQuery = asObject(
                call("GET", "/api/logs?page=1&size=20", null, cookie, false), "查询后日志");
        boolean hasSelectAudit = false;
        for (Map<String, Object> row : rows(afterQuery)) {
            if ("SELECT".equals(row.get("sql_types"))) {
                hasSelectAudit = true;
            }
        }
        check("查询也写入审计（sql_types=SELECT）", hasSelectAudit, String.valueOf(afterQuery.get("total")));

        // ---------------- 导出 CSV ----------------
        Resp exportSelf = call("GET", "/api/logs/export", null, cookie, false);
        check("导出接口返回 200", exportSelf.code == 200, exportSelf.code + " " + exportSelf.body);
        check("导出响应是 CSV 附件",
                exportSelf.contentType != null && exportSelf.contentType.startsWith("text/csv")
                        && exportSelf.disposition != null
                        && exportSelf.disposition.contains("attachment")
                        && exportSelf.disposition.contains(".csv"),
                exportSelf.contentType + " | " + exportSelf.disposition);
        check("导出内容带 UTF-8 BOM", exportSelf.body.startsWith("\uFEFF"), exportSelf.body.substring(0, 8));
        check("导出表头含关键列",
                exportSelf.body.contains("记录ID") && exportSelf.body.contains("请求号")
                        && exportSelf.body.contains("SQL"), exportSelf.body.substring(0, 120));
        check("导出数据行数不少于审计条数",
                countLines(exportSelf.body) >= LOGS.size() + 1,
                countLines(exportSelf.body) + " vs " + LOGS.size());
        check("导出含完整 SQL 原文列", exportSelf.body.contains("\"SQL\""),
                exportSelf.body.length() > 200 ? exportSelf.body.substring(0, 200) : exportSelf.body);
        Resp exportNoAuth = call("GET", "/api/logs/export", null, null, false);
        check("未登录不能导出", exportNoAuth.code == 401, exportNoAuth.code + " " + exportNoAuth.body);
        Resp exportAdmin = call("GET", "/api/admin/logs/export?status=SUCCESS", null, cookie, false);
        check("管理员导出返回 200", exportAdmin.code == 200, exportAdmin.code + " " + exportAdmin.body);

        // ---------------- 登录审计 ----------------
        check("登录成功写入审计", countLogin("admin", "Y") >= 1, String.valueOf(LOGIN_LOGS.size()));
        check("登录失败写入审计", countLogin("admin", "N") >= 1, String.valueOf(LOGIN_LOGS.size()));

        // ---------------- 禁用账号后旧会话必须立刻失效 ----------------
        Resp testerLogin = call("POST", "/api/auth/login",
                "{\"username\":\"tester\",\"password\":\"Tester@123456\"}", null, true);
        String testerCookie = firstCookie(testerLogin.setCookie);
        check("普通用户登录成功", testerLogin.code == 200, testerLogin.code + " " + testerLogin.body);
        Resp testerMe = call("GET", "/api/auth/me", null, testerCookie, false);
        check("普通用户会话可用", testerMe.code == 200, testerMe.code + " " + testerMe.body);
        Resp testerExport = call("GET", "/api/admin/logs/export", null, testerCookie, false);
        check("普通用户不能导出全量审计", testerExport.code == 403,
                testerExport.code + " " + testerExport.body);

        // 场景一：绕过接口直接改库（模拟 DBA 手工禁用），靠会话回查兜底
        setEnabled("tester", "N");
        Resp meAfterDbFlip = call("GET", "/api/auth/me", null, testerCookie, false);
        check("直接改库禁用后旧会话 401", meAfterDbFlip.code == 401,
                meAfterDbFlip.code + " " + meAfterDbFlip.body);
        setEnabled("tester", "Y");

        // 场景二：管理员通过接口禁用，必须立即失效该用户全部会话
        Resp testerLogin2 = call("POST", "/api/auth/login",
                "{\"username\":\"tester\",\"password\":\"Tester@123456\"}", null, true);
        String testerCookie2 = firstCookie(testerLogin2.setCookie);
        check("重新登录成功", testerLogin2.code == 200, testerLogin2.code + " " + testerLogin2.body);

        Resp disable = call("PUT", "/api/admin/users/tester", "{\"enabled\":false}", cookie, true);
        Map<String, Object> disableBody = asObject(disable, "禁用账号");
        check("管理员禁用账号成功", disable.code == 200, disable.code + " " + disable.body);
        check("禁用时立即失效其全部会话", number(disableBody.get("sessionsInvalidated")) == 1,
                String.valueOf(disableBody));

        Resp meAfterDisable = call("GET", "/api/auth/me", null, testerCookie2, false);
        check("禁用后旧会话立刻 401", meAfterDisable.code == 401,
                meAfterDisable.code + " " + meAfterDisable.body);
        Resp execAfterDisable = call("POST", "/api/execute",
                "{\"sql\":\"UPDATE demo_order SET status = 'X' WHERE order_no = 'SO001'\",\"db\":\"FAKEDB\"}",
                testerCookie2, true);
        check("禁用后旧会话不能执行 SQL", execAfterDisable.code == 401,
                execAfterDisable.code + " " + execAfterDisable.body);

        // ---------------- 登录防爆破 ----------------
        int rejected = 0;
        for (int i = 0; i < 3; i++) {
            Resp bad = call("POST", "/api/auth/login",
                    "{\"username\":\"operator\",\"password\":\"WrongPass123\"}", null, true);
            if (bad.code == 401) {
                rejected++;
            }
        }
        check("连续失败仍返回 401", rejected == 3, String.valueOf(rejected));
        Resp locked = call("POST", "/api/auth/login",
                "{\"username\":\"operator\",\"password\":\"Operator@123456\"}", null, true);
        check("超过阈值后即使口令正确也被锁定", locked.code == 429, locked.code + " " + locked.body);
        check("锁定带稳定错误码", locked.body.contains("LOGIN_LOCKED"), locked.body);
        check("被锁定的尝试同样写入审计", countLogin("operator", "N") >= 4, String.valueOf(LOGIN_LOGS.size()));

        // 伪造 XFF 不应绕过锁定：服务端未配置可信代理，所有失败都算同一个真实来源 IP
        Resp xffLocked = null;
        for (int i = 0; i < 3; i++) {
            xffLocked = callWithHeader("POST", "/api/auth/login",
                    "{\"username\":\"xffuser\",\"password\":\"WrongPass123\"}", true,
                    "X-Forwarded-For", "203.0.113." + (10 + i));
        }
        Resp xffCorrect = callWithHeader("POST", "/api/auth/login",
                "{\"username\":\"xffuser\",\"password\":\"WrongPass123\"}", true,
                "X-Forwarded-For", "203.0.113.99");
        check("伪造 XFF 不能绕过登录锁定", xffCorrect.code == 429,
                xffCorrect.code + " " + xffCorrect.body + " (last bad=" + xffLocked.code + ")");

        // ---------------- 审计归档 ----------------
        long hotBefore = LOGS.size();
        Resp archive = call("POST", "/api/admin/maintenance/archive?days=0", null, cookie, true);
        Map<String, Object> archiveBody = asObject(archive, "审计归档");
        check("归档接口返回 200", archive.code == 200, archive.code + " " + archive.body);
        check("归档条数等于热表条数", number(archiveBody.get("archived")) == hotBefore,
                archiveBody.get("archived") + " vs " + hotBefore);
        check("归档后热表清空", LOGS.isEmpty(), String.valueOf(LOGS.size()));
        check("归档表保留完整记录", ARCHIVE.size() == hotBefore, String.valueOf(ARCHIVE.size()));
        Map<String, Object> afterArchive = asObject(
                call("GET", "/api/logs?page=1&size=10", null, cookie, false), "归档后日志");
        check("归档后执行记录列表为空", total(afterArchive) == 0, String.valueOf(afterArchive.get("total")));

        // ---------------- 归档数据仍可查 ----------------
        Map<String, Object> archivedList = asObject(
                call("GET", "/api/admin/archive/logs?page=1&size=10", null, cookie, false), "归档列表");
        check("管理员可查归档记录", total(archivedList) == hotBefore && !rows(archivedList).isEmpty(),
                String.valueOf(archivedList.get("total")));
        check("归档列表带归档时间列",
                !rows(archivedList).isEmpty() && rows(archivedList).get(0).containsKey("archived_at"),
                String.valueOf(rows(archivedList).isEmpty() ? null : rows(archivedList).get(0).keySet()));

        Object archivedId = rows(archivedList).isEmpty() ? -1 : rows(archivedList).get(0).get("log_id");
        Resp archivedDetail = call("GET", "/api/logs/" + archivedId, null, cookie, false);
        Map<String, Object> detailBody = asObject(archivedDetail, "归档详情");
        check("归档记录详情不再 404", archivedDetail.code == 200, archivedDetail.code + " " + archivedDetail.body);
        check("归档详情保留完整 SQL", detailBody.get("sql_text") != null, String.valueOf(detailBody.keySet()));
        check("归档详情带 archived 标记", Boolean.TRUE.equals(detailBody.get("archived")),
                String.valueOf(detailBody.get("archived")));

        Map<String, Object> byId = asObject(
                call("GET", "/api/admin/archive/logs?logId=" + archivedId, null, cookie, false), "按ID查归档");
        check("归档支持按记录 ID 精确查询", total(byId) == 1 && rows(byId).size() == 1,
                String.valueOf(byId.get("total")));

        // ---------------- 用户自助改密码（放在最后：改密会失效全部会话） ----------------
        Resp badOld = call("POST", "/api/auth/change-password",
                "{\"oldPassword\":\"WrongOld@123\",\"newPassword\":\"NewPass@2026\"}", cookie, true);
        check("改密码旧口令错误被拒", badOld.code == 401, badOld.code + " " + badOld.body);

        Resp weakNew = call("POST", "/api/auth/change-password",
                "{\"oldPassword\":\"Admin@123456\",\"newPassword\":\"simple\"}", cookie, true);
        check("改密码新口令强度不足被拒", weakNew.code == 400, weakNew.code + " " + weakNew.body);

        Resp changed = call("POST", "/api/auth/change-password",
                "{\"oldPassword\":\"Admin@123456\",\"newPassword\":\"NewPass@2026\"}", cookie, true);
        Map<String, Object> changedBody = asObject(changed, "改密结果");
        check("改密码成功", changed.code == 200 && Boolean.TRUE.equals(changedBody.get("passwordChanged")),
                changed.code + " " + changed.body);
        check("改密失效了会话", number(changedBody.get("sessionsInvalidated")) >= 1,
                String.valueOf(changedBody.get("sessionsInvalidated")));
        check("改密响应清除了 Cookie", changed.setCookie != null && changed.setCookie.contains("Max-Age=0"),
                String.valueOf(changed.setCookie));

        Resp meAfterChange = call("GET", "/api/auth/me", null, cookie, false);
        check("改密后旧会话立即失效", meAfterChange.code == 401,
                meAfterChange.code + " " + meAfterChange.body);
        Resp reloginOld = call("POST", "/api/auth/login",
                "{\"username\":\"admin\",\"password\":\"Admin@123456\"}", null, true);
        check("旧口令无法登录", reloginOld.code == 401, reloginOld.code + " " + reloginOld.body);
        Resp reloginNew = call("POST", "/api/auth/login",
                "{\"username\":\"admin\",\"password\":\"NewPass@2026\"}", null, true);
        check("新口令可以登录", reloginNew.code == 200, reloginNew.code + " " + reloginNew.body);
    }

    // ---------------------------------------------------------------- 断言工具

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Resp resp, String label) {
        Object parsed = null;
        try {
            parsed = Json.parse(resp.body);
        } catch (RuntimeException e) {
            check(label + " 响应是合法 JSON", false, resp.body);
            return new LinkedHashMap<String, Object>();
        }
        boolean ok = parsed instanceof Map;
        check(label + " 响应是 JSON 对象（不是字符串）", ok,
                resp.body.length() > 240 ? resp.body.substring(0, 240) : resp.body);
        return ok ? (Map<String, Object>) parsed : new LinkedHashMap<String, Object>();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> body) {
        Object rows = body.get("rows");
        return rows instanceof List ? (List<Map<String, Object>>) rows : new ArrayList<Map<String, Object>>();
    }

    private static long total(Map<String, Object> body) {
        return number(body.get("total"));
    }

    private static long number(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : -1;
    }

    /** 统计 CSV 行数（按 CRLF 计数，表头算一行）。 */
    private static int countLines(String body) {
        int n = 0;
        for (int i = 0; i < body.length() - 1; i++) {
            if (body.charAt(i) == '\r' && body.charAt(i + 1) == '\n') {
                n++;
            }
        }
        return n;
    }

    private static void check(String label, boolean ok, String detail) {
        System.out.println((ok ? "[PASS] " : "[FAIL] ") + label + (ok || detail == null ? "" : " -> " + detail));
        if (!ok) {
            failed++;
        }
    }

    // ---------------------------------------------------------------- HTTP

    private static final class Resp {
        final int code;
        final String body;
        final String setCookie;
        final String version;
        final String contentType;
        final String disposition;

        Resp(int code, String body, String setCookie, String version,
             String contentType, String disposition) {
            this.code = code;
            this.body = body;
            this.setCookie = setCookie;
            this.version = version;
            this.contentType = contentType;
            this.disposition = disposition;
        }
    }

    private static Resp callWithHeader(String method, String path, String body, boolean csrf,
                                       String header, String value) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + path).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(8000);
        if (csrf) {
            conn.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        }
        if (header != null) {
            conn.setRequestProperty(header, value);
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = in == null ? "" : read(in);
        conn.disconnect();
        return new Resp(code, text, null, null, null, null);
    }

    private static Resp call(String method, String path, String body, String cookie, boolean csrf)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + path).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(8000);
        if (csrf) {
            conn.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        }
        if (cookie != null) {
            conn.setRequestProperty("Cookie", cookie);
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = conn.getResponseCode();
        String setCookie = conn.getHeaderField("Set-Cookie");
        String version = conn.getHeaderField("X-App-Version");
        String contentType = conn.getHeaderField("Content-Type");
        String disposition = conn.getHeaderField("Content-Disposition");
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = in == null ? "" : read(in);
        conn.disconnect();
        return new Resp(code, text, setCookie, version, contentType, disposition);
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String firstCookie(String setCookie) {
        if (setCookie == null) {
            return null;
        }
        int semi = setCookie.indexOf(';');
        return semi < 0 ? setCookie : setCookie.substring(0, semi);
    }

    private static String config() {
        return "server.port=" + PORT + "\n"
                + "db.url=jdbc:fake:meta\n"
                + "db.user=fake\n"
                + "db.password=fake\n"
                + "db.pool.size=4\n"
                + "databases=FAKEDB\n"
                + "target.FAKEDB.label=测试目标库\n"
                + "target.FAKEDB.url=jdbc:fake:target\n"
                + "target.FAKEDB.user=fake\n"
                + "target.FAKEDB.password=fake\n"
                + "security.login.max.failures=3\n"
                + "security.login.lock.minutes=10\n"
                + "security.session.recheck.seconds=0\n"
                + "audit.retention.enabled=false\n"
                + "audit.retention.days=0\n"
                + "audit.retention.batch.size=2\n"
                + "audit.retention.max.batches=50\n"
                + "log.level=ERROR\n";
    }

    // ---------------------------------------------------------------- 伪 JDBC 驱动

    private static Driver fakeDriver() {
        return (Driver) proxy(Driver.class, new InvocationHandler() {
            @Override
            public Object invoke(Object target, Method method, Object[] args) {
                String n = method.getName();
                if ("connect".equals(n)) {
                    String url = (String) args[0];
                    return accepts(url) ? connection(url) : null;
                }
                if ("acceptsURL".equals(n)) {
                    return accepts((String) args[0]);
                }
                if ("getPropertyInfo".equals(n)) {
                    return new DriverPropertyInfo[0];
                }
                if ("getMajorVersion".equals(n)) {
                    return 1;
                }
                if ("getMinorVersion".equals(n)) {
                    return 0;
                }
                if ("jdbcCompliant".equals(n)) {
                    return Boolean.FALSE;
                }
                if ("getParentLogger".equals(n)) {
                    return java.util.logging.Logger.getLogger("fake-oracle");
                }
                return defaultValue(method.getReturnType());
            }
        });
    }

    private static boolean accepts(String url) {
        return url != null && url.startsWith("jdbc:fake:");
    }

    private static Connection connection(final String url) {
        return (Connection) proxy(Connection.class, new InvocationHandler() {
            @Override
            public Object invoke(Object target, Method method, Object[] args) {
                String n = method.getName();
                if ("prepareStatement".equals(n)) {
                    return prepared((String) args[0]);
                }
                if ("createStatement".equals(n)) {
                    return statement();
                }
                if ("isClosed".equals(n)) {
                    return Boolean.FALSE;
                }
                if ("isValid".equals(n)) {
                    return Boolean.TRUE;
                }
                if ("getAutoCommit".equals(n)) {
                    return Boolean.TRUE;
                }
                if ("toString".equals(n)) {
                    return "FakeConnection[" + url + "]";
                }
                return defaultValue(method.getReturnType());
            }
        });
    }

    private static PreparedStatement prepared(final String sql) {
        final Map<Integer, Object> params = new HashMap<Integer, Object>();
        return (PreparedStatement) proxy(PreparedStatement.class, new InvocationHandler() {
            @Override
            public Object invoke(Object target, Method method, Object[] args) throws Throwable {
                String n = method.getName();
                if ("setNull".equals(n)) {
                    params.put((Integer) args[0], null);
                    return null;
                }
                if (n.startsWith("set") && args != null && args.length >= 2 && args[0] instanceof Integer) {
                    params.put((Integer) args[0], args[1]);
                    return null;
                }
                if ("executeQuery".equals(n)) {
                    return resultSet(query(sql, params));
                }
                if ("executeUpdate".equals(n)) {
                    return executeUpdate(sql, params);
                }
                return defaultValue(method.getReturnType());
            }
        });
    }

    private static Statement statement() {
        return (Statement) proxy(Statement.class, new InvocationHandler() {
            @Override
            public Object invoke(Object target, Method method, Object[] args) throws Throwable {
                String n = method.getName();
                if ("executeQuery".equals(n)) {
                    return resultSet(query((String) args[0], new HashMap<Integer, Object>()));
                }
                if ("executeUpdate".equals(n)) {
                    return executeUpdate((String) args[0], new HashMap<Integer, Object>());
                }
                return defaultValue(method.getReturnType());
            }
        });
    }

    private static Object proxy(Class<?> type, InvocationHandler handler) {
        return Proxy.newProxyInstance(HttpAuditTest.class.getClassLoader(),
                new Class<?>[]{type}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    // ---------------------------------------------------------------- SQL 分派

    private static final class Rows {
        final List<String> columns = new ArrayList<String>();
        final List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();

        Rows one(String column, Object value) {
            columns.add(column);
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put(column, value);
            rows.add(row);
            return this;
        }
    }

    /** 伪驱动：按 LOG_ID 绑定参数过滤（详情查询与列表的精确筛选共用）。 */
    private static List<Map<String, Object>> byLogId(List<Map<String, Object>> source, String sql,
                                                     Map<Integer, Object> params) {
        if (!sql.toUpperCase(Locale.ROOT).contains("LOG_ID = ?") || params.get(1) == null) {
            return source;
        }
        String id = String.valueOf(params.get(1));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : source) {
            if (id.equals(String.valueOf(row.get("LOG_ID")))) {
                out.add(row);
            }
        }
        return out;
    }

    private static Rows query(String sql, Map<Integer, Object> params) {
        String u = sql.toUpperCase(Locale.ROOT);
        Rows r = new Rows();
        // 查询分页壳：ROWNUM 窗口 + 伪列 __RN__，模拟 Oracle 11g 分页行为
        if (u.contains("__RN__") && u.contains("DEMO_ORDER")) {
            r.columns.addAll(Arrays.asList("ORDER_NO", "ORDER_CODE", "STATUS", "CREATED_AT", "__RN__"));
            long end = asLong(params.get(1));
            long start = asLong(params.get(2));
            List<Map<String, Object>> all = demoOrders();
            for (int i = 0; i < all.size(); i++) {
                long rn = i + 1;
                if (rn > end) {
                    break;
                }
                if (rn > start) {
                    Map<String, Object> row = new LinkedHashMap<String, Object>(all.get(i));
                    row.put("__RN__", rn);
                    r.rows.add(row);
                }
            }
            return r;
        }
        if (u.contains("SELECT 1 FROM DUAL")) {
            return r.one("N", 1L);
        }
        // 会话回查 / 登录校验：按用户名精确取一行（含 PASSWORD_HASH）
        if (u.contains("FROM APP_USERS") && u.contains("WHERE USERNAME = ?")) {
            r.columns.addAll(USER_COLUMNS);
            String name = String.valueOf(params.get(1));
            for (Map<String, Object> user : USERS) {
                if (name.equalsIgnoreCase(String.valueOf(user.get("USERNAME")))) {
                    r.rows.add(user);
                    break;
                }
            }
            return r;
        }
        // 归档：先取一批待搬迁的 LOG_ID（遵守 ROWNUM <= ? 的批大小）
        if (u.contains("SELECT LOG_ID FROM (SELECT LOG_ID FROM APP_EXEC_LOG")) {
            long limit = asLong(params.get(2));
            r.columns.add("LOG_ID");
            for (Map<String, Object> row : LOGS) {
                if (r.rows.size() >= limit) {
                    break;
                }
                Map<String, Object> id = new LinkedHashMap<String, Object>();
                id.put("LOG_ID", row.get("LOG_ID"));
                r.rows.add(id);
            }
            return r;
        }
        // ---- 统计接口：汇总 / 类型 / 趋势 / 排行榜 ----
        if (u.contains("USER_CNT") && u.contains("DB_CNT")) {
            r.columns.addAll(Arrays.asList("TOTAL", "OK_CNT", "FAIL_CNT", "BLOCK_CNT",
                    "RUN_CNT", "ROWS_SUM", "AVG_MS", "USER_CNT", "DB_CNT"));
            long total = LOGS.size();
            long ok = countStatus("SUCCESS");
            long fail = countStatus("FAILED");
            long blocked = countStatus("BLOCKED");
            long run = countStatus("RUNNING");
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("TOTAL", total);
            row.put("OK_CNT", ok);
            row.put("FAIL_CNT", fail);
            row.put("BLOCK_CNT", blocked);
            row.put("RUN_CNT", run);
            row.put("ROWS_SUM", 1L);
            row.put("AVG_MS", 12L);
            row.put("USER_CNT", (long) distinctUsers());
            row.put("DB_CNT", 1L);
            r.rows.add(row);
            return r;
        }
        if (u.contains("SELECT_CNT")) {
            r.columns.addAll(Arrays.asList("SELECT_CNT", "INSERT_CNT", "UPDATE_CNT", "DELETE_CNT"));
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("SELECT_CNT", (long) countType("SELECT"));
            row.put("INSERT_CNT", (long) countType("INSERT"));
            row.put("UPDATE_CNT", (long) countType("UPDATE"));
            row.put("DELETE_CNT", (long) countType("DELETE"));
            r.rows.add(row);
            return r;
        }
        if (u.contains("TO_CHAR(STARTED_AT")) {
            r.columns.addAll(Arrays.asList("BUCKET", "TOTAL", "OK_CNT", "FAIL_CNT", "BLOCK_CNT"));
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("BUCKET", "2026-11-30");
            row.put("TOTAL", (long) LOGS.size());
            row.put("OK_CNT", (long) countStatus("SUCCESS"));
            row.put("FAIL_CNT", (long) countStatus("FAILED"));
            row.put("BLOCK_CNT", (long) countStatus("BLOCKED"));
            r.rows.add(row);
            return r;
        }
        if (u.contains("AS NAME") && u.contains("GROUP BY")) {
            r.columns.addAll(Arrays.asList("NAME", "TOTAL", "OK_CNT", "FAIL_CNT", "BLOCK_CNT", "ROWS_SUM"));
            boolean byUser = u.contains("GROUP BY USERNAME");
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("NAME", byUser ? "admin" : "FAKEDB");
            row.put("TOTAL", (long) LOGS.size());
            row.put("OK_CNT", (long) countStatus("SUCCESS"));
            row.put("FAIL_CNT", (long) countStatus("FAILED"));
            row.put("BLOCK_CNT", (long) countStatus("BLOCKED"));
            row.put("ROWS_SUM", 1L);
            r.rows.add(row);
            return r;
        }
        if (u.contains("COUNT(DISTINCT DB_NAME)")) {
            return r.one("N", 1L);
        }
        if (u.contains("COUNT(DISTINCT USERNAME)")) {
            return r.one("N", (long) distinctUsers());
        }
        if (u.contains("GROUP BY EXEC_STATUS")) {
            r.columns.addAll(Arrays.asList("STATUS", "CNT"));
            Map<String, Long> counts = new LinkedHashMap<String, Long>();
            for (Map<String, Object> row : LOGS) {
                String status = String.valueOf(row.get("EXEC_STATUS"));
                counts.put(status, counts.containsKey(status) ? counts.get(status) + 1 : 1L);
            }
            for (Map.Entry<String, Long> e : counts.entrySet()) {
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("STATUS", e.getKey());
                row.put("CNT", e.getValue());
                r.rows.add(row);
            }
            return r;
        }
        if (u.contains("GROUP BY USERNAME")) {
            r.columns.addAll(Arrays.asList("USERNAME", "CNT"));
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("USERNAME", "admin");
            row.put("CNT", (long) LOGS.size());
            r.rows.add(row);
            return r;
        }
        if (u.contains("GROUP BY DB_NAME")) {
            r.columns.addAll(Arrays.asList("DB_NAME", "CNT"));
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("DB_NAME", "FAKEDB");
            row.put("CNT", (long) LOGS.size());
            r.rows.add(row);
            return r;
        }
        if (u.contains("COUNT(*) AS N FROM (") || u.contains("COUNT(*) AS N FROM APP_USERS")) {
            if (u.contains("APP_USERS")) {
                return r.one("N", (long) USERS.size());
            }
            // 归档表名同样含 APP_EXEC_LOG，必须先判定
            if (u.contains("APP_EXEC_LOG_ARCHIVE")) {
                return r.one("N", (long) byLogId(ARCHIVE, u, params).size());
            }
            if (u.contains("APP_EXEC_LOG")) {
                return r.one("N", (long) byLogId(LOGS, u, params).size());
            }
            return r.one("N", 1L);
        }
        if (u.contains("SELECT LOG_ID FROM APP_EXEC_LOG WHERE REQUEST_ID")) {
            Object requestId = params.get(1);
            for (Map<String, Object> row : LOGS) {
                if (requestId != null && requestId.equals(row.get("REQUEST_ID"))) {
                    return r.one("LOG_ID", row.get("LOG_ID"));
                }
            }
            return r;
        }
        // 归档表分支必须在 APP_EXEC_LOG 之前：后者是前者的前缀
        if (u.contains("FROM APP_EXEC_LOG_ARCHIVE")) {
            r.columns.addAll(ARCHIVE_COLUMNS);
            r.rows.addAll(byLogId(ARCHIVE, u, params));
            return r;
        }
        if (u.contains("FROM APP_EXEC_LOG")) {
            r.columns.addAll(EXEC_COLUMNS);
            if (u.contains("WHERE LOG_ID = ?")) {
                Object id = params.get(1);
                for (Map<String, Object> row : LOGS) {
                    if (String.valueOf(row.get("LOG_ID")).equals(String.valueOf(id))) {
                        r.rows.add(row);
                        break;
                    }
                }
            } else {
                r.rows.addAll(LOGS);
            }
            return r;
        }
        if (u.contains("FROM APP_USERS")) {
            r.columns.addAll(USER_COLUMNS);
            r.rows.addAll(USERS);
            return r;
        }
        return r.one("N", 0L);
    }

    private static int executeUpdate(String sql, Map<Integer, Object> params) throws SQLException {
        String u = sql.toUpperCase(Locale.ROOT);
        // 必须放在 APP_EXEC_LOG 分支之前：归档表名同样以 INSERT INTO APP_EXEC_LOG 开头
        if (u.startsWith("INSERT INTO APP_EXEC_LOG_ARCHIVE")) {
            int copied = 0;
            for (Object id : params.values()) {
                Map<String, Object> row = findLog(asLong(id));
                if (row != null) {
                    Map<String, Object> copy = new LinkedHashMap<String, Object>(row);
                    copy.put("ARCHIVED_AT", new DriverTime("2026-12-15 10:00:00"));
                    ARCHIVE.add(copy);
                    copied++;
                }
            }
            return copied;
        }
        if (u.startsWith("DELETE FROM APP_EXEC_LOG")) {
            int removed = 0;
            for (Object id : params.values()) {
                if (removeLog(asLong(id)) != null) {
                    removed++;
                }
            }
            return removed;
        }
        if (u.startsWith("INSERT INTO APP_LOGIN_LOG")) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("LOG_ID", ++loginSeq);
            row.put("USERNAME", params.get(1));
            row.put("CLIENT_IP", params.get(2));
            row.put("SUCCESS", params.get(3));
            row.put("REASON", params.get(4));
            row.put("ATTEMPTED_AT", new DriverTime("2026-11-30 15:45:03"));
            LOGIN_LOGS.add(row);
            return 1;
        }
        if (u.startsWith("UPDATE APP_USERS")) {
            // 两种 UPDATE 靠绑定参数个数区分：
            //   updatePassword: SET PASSWORD_HASH=? ... WHERE USERNAME=?  → 2 个参数
            //   update:         SET DISPLAY_NAME=?,USER_ROLE=?,IS_ENABLED=? ... WHERE USERNAME=? → 4 个
            String name = params.size() >= 4 ? String.valueOf(params.get(4)) : String.valueOf(params.get(2));
            for (Map<String, Object> user : USERS) {
                if (name.equalsIgnoreCase(String.valueOf(user.get("USERNAME")))) {
                    if (params.size() >= 4) {
                        user.put("DISPLAY_NAME", params.get(1));
                        user.put("USER_ROLE", params.get(2));
                        user.put("IS_ENABLED", params.get(3));
                    } else {
                        user.put("PASSWORD_HASH", params.get(1));
                    }
                    return 1;
                }
            }
            return 0;
        }
        if (u.startsWith("INSERT INTO APP_EXEC_LOG")) {
            // 模拟 Oracle：LOB/LONG 列之后不能再有非 LONG 的绑定数据，否则 ORA-24816。
            // 真实库上审计写不进去就等于拒绝执行，这里必须同样失败，防止回归。
            int clobIdx = -1;
            int maxIdx = 0;
            for (Map.Entry<Integer, Object> e : params.entrySet()) {
                if (e.getValue() instanceof Reader) {
                    clobIdx = e.getKey();
                }
                maxIdx = Math.max(maxIdx, e.getKey());
            }
            if (clobIdx > 0 && clobIdx < maxIdx) {
                throw new SQLException(
                        "ORA-24816: 在实际的 LONG 或 LOB 列之后提供了扩展的非 LONG 绑定数据");
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            long id = ++logSeq;
            row.put("LOG_ID", id);
            row.put("USERNAME", params.get(1));
            row.put("DB_NAME", params.get(2));
            row.put("SQL_PREVIEW", params.get(3));
            row.put("SQL_TYPES", params.get(4));
            row.put("STATEMENT_COUNT", params.get(5));
            row.put("EXEC_STATUS", params.get(6));
            row.put("AFFECTED_ROWS", params.get(7));
            row.put("ERROR_MESSAGE", params.get(8));
            row.put("CLIENT_IP", params.get(9));
            row.put("REQUEST_ID", params.get(10));
            row.put("STARTED_AT", new DriverTime("2026-11-30 15:45:03"));
            row.put("FINISHED_AT", new DriverTime("2026-11-30 15:45:03"));
            row.put("DURATION_MS", params.get(11));
            // SQL_TEXT（CLOB）必须是最后一个绑定参数，见 ExecutionRepository#insertLog
            row.put("SQL_TEXT", textOf(params.get(12)));
            LOGS.add(row);
            return 1;
        }
        if (u.startsWith("UPDATE APP_EXEC_LOG")) {
            Object id = params.get(5);
            for (Map<String, Object> row : LOGS) {
                if (String.valueOf(row.get("LOG_ID")).equals(String.valueOf(id))) {
                    row.put("EXEC_STATUS", params.get(1));
                    row.put("AFFECTED_ROWS", params.get(2));
                    row.put("ERROR_MESSAGE", params.get(3));
                    row.put("DURATION_MS", params.get(4));
                }
            }
            return 1;
        }
        // 目标库上的用户 DML；big_table 模拟一次删除 60 行，用于验证行数阈值阻断
        if (u.contains("BIG_TABLE")) {
            return 60;
        }
        return 1;
    }

    private static void seedUsers() {
        USERS.add(user("admin", "系统管理员", "ADMIN", ADMIN_HASH));
        USERS.add(user("tester", "补录员", "USER", PasswordHasher.hash("Tester@123456")));
        USERS.add(user("operator", "运维员", "USER", PasswordHasher.hash("Operator@123456")));
    }

    private static Map<String, Object> user(String username, String displayName, String role, String hash) {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("USERNAME", username);
        row.put("DISPLAY_NAME", displayName);
        row.put("USER_ROLE", role);
        row.put("IS_ENABLED", "Y");
        row.put("CREATED_AT", new DriverTime("2026-11-01 09:00:00"));
        row.put("CREATED_BY", "SYSTEM");
        row.put("UPDATED_AT", new DriverTime("2026-11-01 09:00:00"));
        row.put("PASSWORD_HASH", hash);
        return row;
    }

    /** 绕过接口直接改库，模拟 DBA 手工禁用账号。 */
    private static void setEnabled(String username, String enabled) {
        for (Map<String, Object> row : USERS) {
            if (username.equalsIgnoreCase(String.valueOf(row.get("USERNAME")))) {
                row.put("IS_ENABLED", enabled);
            }
        }
    }

    private static int countLogin(String username, String success) {
        int n = 0;
        for (Map<String, Object> row : LOGIN_LOGS) {
            if (username.equalsIgnoreCase(String.valueOf(row.get("USERNAME")))
                    && success.equals(String.valueOf(row.get("SUCCESS")))) {
                n++;
            }
        }
        return n;
    }

    private static Map<String, Object> findLog(long id) {
        for (Map<String, Object> row : LOGS) {
            if (String.valueOf(row.get("LOG_ID")).equals(String.valueOf(id))) {
                return row;
            }
        }
        return null;
    }

    private static Map<String, Object> removeLog(long id) {
        java.util.Iterator<Map<String, Object>> it = LOGS.iterator();
        while (it.hasNext()) {
            Map<String, Object> row = it.next();
            if (String.valueOf(row.get("LOG_ID")).equals(String.valueOf(id))) {
                it.remove();
                return row;
            }
        }
        return null;
    }

    /** 伪表 demo_order 的 5 行数据，第 4 行 STATUS 为 null，用于验证 NULL 的传递。 */
    private static List<Map<String, Object>> demoOrders() {
        String[] status = {"OPEN", "OPEN", "CLOSED", null, "OPEN"};
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < status.length; i++) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("ORDER_NO", (long) (101 + i));
            row.put("ORDER_CODE", "SO" + (20261130001L + i));
            row.put("STATUS", status[i]);
            row.put("CREATED_AT", new DriverTime("2026-11-30 15:4" + i + ":00"));
            list.add(row);
        }
        return list;
    }

    private static long asLong(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static int distinctUsers() {        List<String> names = new ArrayList<String>();
        for (Map<String, Object> row : LOGS) {
            String name = String.valueOf(row.get("USERNAME"));
            if (!names.contains(name)) {
                names.add(name);
            }
        }
        return names.size();
    }

    private static int countStatus(String status) {
        int n = 0;
        for (Map<String, Object> row : LOGS) {
            if (status.equals(String.valueOf(row.get("EXEC_STATUS")))) {
                n++;
            }
        }
        return n;
    }

    private static int countType(String type) {
        int n = 0;
        for (Map<String, Object> row : LOGS) {
            if (String.valueOf(row.get("SQL_TYPES")).toUpperCase(Locale.ROOT).contains(type)) {
                n++;
            }
        }
        return n;
    }

    private static String textOf(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Reader) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[512];
            int n;
            try {
                while ((n = ((Reader) value).read(buf)) != -1) {
                    sb.append(buf, 0, n);
                }
            } catch (Exception ignored) {
                return sb.toString();
            }
            return sb.toString();
        }
        return String.valueOf(value);
    }

    private static ResultSet resultSet(final Rows data) {
        final int[] cursor = {-1};
        return (ResultSet) proxy(ResultSet.class, new InvocationHandler() {
            @Override
            public Object invoke(Object target, Method method, Object[] args) {
                String n = method.getName();
                if ("next".equals(n)) {
                    cursor[0]++;
                    return cursor[0] < data.rows.size();
                }
                if ("getObject".equals(n) || "getString".equals(n)) {
                    Object value = valueAt(data, cursor[0], (Integer) args[0]);
                    return "getString".equals(n) && value != null ? String.valueOf(value) : value;
                }
                if ("getMetaData".equals(n)) {
                    return metaData(data.columns);
                }
                if ("wasNull".equals(n)) {
                    return Boolean.FALSE;
                }
                return defaultValue(method.getReturnType());
            }
        });
    }

    private static Object valueAt(Rows data, int row, int column) {
        if (row < 0 || row >= data.rows.size() || column < 1 || column > data.columns.size()) {
            return null;
        }
        return data.rows.get(row).get(data.columns.get(column - 1));
    }

    private static ResultSetMetaData metaData(final List<String> columns) {
        return (ResultSetMetaData) proxy(ResultSetMetaData.class, new InvocationHandler() {
            @Override
            public Object invoke(Object target, Method method, Object[] args) {
                String n = method.getName();
                if ("getColumnCount".equals(n)) {
                    return columns.size();
                }
                if ("getColumnLabel".equals(n) || "getColumnName".equals(n)) {
                    return columns.get((Integer) args[0] - 1);
                }
                return defaultValue(method.getReturnType());
            }
        });
    }

    /** 模拟 Oracle 驱动返回的 TIMESTAMPTZ：不是 java.sql.Timestamp，只能靠 getString 转字符串。 */
    private static final class DriverTime {
        private final String text;

        DriverTime(String text) {
            this.text = text;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private HttpAuditTest() {}
}
