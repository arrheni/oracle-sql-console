package com.intra.sqlconsole.features.executor;

import com.intra.sqlconsole.platform.error.AppException;
import com.intra.sqlconsole.platform.error.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL 安全闸门：允许 SELECT 查询与 INSERT / UPDATE / DELETE 补录；UPDATE/DELETE 必须带真实
 * WHERE 条件；拒绝恒真条件、多语句注入与注释伪装。前端做同样规则的即时阻断，这里做服务端强制校验。
 */
public final class SqlGuard {

    public static final class Statement {
        public static final String SELECT = "SELECT";

        public final String text;
        public final String type;
        public final boolean hasWhere;
        public final boolean tautologyWhere;

        Statement(String text, String type, boolean hasWhere, boolean tautologyWhere) {
            this.text = text;
            this.type = type;
            this.hasWhere = hasWhere;
            this.tautologyWhere = tautologyWhere;
        }
    }

    public static final class Plan {
        public final List<Statement> statements;
        public final String fullText;

        Plan(List<Statement> statements, String fullText) {
            this.statements = statements;
            this.fullText = fullText;
        }

        /** 单条 SELECT：走查询通道，结果按分页表格返回，不开启写事务。 */
        public boolean isQuery() {
            return statements.size() == 1 && Statement.SELECT.equals(statements.get(0).type);
        }
    }

    private static final Pattern WHERE = Pattern.compile("\\bWHERE\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FOR_UPDATE = Pattern.compile("\\bFOR\\s+UPDATE\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SELECT_INTO = Pattern.compile("\\bINTO\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern EQ_NUM = Pattern.compile("\\b(\\d+)\\s*=\\s*(\\d+)\\b");
    private static final Pattern NE_NUM = Pattern.compile("\\b(\\d+)\\s*(!=|<>)\\s*(\\d+)\\b");
    private static final Pattern EQ_STR = Pattern.compile("'([^']*)'\\s*=\\s*'([^']*)'");

    private final int maxChars;
    private final int maxStatements;
    private final boolean blockTautology;

    public SqlGuard(int maxChars, int maxStatements, boolean blockTautology) {
        this.maxChars = maxChars;
        this.maxStatements = maxStatements;
        this.blockTautology = blockTautology;
    }

    public Plan analyze(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw AppException.validation("SQL 不能为空");
        }
        String sql = raw.trim();
        if (sql.length() > maxChars) {
            throw new AppException(ErrorCode.PAYLOAD_TOO_LARGE,
                    "SQL 长度不能超过 " + maxChars + " 个字符");
        }

        char[] masked = mask(sql);
        List<Statement> statements = new ArrayList<>();
        int start = 0;
        for (int i = 0; i <= masked.length; i++) {
            if (i == masked.length || masked[i] == ';') {
                String original = sql.substring(start, i).trim();
                String structural = new String(masked, start, i - start).trim();
                if (!structural.isEmpty()) {
                    statements.add(validateOne(original, structural));
                }
                start = i + 1;
            }
        }
        if (statements.isEmpty()) {
            throw AppException.validation("未识别出可执行的 SQL 语句");
        }
        if (statements.size() > maxStatements) {
            throw new AppException(ErrorCode.TOO_MANY_STATEMENTS,
                    "一次最多执行 " + maxStatements + " 条语句，请拆分后提交");
        }
        // 查询与补录不能混在一次提交里：SELECT 走只读通道，写入走事务通道，语义不同
        if (statements.size() > 1) {
            boolean hasQuery = false;
            boolean hasWrite = false;
            for (Statement s : statements) {
                if (Statement.SELECT.equals(s.type)) {
                    hasQuery = true;
                } else {
                    hasWrite = true;
                }
            }
            if (hasQuery && hasWrite) {
                throw new AppException(ErrorCode.UNSUPPORTED_SQL,
                        "查询与补录语句不能混在一次执行中，请拆开分别提交");
            }
        }
        return new Plan(statements, sql);
    }

    private Statement validateOne(String original, String structural) {
        String first = structural.split("\\s+", 2)[0].toUpperCase(Locale.ROOT);
        if (Statement.SELECT.equals(first)) {
            return validateSelect(original, structural);
        }
        if (!"INSERT".equals(first) && !"UPDATE".equals(first) && !"DELETE".equals(first)) {
            throw new AppException(ErrorCode.UNSUPPORTED_SQL,
                    "仅允许 SELECT 查询与 INSERT / UPDATE / DELETE 数据补录语句，拒绝：" + preview(first));
        }
        String upper = structural.toUpperCase(Locale.ROOT);
        boolean hasWhere = WHERE.matcher(upper).find();
        boolean massWrite = "UPDATE".equals(first) || "DELETE".equals(first);
        if (massWrite && !hasWhere) {
            throw new AppException(ErrorCode.WHERE_REQUIRED,
                    first + " 语句缺少 WHERE 条件，出于数据安全考虑已被阻断：" + preview(original));
        }
        // 恒真条件只对批量写有意义，且只检查 WHERE 条件本身：
        // SET 子句里的 '1=1' / 'a'='a' 是要写入的数据，不是恒真条件，不能误伤。
        boolean tautology = massWrite && hasWhere && isTautology(original, structural);
        if (tautology && blockTautology) {
            throw new AppException(ErrorCode.TAUTOLOGY_WHERE,
                    "检测到 WHERE 恒真条件（如 1=1），已阻断：" + preview(original));
        }
        return new Statement(original, first, hasWhere, tautology);
    }

    /**
     * 查询白名单：只放行只读 SELECT。
     * FOR UPDATE 会给数据行加锁（等于在别人事务里挂锁），SELECT INTO 属于 PL/SQL 赋值语法，
     * 两者都直接拒绝；分号拆分已在 analyze 中完成，这里不再有第二条语句。
     */
    private Statement validateSelect(String original, String structural) {
        String upper = structural.toUpperCase(Locale.ROOT);
        if (FOR_UPDATE.matcher(upper).find()) {
            throw new AppException(ErrorCode.UNSUPPORTED_SQL,
                    "SELECT ... FOR UPDATE 会对数据行加锁，已被阻断：" + preview(original));
        }
        if (SELECT_INTO.matcher(upper).find()) {
            throw new AppException(ErrorCode.UNSUPPORTED_SQL,
                    "不支持 SELECT INTO（赋值语法仅在 PL/SQL 中可用），请写成普通查询：" + preview(original));
        }
        return new Statement(original, Statement.SELECT, false, false);
    }

    /**
     * 恒真只检查 WHERE 条件本身，避免把 SET / VALUES 里的字面量误判为恒真。
     * 掩码与原文逐字符位置一一对应，用掩码版定位 WHERE 起点后，可在原文同一位置截取 WHERE 子句。
     * 数字恒真用掩码版（字符串里的 1=1 已被抹成空格），字符串恒真用原文（掩码后是空格无法比较）。
     */
    private boolean isTautology(String original, String structural) {
        Matcher where = WHERE.matcher(structural);
        if (!where.find()) {
            return false;
        }
        int from = where.end();
        String whereMasked = structural.substring(from);
        String whereRaw = original.substring(Math.min(from, original.length()));
        return tautologyNumeric(whereMasked) || tautologyString(whereRaw);
    }

    /** 数字恒真：1=1 或 1<>2 这类；输入必须是掩码版，字符串内容已被抹成空格。 */
    private boolean tautologyNumeric(String masked) {
        Matcher num = EQ_NUM.matcher(masked);
        while (num.find()) {
            if (num.group(1).equals(num.group(2))) {
                return true;
            }
        }
        Matcher ne = NE_NUM.matcher(masked);
        while (ne.find()) {
            if (!ne.group(1).equals(ne.group(3))) {
                return true;
            }
        }
        return false;
    }

    /** 字符串恒真：'a'='a'；输入必须是原文 WHERE 片段（掩码后字符串不可见）。 */
    private boolean tautologyString(String rawWhere) {
        Matcher str = EQ_STR.matcher(rawWhere);
        while (str.find()) {
            if (str.group(1).equalsIgnoreCase(str.group(2))) {
                return true;
            }
        }
        return false;
    }

    private static String preview(String s) {
        String p = s.replaceAll("\\s+", " ").trim();
        return p.length() > 120 ? p.substring(0, 120) + "…" : p;
    }

    /**
     * 将字符串字面量与注释中的字符替换为空格，保留结构字符位置，
     * 从而避免 '; DROP'、-- WHERE、块注释伪装 WHERE 之类的绕过方式。
     */
    private static char[] mask(String sql) {
        char[] src = sql.toCharArray();
        char[] out = src.clone();
        int i = 0;
        while (i < src.length) {
            char c = src[i];
            if (c == '-' && i + 1 < src.length && src[i + 1] == '-') {
                while (i < src.length && src[i] != '\n' && src[i] != '\r') {
                    out[i] = ' ';
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < src.length && src[i + 1] == '*') {
                out[i] = ' ';
                out[i + 1] = ' ';
                i += 2;
                while (i < src.length) {
                    if (src[i] == '*' && i + 1 < src.length && src[i + 1] == '/') {
                        out[i] = ' ';
                        out[i + 1] = ' ';
                        i += 2;
                        break;
                    }
                    out[i] = ' ';
                    i++;
                }
                continue;
            }
            if (c == '\'') {
                // Oracle 替代引号 q'[text]' / q'{text}' / q'<text>' / q'(text)'
                if (i >= 1 && (src[i - 1] == 'q' || src[i - 1] == 'Q') && i + 1 < src.length) {
                    char open = src[i + 1];
                    char close = ' ';
                    if (open == '[') close = ']';
                    else if (open == '{') close = '}';
                    else if (open == '(') close = ')';
                    else if (open == '<') close = '>';
                    else close = open;
                    out[i] = ' ';
                    out[i + 1] = ' ';
                    i += 2;
                    while (i < src.length) {
                        if (src[i] == close && i + 1 < src.length && src[i + 1] == '\'') {
                            out[i] = ' ';
                            out[i + 1] = ' ';
                            i += 2;
                            break;
                        }
                        out[i] = ' ';
                        i++;
                    }
                    continue;
                }
                out[i] = ' ';
                i++;
                while (i < src.length) {
                    if (src[i] == '\'') {
                        if (i + 1 < src.length && src[i + 1] == '\'') {
                            out[i] = ' ';
                            out[i + 1] = ' ';
                            i += 2;
                            continue;
                        }
                        out[i] = ' ';
                        i++;
                        break;
                    }
                    out[i] = ' ';
                    i++;
                }
                continue;
            }
            i++;
        }
        return out;
    }
}
