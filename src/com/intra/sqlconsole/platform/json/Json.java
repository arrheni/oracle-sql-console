package com.intra.sqlconsole.platform.json;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 零依赖 JSON 编解码器，只覆盖 API 所需类型。 */
public final class Json {

    private Json() {}

    public static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("JSON 内容为空");
        }
        Parser p = new Parser(text);
        Object value = p.value(0);
        p.skipWhitespace();
        if (!p.atEnd()) {
            throw new IllegalArgumentException("JSON 末尾存在多余内容，位置 " + p.pos);
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) {
        Object o = parse(text);
        if (!(o instanceof Map)) {
            throw new IllegalArgumentException("请求体必须是 JSON 对象");
        }
        return (Map<String, Object>) o;
    }

    public static String stringify(Object value) {
        StringBuilder sb = new StringBuilder(256);
        write(value, sb, 0);
        return sb.toString();
    }

    private static void write(Object value, StringBuilder sb, int depth) {
        if (depth > 64) {
            throw new IllegalArgumentException("JSON 嵌套过深");
        }
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String) {
            quote((String) value, sb);
        } else if (value instanceof Boolean || value instanceof Number) {
            sb.append(value);
        } else if (value instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                quote(String.valueOf(e.getKey()), sb);
                sb.append(':');
                write(e.getValue(), sb, depth + 1);
            }
            sb.append('}');
        } else if (value instanceof Iterable) {
            sb.append('[');
            boolean first = true;
            for (Object item : (Iterable<?>) value) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                write(item, sb, depth + 1);
            }
            sb.append(']');
        } else if (value.getClass().isArray()) {
            sb.append('[');
            int n = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                write(java.lang.reflect.Array.get(value, i), sb, depth + 1);
            }
            sb.append(']');
        } else if (isScalarFallback(value)) {
            // JDK / 驱动私有类型不做反射（避免把 java.* 内部类拆成无意义的对象）
            quote(String.valueOf(value), sb);
        } else {
            // 业务 POJO（例如分页对象）按 public 字段 + JavaBean getter 展开为 JSON 对象。
            // 早期版本在这里直接 String.valueOf()，会把整个对象变成一个字符串，
            // 前端取不到 total/rows 却依然收到 HTTP 200，表现为「执行成功但日志列表为空」。
            write(toMap(value), sb, depth + 1);
        }
    }

    private static boolean isScalarFallback(Object value) {
        if (value instanceof Enum) {
            return true;
        }
        String name = value.getClass().getName();
        return name.startsWith("java.") || name.startsWith("javax.")
                || name.startsWith("sun.") || name.startsWith("com.sun.");
    }

    private static Map<String, Object> toMap(Object bean) {
        Map<String, Object> out = new LinkedHashMap<>();
        Class<?> type = bean.getClass();
        for (Field f : type.getFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            try {
                out.put(f.getName(), f.get(bean));
            } catch (IllegalAccessException ignored) {
                // 忽略不可访问的字段
            }
        }
        for (Method m : type.getMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.getParameterTypes().length != 0) {
                continue;
            }
            String n = m.getName();
            String key = null;
            if (n.startsWith("get") && n.length() > 3) {
                key = decap(n.substring(3));
            } else if (n.startsWith("is") && n.length() > 2
                    && (m.getReturnType() == boolean.class || m.getReturnType() == Boolean.class)) {
                key = decap(n.substring(2));
            }
            if (key == null || "class".equals(key) || out.containsKey(key)) {
                continue;
            }
            try {
                out.put(key, m.invoke(bean));
            } catch (Exception ignored) {
                // getter 抛异常时跳过该属性，不影响其它字段
            }
        }
        return out;
    }

    private static String decap(String s) {
        if (s.length() > 1 && Character.isUpperCase(s.charAt(0)) && Character.isUpperCase(s.charAt(1))) {
            return s;
        }
        return Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    private static void quote(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    private static final class Parser {
        private final String src;
        private int pos;

        Parser(String src) {
            this.src = src;
        }

        boolean atEnd() {
            return pos >= src.length();
        }

        void skipWhitespace() {
            while (!atEnd()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private char peek() {
            if (atEnd()) {
                throw new IllegalArgumentException("JSON 意外结束，位置 " + pos);
            }
            return src.charAt(pos);
        }

        Object value(int depth) {
            if (depth > 64) {
                throw new IllegalArgumentException("JSON 嵌套过深");
            }
            skipWhitespace();
            char c = peek();
            switch (c) {
                case '{': return object(depth + 1);
                case '[': return array(depth + 1);
                case '"': return string();
                case 't': literal("true"); return Boolean.TRUE;
                case 'f': literal("false"); return Boolean.FALSE;
                case 'n': literal("null"); return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return number();
                    }
                    throw new IllegalArgumentException("非法 JSON 字符 '" + c + "'，位置 " + pos);
            }
        }

        private void literal(String word) {
            if (!src.startsWith(word, pos)) {
                throw new IllegalArgumentException("非法 JSON 字面量，位置 " + pos);
            }
            pos += word.length();
        }

        private Map<String, Object> object(int depth) {
            pos++; // {
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (!atEnd() && peek() == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (peek() != '"') {
                    throw new IllegalArgumentException("对象键必须是字符串，位置 " + pos);
                }
                String key = string();
                skipWhitespace();
                if (peek() != ':') {
                    throw new IllegalArgumentException("缺少冒号，位置 " + pos);
                }
                pos++;
                map.put(key, value(depth));
                skipWhitespace();
                char c = peek();
                if (c == '}') {
                    pos++;
                    return map;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("对象缺少逗号或右括号，位置 " + pos);
                }
                pos++;
            }
        }

        private List<Object> array(int depth) {
            pos++; // [
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (!atEnd() && peek() == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(value(depth));
                skipWhitespace();
                char c = peek();
                if (c == ']') {
                    pos++;
                    return list;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("数组缺少逗号或右括号，位置 " + pos);
                }
                pos++;
            }
        }

        private String string() {
            pos++; // opening quote
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = peek();
                pos++;
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    char esc = peek();
                    pos++;
                    switch (esc) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("Unicode 转义不完整");
                            }
                            try {
                                sb.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                            } catch (NumberFormatException e) {
                                throw new IllegalArgumentException("非法 Unicode 转义", e);
                            }
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("非法转义 \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("字符串包含未转义控制字符");
                } else {
                    sb.append(c);
                }
            }
        }

        private Number number() {
            int start = pos;
            if (peek() == '-') {
                pos++;
            }
            while (!atEnd() && Character.isDigit(peek())) {
                pos++;
            }
            boolean floating = false;
            if (!atEnd() && peek() == '.') {
                floating = true;
                pos++;
                while (!atEnd() && Character.isDigit(peek())) {
                    pos++;
                }
            }
            if (!atEnd() && (peek() == 'e' || peek() == 'E')) {
                floating = true;
                pos++;
                if (!atEnd() && (peek() == '+' || peek() == '-')) {
                    pos++;
                }
                while (!atEnd() && Character.isDigit(peek())) {
                    pos++;
                }
            }
            String raw = src.substring(start, pos);
            try {
                return floating ? (Number) Double.valueOf(raw) : (Number) Long.valueOf(raw);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("非法 JSON 数字: " + raw, e);
            }
        }
    }
}
