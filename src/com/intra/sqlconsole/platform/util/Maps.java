package com.intra.sqlconsole.platform.util;

import java.util.LinkedHashMap;
import java.util.Map;

/** JDK 8 兼容的不可变风格映射工厂，用于替代 Java 9 的 Map.of。 */
public final class Maps {

    private Maps() {}

    /**
     * 以 key/value 交替的参数构造有序映射。
     * 参数个数必须为偶数，否则视为程序错误。
     */
    public static Map<String, Object> of(Object... kv) {
        if (kv.length % 2 != 0) {
            throw new IllegalArgumentException("Maps.of 需要成对的 key/value");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }
}
