package com.intra.sqlconsole.platform.util;

/** 文本工具：面向 Oracle VARCHAR2(n BYTE) 列的字节安全截断。 */
public final class Texts {

    private Texts() {}

    /**
     * 按 UTF-8 字节数截断，保证不会把一个多字节字符（或代理对）切成两半。
     *
     * <p>Oracle 的 {@code VARCHAR2(4000)} 默认按**字节**计长（除非建表时显式写 CHAR）。
     * 按字符数截断在 AL32UTF8 / ZHS16GBK 库上遇到中文就会超限，报 ORA-12899；
     * 直接按字节数组截断又可能留下半个字符，驱动解码后变成乱码或抛异常。
     * 这里按码点累加 UTF-8 长度，是两种库下都安全的保守上界（GBK 中文字节数更少）。
     *
     * @param s        原文，null 原样返回
     * @param maxBytes 允许的最大 UTF-8 字节数
     */
    public static String truncateBytes(String s, int maxBytes) {
        if (s == null || maxBytes <= 0) {
            return s;
        }
        int bytes = 0;
        int end = 0;
        int len = s.length();
        while (end < len) {
            int cp = s.codePointAt(end);
            int need = cp < 0x80 ? 1 : (cp < 0x800 ? 2 : (cp < 0x10000 ? 3 : 4));
            if (bytes + need > maxBytes) {
                break;
            }
            bytes += need;
            end += Character.charCount(cp);
        }
        return end >= len ? s : s.substring(0, end);
    }

    /** UTF-8 字节长度，用于判断是否需要截断。 */
    public static int utf8Length(String s) {
        if (s == null) {
            return 0;
        }
        int bytes = 0;
        int i = 0;
        int len = s.length();
        while (i < len) {
            int cp = s.codePointAt(i);
            bytes += cp < 0x80 ? 1 : (cp < 0x800 ? 2 : (cp < 0x10000 ? 3 : 4));
            i += Character.charCount(cp);
        }
        return bytes;
    }
}
