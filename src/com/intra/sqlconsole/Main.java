package com.intra.sqlconsole;

import com.intra.sqlconsole.platform.config.AppConfig;
import com.intra.sqlconsole.platform.db.DbManager;
import com.intra.sqlconsole.platform.db.Db;
import com.intra.sqlconsole.platform.http.ApiRouter;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.LocalTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class Main {

    public static void main(String[] args) throws Exception {
        stage("开始加载配置");
        AppConfig config = AppConfig.load();
        stage("配置已加载: " + config.configFile() + "，目标库=" + config.targets().keySet());

        stage("初始化连接池（连接按需创建，不在启动时连接数据库）");
        DbManager databases = new DbManager(config);
        Db.init(databases);
        stage("连接池已初始化: " + databases.pools().keySet());

        AppServices app = new AppServices();
        stage("创建 HTTP 服务");
        String host = config.get("server.host", "0.0.0.0");
        int port = config.getInt("server.port", 8080);
        HttpServer server = HttpServer.create(new InetSocketAddress(host, port), 128);
        server.createContext("/", new ApiRouter(app));

        AtomicInteger seq = new AtomicInteger();
        ExecutorService executor = Executors.newFixedThreadPool(32, r -> {
            Thread t = new Thread(r, "dml-http-" + seq.incrementAndGet());
            t.setDaemon(false);
            return t;
        });
        server.setExecutor(executor);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            app.logger.info("shutdown", com.intra.sqlconsole.platform.log.StructuredLogger.fields("stage", "stop_server"));
            server.stop(0);
            executor.shutdownNow();
            app.retention.close();
            databases.close();
        }, "dml-shutdown"));

        server.start();
        stage("HTTP 服务已监听 " + host + ":" + port);
        app.logger.info("started", com.intra.sqlconsole.platform.log.StructuredLogger.fields(
                "port", port,
                "version", com.intra.sqlconsole.platform.Build.version(),
                "builtAt", com.intra.sqlconsole.platform.Build.builtAt(),
                "targets", config.targets().keySet().toString(),
                "configFile", config.configFile().toString(),
                "home", config.home().toString()));
        System.out.println("Oracle DML Console 已启动: http://" + host + ":" + port
                + " （版本 " + com.intra.sqlconsole.platform.Build.version()
                + " / 构建于 " + com.intra.sqlconsole.platform.Build.builtAt() + "）");
    }

    private static void stage(String text) {
        System.out.println("[启动 " + LocalTime.now().withNano(0) + "] " + text);
    }
}
