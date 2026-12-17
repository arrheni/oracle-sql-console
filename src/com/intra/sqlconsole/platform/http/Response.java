package com.intra.sqlconsole.platform.http;

import java.util.LinkedHashMap;
import java.util.Map;

/** 控制器返回值：不含任何 com.sun.net.httpserver 类型。 */
public final class Response {

    public final int status;
    public final Object body;
    /**
     * 非 null 时按原样输出（CSV 导出等文本下载），不再走 JSON 序列化。
     * 此时 {@link #body} 恒为 null，Content-Type 由 {@link #headers} 覆盖。
     */
    public final String rawText;
    public final Map<String, String> headers = new LinkedHashMap<>();

    private Response(int status, Object body, String rawText) {
        this.status = status;
        this.body = body;
        this.rawText = rawText;
    }

    public static Response of(int status, Object body) {
        return new Response(status, body, null);
    }

    public static Response ok(Object body) {
        return new Response(200, body, null);
    }

    public static Response created(Object body) {
        return new Response(201, body, null);
    }

    public static Response noContent() {
        return new Response(204, null, null);
    }

    /**
     * 原始文本响应（CSV / 纯文本下载）。
     * 文本按 UTF-8 输出；需要 Excel 识别中文时请在内容开头自带 BOM。
     */
    public static Response text(int status, String text) {
        return new Response(status, null, text == null ? "" : text);
    }

    public Response header(String name, String value) {
        headers.put(name, value);
        return this;
    }

    public Response cookie(String cookie) {
        headers.put("Set-Cookie", cookie);
        return this;
    }
}
