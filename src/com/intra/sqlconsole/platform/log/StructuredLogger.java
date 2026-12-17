package com.intra.sqlconsole.platform.log;

import com.intra.sqlconsole.platform.json.Json;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** 结构化 JSON 行日志，便于直接被filebeat/日志平台采集。 */
public final class StructuredLogger {

    private final String levelThreshold;

    public StructuredLogger(String level) {
        this.levelThreshold = level == null ? "INFO" : level.toUpperCase();
    }

    public void info(String event, Map<String, Object> fields) {
        log("INFO", event, fields, null);
    }

    public void warn(String event, Map<String, Object> fields) {
        log("WARN", event, fields, null);
    }

    public void error(String event, Map<String, Object> fields, Throwable t) {
        log("ERROR", event, fields, t);
    }

    private void log(String level, String event, Map<String, Object> fields, Throwable t) {
        if (rank(level) < rank(levelThreshold)) {
            return;
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", Instant.now().toString());
        line.put("level", level);
        line.put("event", event);
        if (fields != null) {
            line.putAll(fields);
        }
        if (t != null) {
            line.put("errorType", t.getClass().getName());
            line.put("errorMessage", String.valueOf(t.getMessage()));
        }
        System.out.println(Json.stringify(line));
    }

    private static int rank(String level) {
        switch (level) {
            case "DEBUG": return 10;
            case "INFO": return 20;
            case "WARN": return 30;
            case "ERROR": return 40;
            default: return 20;
        }
    }

    public static Map<String, Object> fields(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }
}
