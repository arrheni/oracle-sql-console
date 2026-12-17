package com.intra.sqlconsole.platform.http;

import com.intra.sqlconsole.platform.security.SessionStore;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** 已解析的 HTTP 请求上下文。 */
public final class Request {

    public final String method;
    public final String path;
    public final Map<String, String> query = new LinkedHashMap<>();
    public final Map<String, String> headers;
    public final Map<String, String> cookies = new LinkedHashMap<>();
    public final String body;
    public final String clientIp;

    public String requestId;
    public SessionStore.Session session;

    public Request(String method, String path, String rawQuery, String body,
                   Map<String, String> headers, String clientIp) {
        this.method = method;
        this.path = path;
        this.body = body;
        this.headers = headers;
        this.clientIp = clientIp;
        parseQuery(rawQuery);
        parseCookies(headers.get("cookie"));
    }

    public String cookie(String name) {
        return cookies.get(name);
    }

    public String header(String name) {
        return headers.get(name.toLowerCase(java.util.Locale.ROOT));
    }

    public String query(String key, String def) {
        String v = query.get(key);
        return v == null || v.isEmpty() ? def : v;
    }

    public boolean isAdmin() {
        return session != null && "ADMIN".equals(session.role);
    }

    public String username() {
        return session == null ? null : session.username;
    }

    private void parseQuery(String raw) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        for (String pair : raw.split("&")) {
            int i = pair.indexOf('=');
            String k = i < 0 ? pair : pair.substring(0, i);
            String v = i < 0 ? "" : pair.substring(i + 1);
            try {
                query.put(URLDecoder.decode(k, StandardCharsets.UTF_8.name()),
                        URLDecoder.decode(v, StandardCharsets.UTF_8.name()));
            } catch (Exception ignored) {
                // 非法编码直接忽略该参数
            }
        }
    }

    private void parseCookies(String raw) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        for (String part : raw.split(";")) {
            int i = part.indexOf('=');
            if (i > 0) {
                cookies.put(part.substring(0, i).trim(), part.substring(i + 1).trim());
            }
        }
    }
}
