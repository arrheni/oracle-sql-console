package com.intra.sqlconsole.platform.db;

import com.intra.sqlconsole.platform.config.AppConfig;
import com.intra.sqlconsole.platform.config.AppConfig.DbSpec;
import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import java.sql.Connection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 连接池注册表：一个元数据库池 + 多个用户可选的执行目标库池。 */
public final class DbManager implements AutoCloseable {

    public static final String META = "__meta__";

    private final LinkedHashMap<String, ConnectionPool> pools = new LinkedHashMap<>();
    private final int readTimeoutMs;

    public DbManager(AppConfig config) {
        int connectTimeout = config.getInt("db.connect.timeout.ms", 5000);
        int configuredRead = config.getInt("db.read.timeout.ms", 10000);
        int queryTimeoutMs = config.getInt("db.query.timeout.seconds", 30) * 1000;
        // socket 读超时必须大于语句级超时：两者同时生效时，先到期的那个决定结果。
        // 旧默认值 10s < 语句超时 30s，大表 DML 会在数据库还没返回时被 socket 层掐断，
        // 表现为「IO 错误: Socket read timed out」而不是可控的语句超时。
        int readTimeout = Math.max(configuredRead, queryTimeoutMs + READ_TIMEOUT_SLACK_MS);
        if (readTimeout != configuredRead) {
            System.out.println("[WARN] db.read.timeout.ms=" + configuredRead
                    + " 小于语句超时 " + queryTimeoutMs + "ms（db.query.timeout.seconds），"
                    + "socket 会先于语句超时断开并报 Socket read timed out；已自动提升为 " + readTimeout + "ms");
        }
        this.readTimeoutMs = readTimeout;
        DbSpec meta = config.metaSpec();
        pools.put(META, new ConnectionPool(META, meta.url, meta.user, meta.password,
                config.getInt("db.pool.size", 8), connectTimeout, readTimeout));
        for (Map.Entry<String, DbSpec> e : config.targets().entrySet()) {
            DbSpec spec = e.getValue();
            pools.put(spec.name, new ConnectionPool(spec.name, spec.url, spec.user, spec.password,
                    config.targetPoolSize(), connectTimeout, readTimeout));
        }
    }

    /** 语句超时之外的余量：提交/回滚/取数还要各自占用一次往返。 */
    private static final int READ_TIMEOUT_SLACK_MS = 5000;

    /** 实际生效的 socket 读超时（毫秒），供错误提示使用。 */
    public int readTimeoutMs() {
        return readTimeoutMs;
    }

    public Connection borrow(String name) {
        ConnectionPool pool = pools.get(name == null ? META : name);
        if (pool == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "未知的数据库标识：" + name);
        }
        return pool.borrow();
    }

    public void release(String name, Connection c) {
        ConnectionPool pool = pools.get(name == null ? META : name);
        if (pool != null) {
            pool.release(c);
        }
    }

    /** 连接已不可信（socket 超时/断连）时直接关闭，不再放回池中。 */
    public void discard(String name, Connection c) {
        ConnectionPool pool = pools.get(name == null ? META : name);
        if (pool != null) {
            pool.discard(c);
        } else if (c != null) {
            try { c.close(); } catch (java.sql.SQLException ignored) { }
        }
    }

    public Map<String, ConnectionPool> pools() {
        return Collections.unmodifiableMap(pools);
    }

    @Override
    public void close() {
        for (ConnectionPool pool : pools.values()) {
            pool.close();
        }
    }
}
