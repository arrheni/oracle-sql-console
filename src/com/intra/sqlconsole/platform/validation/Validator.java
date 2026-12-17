package com.intra.sqlconsole.platform.validation;

import com.intra.sqlconsole.platform.error.AppException;
import java.util.Map;
import java.util.regex.Pattern;

/** 边界输入校验，所有外部输入必须先经过这里。 */
public final class Validator {

    private static final Pattern USERNAME = Pattern.compile("^[A-Za-z0-9_.\\-]{3,64}$");
    private static final Pattern ROLE = Pattern.compile("^(ADMIN|USER)$");

    private Validator() {}

    public static String str(Map<String, Object> body, String key, int maxLen) {
        Object v = body == null ? null : body.get(key);
        if (!(v instanceof String)) {
            throw AppException.validation("字段 " + key + " 必须为字符串");
        }
        String s = ((String) v).trim();
        if (s.isEmpty()) {
            throw AppException.validation("字段 " + key + " 不能为空");
        }
        if (s.length() > maxLen) {
            throw AppException.validation("字段 " + key + " 长度不能超过 " + maxLen);
        }
        return s;
    }

    public static String optionalStr(Map<String, Object> body, String key, int maxLen, String def) {
        Object v = body == null ? null : body.get(key);
        if (v == null) {
            return def;
        }
        if (!(v instanceof String)) {
            throw AppException.validation("字段 " + key + " 必须为字符串");
        }
        String s = ((String) v).trim();
        if (s.length() > maxLen) {
            throw AppException.validation("字段 " + key + " 长度不能超过 " + maxLen);
        }
        return s;
    }

    public static int positiveInt(String raw, String name, int def, int max) {
        if (raw == null || raw.trim().isEmpty()) {
            return def;
        }
        try {
            int v = Integer.parseInt(raw.trim());
            if (v < 1 || v > max) {
                throw AppException.validation(name + " 必须在 1-" + max + " 之间");
            }
            return v;
        } catch (NumberFormatException e) {
            throw AppException.validation(name + " 必须为整数");
        }
    }

    public static boolean bool(Map<String, Object> body, String key, boolean def) {
        Object v = body == null ? null : body.get(key);
        if (v == null) {
            return def;
        }
        if (v instanceof Boolean) {
            return (Boolean) v;
        }
        if (v instanceof String) {
            String s = ((String) v).trim();
            if (s.equalsIgnoreCase("true") || s.equals("Y") || s.equals("1")) return true;
            if (s.equalsIgnoreCase("false") || s.equals("N") || s.equals("0")) return false;
        }
        throw AppException.validation("字段 " + key + " 必须为布尔值");
    }

    public static String username(String value) {
        if (!USERNAME.matcher(value).matches()) {
            throw AppException.validation("用户名仅允许字母、数字、下划线、点、横线，长度 3-64");
        }
        return value;
    }

    public static String role(String value) {
        if (!ROLE.matcher(value).matches()) {
            throw AppException.validation("角色只能是 ADMIN 或 USER");
        }
        return value;
    }

    public static String password(String value) {
        if (value.length() < 10 || value.length() > 128) {
            throw AppException.validation("密码长度必须在 10-128 之间");
        }
        if (!value.matches(".*[A-Za-z].*") || !value.matches(".*\\d.*")) {
            throw AppException.validation("密码必须同时包含字母和数字");
        }
        return value;
    }
}
