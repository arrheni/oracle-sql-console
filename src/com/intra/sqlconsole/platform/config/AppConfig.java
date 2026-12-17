package com.intra.sqlconsole.platform.config;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * 集中配置。启动时一次性加载并校验，缺失或非法配置直接 fail fast。
 * db.* 为元数据/审计库；databases + target.&lt;name&gt;.* 为用户可执行的目标库列表。
 * 环境变量覆盖规则：db.password -> APP_DB_PASSWORD、target.ORCL.password -> APP_TARGET_ORCL_PASSWORD。
 * 环境变量即使配置文件中没有对应键也可生效（便于不把口令写入文件）。
 */
public final class AppConfig {

    /** 单个 Oracle 连接定义。 */
    public static final class DbSpec {
        public final String name;
        public final String url;
        public final String user;
        public final String password;
        public final String label;

        public DbSpec(String name, String url, String user, String password, String label) {
            this.name = name;
            this.url = url;
            this.user = user;
            this.password = password;
            this.label = label;
        }
    }

    private static final Set<String> KNOWN_KEYS = new HashSet<>(Arrays.asList(
            "server.host", "server.port",
            "db.url", "db.user", "db.password", "db.pool.size", "db.driver.jar",
            "db.query.timeout.seconds", "db.connect.timeout.ms", "db.read.timeout.ms",
            "databases", "target.pool.size",
            "security.session.ttl.minutes", "security.cookie.name", "security.cookie.secure",
            "security.csrf.header", "security.csrf.value",
            "security.login.max.failures", "security.login.lock.minutes",
            "security.session.recheck.seconds", "security.trusted.proxies",
            "audit.retention.enabled", "audit.retention.days", "audit.retention.interval.hours",
            "audit.retention.batch.size", "audit.retention.max.batches",
            "audit.export.max.rows",
            "limits.body.max.bytes", "limits.sql.max.chars", "limits.sql.max.statements",
            "exec.block.tautology.where", "exec.max.affected.rows", "log.level"));

    private static AppConfig instance;

    private final Path home;
    private final Path configFile;
    private final Map<String, String> values;
    private final LinkedHashMap<String, DbSpec> targets;

    private AppConfig(Path home, Path configFile, Map<String, String> values,
                      LinkedHashMap<String, DbSpec> targets) {
        this.home = home;
        this.configFile = configFile;
        this.values = Collections.unmodifiableMap(values);
        this.targets = targets;
    }

    public static synchronized AppConfig load() {
        if (instance != null) {
            return instance;
        }
        Path home = Paths.get(System.getProperty("app.home", ".")).toAbsolutePath().normalize();
        Path file = home.resolve("config").resolve("app.properties");
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException("配置文件不存在: " + file
                    + "（请复制 config/app.properties.example 为 config/app.properties）");
        }

        Properties props = new Properties();
        String text;
        try {
            text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取配置失败: " + file, e);
        }
        // 兼容 Windows 记事本 / PowerShell 生成的 UTF-8 BOM，否则第一个键会变成 "\uFEFFdb.url"
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        try (StringReader reader = new StringReader(text)) {
            props.load(reader);
        } catch (IOException e) {
            throw new IllegalStateException("解析配置失败: " + file, e);
        }

        Map<String, String> map = new HashMap<>();
        Set<String> keys = new HashSet<>(props.stringPropertyNames());
        keys.addAll(KNOWN_KEYS);
        addTargetKeysFromEnv(keys);
        for (String name : keys) {
            String envName = "APP_" + name.replace('.', '_').replace('-', '_').toUpperCase();
            String env = System.getenv(envName);
            String raw = props.getProperty(name);
            boolean hasValue = raw != null && !raw.trim().isEmpty();
            boolean hasEnv = env != null && !env.isEmpty();
            if (hasValue || hasEnv) {
                map.put(name, hasEnv ? env.trim() : raw.trim());
            }
        }

        LinkedHashMap<String, DbSpec> targets = parseTargets(map);
        AppConfig cfg = new AppConfig(home, file, map, targets);
        cfg.validate();
        instance = cfg;
        return instance;
    }

    /** 当 databases 只通过环境变量 APP_DATABASES 提供时，补齐对应的 target.* 键。 */
    private static void addTargetKeysFromEnv(Set<String> keys) {
        String databases = System.getenv("APP_DATABASES");
        if (databases == null || databases.trim().isEmpty()) {
            return;
        }
        for (String raw : databases.split(",")) {
            String name = raw.trim();
            if (!name.matches("[A-Za-z0-9_\\-]{1,64}")) {
                continue;
            }
            String prefix = "target." + name + ".";
            keys.add(prefix + "url");
            keys.add(prefix + "user");
            keys.add(prefix + "password");
            keys.add(prefix + "label");
        }
    }

    public static AppConfig get() {
        if (instance == null) {
            throw new IllegalStateException("AppConfig 尚未加载");
        }
        return instance;
    }

    private static LinkedHashMap<String, DbSpec> parseTargets(Map<String, String> values) {
        LinkedHashMap<String, DbSpec> result = new LinkedHashMap<>();
        String configured = values.get("databases");
        if (configured == null || configured.trim().isEmpty()) {
            // 向后兼容：未配置 databases 时，沿用原来的 db.* 作为唯一执行目标
            result.put("default", new DbSpec("default",
                    value(values, "db.url"), value(values, "db.user"),
                    value(values, "db.password"), "默认数据库"));
            return result;
        }
        for (String raw : configured.split(",")) {
            String name = raw.trim();
            if (name.isEmpty()) {
                continue;
            }
            if (!name.matches("[A-Za-z0-9_\\-]{1,64}")) {
                throw new IllegalStateException("数据库名称非法（只允许字母数字下划线横线）: " + name);
            }
            if (result.containsKey(name)) {
                throw new IllegalStateException("数据库名称重复: " + name);
            }
            String prefix = "target." + name + ".";
            String url = required(values, prefix + "url");
            String user = required(values, prefix + "user");
            String password = required(values, prefix + "password");
            String label = values.get(prefix + "label");
            result.put(name, new DbSpec(name, url, user, password,
                    label == null || label.trim().isEmpty() ? name : label.trim()));
        }
        if (result.isEmpty()) {
            throw new IllegalStateException("databases 配置为空，请至少配置一个目标数据库");
        }
        return result;
    }

    private static String value(Map<String, String> values, String key) {
        String v = values.get(key);
        return v == null ? "" : v.trim();
    }

    private static String required(Map<String, String> values, String key) {
        String v = value(values, key);
        if (v.isEmpty()) {
            throw new IllegalStateException("配置项缺失: " + key);
        }
        return v;
    }

    private void validate() {
        String dbUrl = value(values, "db.url");
        String dbUser = value(values, "db.user");
        String dbPassword = value(values, "db.password");
        if (dbUrl.isEmpty() || dbUser.isEmpty() || dbPassword.isEmpty()) {
            String missing = (dbUrl.isEmpty() ? "db.url " : "")
                    + (dbUser.isEmpty() ? "db.user " : "")
                    + (dbPassword.isEmpty() ? "db.password" : "");
            String hint = values.containsKey("databases")
                    ? "即使配置了 databases 多目标库，也必须配置 db.* 元数据库（可指向其中一个库），用于存放用户表与审计表。"
                    : "请检查配置文件中的 db.* 三段连接参数，或用 APP_DB_URL / APP_DB_USER / APP_DB_PASSWORD 环境变量提供。";
            throw new IllegalStateException("元数据库配置缺失或为空: " + missing.trim()
                    + "。配置文件: " + configFile + "。" + hint);
        }
        Path jar = home.resolve(get("db.driver.jar", "lib/ojdbc8.jar"));
        if (!Files.isRegularFile(jar)) {
            throw new IllegalStateException("Oracle JDBC 驱动不存在: " + jar);
        }
        int port = getInt("server.port", 8080);
        if (port < 1 || port > 65535) {
            throw new IllegalStateException("server.port 非法: " + port);
        }
        int pool = getInt("db.pool.size", 8);
        if (pool < 1 || pool > 64) {
            throw new IllegalStateException("db.pool.size 应在 1-64: " + pool);
        }
        int targetPool = getInt("target.pool.size", pool);
        if (targetPool < 1 || targetPool > 64) {
            throw new IllegalStateException("target.pool.size 应在 1-64: " + targetPool);
        }
        int timeout = getInt("db.query.timeout.seconds", 30);
        if (timeout < 1 || timeout > 300) {
            throw new IllegalStateException("db.query.timeout.seconds 应在 1-300: " + timeout);
        }
        int connectTimeout = getInt("db.connect.timeout.ms", 5000);
        if (connectTimeout < 100 || connectTimeout > 120000) {
            throw new IllegalStateException("db.connect.timeout.ms 应在 100-120000: " + connectTimeout);
        }
        int readTimeout = getInt("db.read.timeout.ms", 10000);
        if (readTimeout < 100 || readTimeout > 600000) {
            throw new IllegalStateException("db.read.timeout.ms 应在 100-600000: " + readTimeout);
        }
        getInt("limits.body.max.bytes", 65536);
        getInt("limits.sql.max.chars", 8000);
        getInt("limits.sql.max.statements", 20);
        int maxAffected = getInt("exec.max.affected.rows", 50);
        if (maxAffected < 0 || maxAffected > 1000000) {
            throw new IllegalStateException("exec.max.affected.rows 应在 0-1000000（0 表示不限制）: " + maxAffected);
        }
        getInt("security.session.ttl.minutes", 480);
        int maxFailures = getInt("security.login.max.failures", 5);
        if (maxFailures < 0 || maxFailures > 100) {
            throw new IllegalStateException("security.login.max.failures 应在 0-100（0 表示关闭防爆破）: " + maxFailures);
        }
        int lockMinutes = getInt("security.login.lock.minutes", 10);
        if (lockMinutes < 1 || lockMinutes > 1440) {
            throw new IllegalStateException("security.login.lock.minutes 应在 1-1440: " + lockMinutes);
        }
        int recheck = getInt("security.session.recheck.seconds", 30);
        if (recheck < 0 || recheck > 3600) {
            throw new IllegalStateException("security.session.recheck.seconds 应在 0-3600（0 表示每个请求都回查）: " + recheck);
        }
        int keepDays = getInt("audit.retention.days", 180);
        if (keepDays < 0 || keepDays > 3650) {
            throw new IllegalStateException("audit.retention.days 应在 0-3650: " + keepDays);
        }
        int intervalHours = getInt("audit.retention.interval.hours", 24);
        if (intervalHours < 0 || intervalHours > 720) {
            throw new IllegalStateException("audit.retention.interval.hours 应在 0-720（0 表示不定时）: " + intervalHours);
        }
        int batchSize = getInt("audit.retention.batch.size", 500);
        if (batchSize < 1 || batchSize > 500) {
            throw new IllegalStateException("audit.retention.batch.size 应在 1-500: " + batchSize);
        }
        int maxBatches = getInt("audit.retention.max.batches", 200);
        if (maxBatches < 1 || maxBatches > 10000) {
            throw new IllegalStateException("audit.retention.max.batches 应在 1-10000: " + maxBatches);
        }
        int exportRows = getInt("audit.export.max.rows", 5000);
        if (exportRows < 1 || exportRows > 100000) {
            throw new IllegalStateException("audit.export.max.rows 应在 1-100000: " + exportRows);
        }
        if (getBool("security.cookie.secure", false) && port == 8080) {
            System.err.println("[WARN] security.cookie.secure=true 时必须通过 HTTPS 访问");
        }
    }

    public Path home() {
        return home;
    }

    /** 实际加载的配置文件路径，便于启动日志与故障排查。 */
    public Path configFile() {
        return configFile;
    }

    public String get(String key, String def) {
        String v = values.get(key);
        return v == null || v.isEmpty() ? def : v;
    }

    public int getInt(String key, int def) {
        try {
            return Integer.parseInt(get(key, String.valueOf(def)));
        } catch (NumberFormatException e) {
            throw new IllegalStateException("配置项不是合法整数: " + key, e);
        }
    }

    public boolean getBool(String key, boolean def) {
        return Boolean.parseBoolean(get(key, String.valueOf(def)));
    }

    /**
     * 可信反向代理地址列表（逗号分隔，支持精确 IPv4 与 CIDR，如 127.0.0.1,10.0.0.0/8）。
     * 只有直连来源在名单内时才采信 X-Forwarded-For；为空表示不信任任何代理。
     */
    public java.util.List<String> trustedProxies() {
        String raw = get("security.trusted.proxies", "");
        java.util.List<String> out = new java.util.ArrayList<>();
        if (raw.trim().isEmpty()) {
            return out;
        }
        for (String item : raw.split(",")) {
            String v = item.trim();
            if (!v.isEmpty()) {
                out.add(v);
            }
        }
        return out;
    }

    /** 元数据/审计库连接参数（app.properties 中的 db.*）。 */
    public DbSpec metaSpec() {
        return new DbSpec("__meta__", get("db.url", ""), get("db.user", ""),
                get("db.password", ""), "元数据库");
    }

    /** 用户可选择执行的目标库，保持配置文件中的顺序。 */
    public Map<String, DbSpec> targets() {
        return Collections.unmodifiableMap(targets);
    }

    public DbSpec target(String name) {
        return targets.get(name);
    }

    public DbSpec defaultTarget() {
        return targets.values().iterator().next();
    }

    public int targetPoolSize() {
        return getInt("target.pool.size", getInt("db.pool.size", 8));
    }
}
