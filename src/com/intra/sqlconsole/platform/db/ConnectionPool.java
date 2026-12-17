package com.intra.sqlconsole.platform.db;

import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** 固定大小的 Oracle 连接池，零第三方依赖；连接按需创建，避免启动时因网络不可达长时间阻塞。 */
public final class ConnectionPool implements AutoCloseable {

    private final String name;
    private final String url;
    private final String user;
    private final String password;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final BlockingQueue<Connection> idle;
    private final Semaphore permits;
    private volatile boolean closed;

    public ConnectionPool(String name, String url, String user, String password, int size,
                          int connectTimeoutMs, int readTimeoutMs) {
        this.name = name;
        this.url = url;
        this.user = user;
        this.password = password;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        this.idle = new ArrayBlockingQueue<>(size);
        this.permits = new Semaphore(size);
        // 不在启动时预建连接：网络不通时 DriverManager 可能长时间阻塞，改由 /ready 与应用请求按需探测。
        // 也不强制加载 Oracle 驱动：jar 缺失时由 newConnection 给出明确错误，便于离线测试使用伪驱动。
    }

    private Connection newConnection() {
        try {
            Class.forName("oracle.jdbc.OracleDriver");
        } catch (ClassNotFoundException ignored) {
            // 允许离线测试注册伪驱动；真实部署时 jar 缺失会在下面的 getConnection 报错。
        }
        Properties props = new Properties();
        props.setProperty("user", user);
        props.setProperty("password", password);
        // Oracle thin 驱动的网络超时参数，单位毫秒；防止不可达主机导致无限等待。
        props.setProperty("oracle.net.CONNECT_TIMEOUT", String.valueOf(connectTimeoutMs));
        props.setProperty("oracle.jdbc.ReadTimeout", String.valueOf(readTimeoutMs));
        try {
            Connection c = DriverManager.getConnection(url, props);
            c.setAutoCommit(true);
            return c;
        } catch (SQLException e) {
            String detail = e.getMessage() == null ? "未知错误" : e.getMessage();
            if (detail.contains("No suitable driver")) {
                detail += "；请确认 lib/ojdbc8.jar 已放入且 db.driver.jar 配置正确";
            }
            throw new AppException(ErrorCode.DB_ERROR,
                    "无法连接 Oracle 数据库（" + name + " -> " + url + "）：" + detail, e);
        }
    }

    public Connection borrow() {
        if (closed) {
            throw new AppException(ErrorCode.DB_ERROR, "连接池已关闭");
        }
        try {
            if (!permits.tryAcquire(5, TimeUnit.SECONDS)) {
                throw new AppException(ErrorCode.DB_ERROR, "数据库连接池繁忙（" + name + "），请稍后重试");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AppException(ErrorCode.DB_ERROR, "等待数据库连接被中断");
        }
        Connection c = idle.poll();
        try {
            if (c == null || c.isClosed() || !c.isValid(3)) {
                if (c != null) {
                    try { c.close(); } catch (SQLException ignored) { }
                }
                c = newConnection();
            }
            return c;
        } catch (SQLException e) {
            permits.release();
            throw new AppException(ErrorCode.DB_ERROR, "数据库连接校验失败（" + name + "）", e);
        } catch (RuntimeException e) {
            permits.release();
            throw e;
        }
    }

    public void release(Connection c) {
        // 每一次成功 borrow 都必须且只能释放一次 permit，否则连接池会永久耗尽。
        try {
            if (c == null) {
                return;
            }
            try {
                if (!c.isClosed()) {
                    c.setAutoCommit(true);
                    c.clearWarnings();
                    idle.offer(c);
                    return;
                }
            } catch (SQLException ignored) {
                // 连接损坏，关闭后丢弃
            }
            try { c.close(); } catch (SQLException ignored) { }
        } finally {
            permits.release();
        }
    }

    /**
     * 丢弃连接：直接关闭，不放回空闲队列，但同样归还 permit。
     *
     * <p>用于 socket 读超时、连接被对端关闭等「连接已不可信」的场景——
     * 这类连接上可能还有没读完的协议数据，放回池里会让下一个请求读到串味的数据或继续报错。
     */
    public void discard(Connection c) {
        try {
            if (c == null) {
                return;
            }
            try {
                c.close();
            } catch (SQLException ignored) {
                // 连接已坏，关闭失败无需处理
            }
        } finally {
            permits.release();
        }
    }

    @Override
    public void close() {
        closed = true;
        Connection c;
        while ((c = idle.poll()) != null) {
            try { c.close(); } catch (SQLException ignored) { }
        }
    }
}
