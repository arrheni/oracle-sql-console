package com.intra.sqlconsole.platform;

import java.io.InputStream;
import java.util.Properties;

/**
 * 构建标识：升级后用来自证"线上跑的到底是哪个包"。
 * 版本与构建时间由 bin/build.sh 在编译完成后写入 classes/build-info.properties，
 * 缺失时退化为 unknown，不影响启动。
 */
public final class Build {

    private static final String VERSION;
    private static final String BUILT_AT;

    static {
        String version = "unknown";
        String builtAt = "unknown";
        try (InputStream in = Build.class.getResourceAsStream("/build-info.properties")) {
            if (in != null) {
                Properties p = new Properties();
                p.load(in);
                version = p.getProperty("version", "unknown");
                builtAt = p.getProperty("builtAt", "unknown");
            }
        } catch (Exception ignored) {
            // 构建信息缺失不应影响服务启动
        }
        VERSION = version;
        BUILT_AT = builtAt;
    }

    public static String version() {
        return VERSION;
    }

    public static String builtAt() {
        return BUILT_AT;
    }

    private Build() {}
}
