package com.intra.sqlconsole.platform.http;

import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import com.intra.sqlconsole.platform.json.Json;
import com.intra.sqlconsole.platform.log.StructuredLogger;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** HTTP 边界工具：读取、响应、安全头、静态资源。 */
public final class HttpSupport {

    private HttpSupport() {}

    public static Request read(HttpExchange ex, int maxBytes, String csrfHeader,
                               java.util.List<String> trustedProxies) throws IOException {
        Map<String, String> headers = new HashMap<>();
        for (Map.Entry<String, java.util.List<String>> e : ex.getRequestHeaders().entrySet()) {
            if (!e.getValue().isEmpty()) {
                headers.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue().get(0));
            }
        }
        String rawQuery = ex.getRequestURI().getRawQuery();
        String body = new String(readBytes(ex.getRequestBody(), maxBytes), StandardCharsets.UTF_8);

        String peer = ex.getRemoteAddress().getAddress().getHostAddress();
        String ip = clientIp(peer, headers.get("x-forwarded-for"), trustedProxies);

        Request req = new Request(ex.getRequestMethod(), normalizePath(ex.getRequestURI().getPath()),
                rawQuery, body, headers, ip);
        req.requestId = headerValue(headers, "x-request-id");
        if (req.requestId == null || req.requestId.length() > 64) {
            req.requestId = java.util.UUID.randomUUID().toString();
        }
        String suppliedCsrf = headers.get(csrfHeader.toLowerCase(Locale.ROOT));
        if (!"GET".equals(req.method) && !"HEAD".equals(req.method) && !"OPTIONS".equals(req.method)) {
            if (suppliedCsrf == null || suppliedCsrf.isEmpty()) {
                throw new AppException(ErrorCode.FORBIDDEN, "缺少 CSRF 请求头，请刷新页面重试");
            }
        }
        return req;
    }

    private static String headerValue(Map<String, String> headers, String key) {
        String v = headers.get(key);
        return v == null || v.trim().isEmpty() ? null : v.trim();
    }

    /**
     * 解析来源 IP：只有直连地址是配置的可信代理时才采信 X-Forwarded-For，
     * 且从右往左取第一个不在代理名单内的地址（防止客户端伪造链首 IP）。
     * 直连地址不可信时忽略 XFF，避免攻击者任意伪造 IP 绕过登录锁定、污染审计。
     */
    public static String clientIp(String remoteAddr, String forwarded,
                                  java.util.List<String> trustedProxies) {
        if (trustedProxies == null || trustedProxies.isEmpty() || forwarded == null
                || forwarded.trim().isEmpty()) {
            return remoteAddr;
        }
        // 直连来源本身必须是可信代理，否则整条 XFF 链都不可采信。
        // 少了这一步，任意客户端都能直连并伪造 XFF 绕过锁定。
        if (!isTrusted(remoteAddr, trustedProxies)) {
            return remoteAddr;
        }
        String[] chain = forwarded.split(",");
        for (int i = chain.length - 1; i >= 0; i--) {
            String candidate = chain[i].trim();
            if (candidate.isEmpty() || ipv4(candidate) < 0 || isTrusted(candidate, trustedProxies)) {
                continue;
            }
            return candidate;
        }
        // 整条链都是代理（或空）：退回直连地址，绝不采用链首不可信值
        return remoteAddr;
    }

    /** 判断 IP 是否落在可信代理列表（精确 IPv4 或 a.b.c.d/前缀 的 CIDR）。 */
    private static boolean isTrusted(String ip, java.util.List<String> trusted) {
        long addr = ipv4(ip);
        if (addr < 0) {
            return false;
        }
        for (String rule : trusted) {
            if (rule.indexOf('/') < 0) {
                if (ipv4(rule) == addr) {
                    return true;
                }
            } else {
                String[] parts = rule.split("/", 2);
                long base = ipv4(parts[0]);
                int bits;
                try {
                    bits = Integer.parseInt(parts[1].trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                if (base < 0 || bits < 0 || bits > 32) {
                    continue;
                }
                long mask = bits == 0 ? 0 : (0xFFFFFFFFL << (32 - bits)) & 0xFFFFFFFFL;
                if ((addr & mask) == (base & mask)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** IPv4 点分十进制转 32 位无符号长整型；非法返回 -1。 */
    private static long ipv4(String ip) {
        if (ip == null) {
            return -1;
        }
        String[] p = ip.trim().split("\\.", -1);
        if (p.length != 4) {
            return -1;
        }
        long v = 0;
        for (String seg : p) {
            int n;
            try {
                n = Integer.parseInt(seg);
            } catch (NumberFormatException e) {
                return -1;
            }
            if (n < 0 || n > 255) {
                return -1;
            }
            v = (v << 8) | n;
        }
        return v;
    }

    /**
     * 规范化请求路径。少数客户端会把空格带进 URL（例如手输 "http://host:8080/ console.html"），
     * 解码后路径是 " /console.html"：不处理会 404，而日志里看着只是一个普通请求，很难排查。
     */
    private static String normalizePath(String raw) {
        if (raw == null) {
            return "/";
        }
        String p = raw.trim();
        if (p.isEmpty()) {
            return "/";
        }
        return p.charAt(0) == '/' ? p : "/" + p;
    }

    private static byte[] readBytes(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new AppException(ErrorCode.PAYLOAD_TOO_LARGE, "请求体超过 " + maxBytes + " 字节限制");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    public static void write(HttpExchange ex, Response response) throws IOException {
        Headers h = ex.getResponseHeaders();
        securityHeaders(h);
        h.set("Cache-Control", "no-store");
        buildHeaders(h);
        boolean raw = response.rawText != null;
        h.set("Content-Type", raw ? "text/plain; charset=utf-8" : "application/json; charset=utf-8");
        // set 而非 add：Content-Type 等单值头必须覆盖默认值，否则会出现两个同名头
        for (Map.Entry<String, String> e : response.headers.entrySet()) {
            h.set(e.getKey(), e.getValue());
        }
        byte[] bytes;
        if (raw) {
            bytes = response.rawText.getBytes(StandardCharsets.UTF_8);
        } else {
            bytes = response.body == null
                    ? new byte[0]
                    : Json.stringify(response.body).getBytes(StandardCharsets.UTF_8);
        }
        ex.sendResponseHeaders(response.status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            if (bytes.length > 0 && !"HEAD".equals(ex.getRequestMethod())) {
                os.write(bytes);
            }
        }
    }

    public static void securityHeaders(Headers h) {
        h.set("X-Content-Type-Options", "nosniff");
        h.set("X-Frame-Options", "DENY");
        h.set("Referrer-Policy", "no-referrer");
        h.set("Content-Security-Policy",
                "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; " +
                "connect-src 'self'; font-src 'self'; frame-ancestors 'none'; " +
                "base-uri 'none'; form-action 'self'");
    }

    /** 版本头：升级后 curl -I 一眼确认线上运行的是哪个包。 */
    private static void buildHeaders(Headers h) {
        h.set("X-App-Version", com.intra.sqlconsole.platform.Build.version());
        h.set("X-App-Built-At", com.intra.sqlconsole.platform.Build.builtAt());
    }

    /** 返回真实 HTTP 状态码，调用方据此写请求日志（此前 404 被记成 200）。 */
    public static int staticFile(HttpExchange ex, Path webroot, String path) throws IOException {
        String decoded;
        try {
            decoded = URLDecoder.decode(path, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            decoded = path;
        }
        String rel = decoded.startsWith("/") ? decoded.substring(1) : decoded;
        // 客户端手输 "http://host:8080/ console.html" 时，URL 里的空格会编码成 %20，
        // 解码后文件名带前导空格，trim 掉才能命中真实文件（否则静默 404）。
        rel = rel.trim();
        if (rel.isEmpty() || rel.endsWith("/")) {
            rel += "index.html";
        }
        Path root = webroot.toAbsolutePath().normalize();
        Path file = root.resolve(rel).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            securityHeaders(ex.getResponseHeaders());
            buildHeaders(ex.getResponseHeaders());
            byte[] msg = "404 Not Found".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(404, msg.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(msg);
            }
            return 404;
        }
        String type = contentType(file.getFileName().toString());
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().set("X-Frame-Options", "DENY");
        ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        ex.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; " +
                "connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
        buildHeaders(ex.getResponseHeaders());
        byte[] bytes = Files.readAllBytes(file);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            if (!"HEAD".equals(ex.getRequestMethod())) {
                os.write(bytes);
            }
        }
        return 200;
    }

    private static String contentType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html")) return "text/html; charset=utf-8";
        if (lower.endsWith(".css")) return "text/css; charset=utf-8";
        if (lower.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".ico")) return "image/x-icon";
        return "application/octet-stream";
    }

    /** 全局错误处理：业务异常返回稳定错误码，未知异常不泄露堆栈。 */
    public static Response errorResponse(Throwable t, String requestId,
                                         com.intra.sqlconsole.platform.log.StructuredLogger logger,
                                         String event) {
        ErrorCode code;
        String message;
        if (t instanceof AppException) {
            AppException ae = (AppException) t;
            code = ae.code();
            message = ae.getMessage();
            logger.error(event, StructuredLogger.fields("requestId", requestId, "code", code.code()), t);
        } else {
            code = ErrorCode.INTERNAL;
            message = "服务内部错误，请联系管理员（requestId: " + requestId + "）";
            logger.error(event, StructuredLogger.fields("requestId", requestId, "code", code.code()), t);
        }
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code.code());
        err.put("message", message);
        err.put("requestId", requestId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", err);
        return Response.of(code.status(), body);
    }

    public static Map<String, Object> body(Request req) {
        if (req.body == null || req.body.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            return Json.parseObject(req.body);
        } catch (IllegalArgumentException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "请求体不是合法的 JSON 对象");
        }
    }
}
