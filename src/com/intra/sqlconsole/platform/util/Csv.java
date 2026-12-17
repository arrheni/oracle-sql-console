package com.intra.sqlconsole.platform.util;

import java.util.List;

/**
 * CSV 输出工具（RFC 4180 + Excel 兼容）。
 *
 * <p>三点必须处理，否则导出的文件在 Excel 里是坏的：
 * <ul>
 *   <li>UTF-8 BOM：没有 BOM 时 Excel 按 ANSI 解码，中文全部乱码；</li>
 *   <li>全字段加引号：SQL 文本里含逗号、双引号、换行，裸输出会串列；</li>
 *   <li>公式注入：{@code =1+1}、{@code @SUM(A1)} 这类以 = + - @ 开头的单元格会被 Excel 当公式执行，
 *       文本列统一前置单引号转成纯文本。</li>
 * </ul>
 */
public final class Csv {

    private static final char BOM = '\uFEFF';

    private Csv() {}

    /**
     * 输出一个单元格。
     *
     * @param raw          原始值，null 输出空串
     * @param guardFormula 是否做公式注入防护（文本列传 true，数值列传 false）
     */
    public static String cell(String raw, boolean guardFormula) {
        if (raw == null) {
            return "\"\"";
        }
        String v = raw;
        if (guardFormula && isFormulaLike(v)) {
            v = "'" + v;
        }
        return '"' + v.replace("\"", "\"\"") + '"';
    }

    /** 文本列单元格（带公式注入防护）。 */
    public static String cell(String raw) {
        return cell(raw, true);
    }

    /** 是否可能被 Excel 当成公式执行：首个非空白字符是 = + - @，或以制表符/回车开头。 */
    static boolean isFormulaLike(String v) {
        if (v.isEmpty()) {
            return false;
        }
        char first = v.charAt(0);
        if (first == '\t' || first == '\r') {
            return true;
        }
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == ' ' || c == '\u3000') {
                continue;
            }
            return c == '=' || c == '+' || c == '-' || c == '@';
        }
        return false;
    }

    /** 拼接一行（不含行尾换行）。 */
    public static String row(List<String> cells) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(cells.get(i));
        }
        return sb.toString();
    }

    /**
     * 生成完整 CSV 文本：UTF-8 BOM + 表头 + 数据行，行尾统一 CRLF（Excel 与多数工具的默认）。
     *
     * @param header 表头**原始值**（这里统一转义，调用方不要自己加引号）
     * @param rows   数据行（每行是**已转义**的单元格列表，用 {@link #cell} 生成）
     */
    public static String build(List<String> header, List<List<String>> rows) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append(BOM);
        for (int i = 0; i < header.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(cell(header.get(i)));
        }
        sb.append("\r\n");
        for (List<String> r : rows) {
            sb.append(row(r)).append("\r\n");
        }
        return sb.toString();
    }
}
