/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 数据源 SQL 安全闸门。
 * <p>
 * 只做词法层面的硬约束：单语句、剔除注释、拒绝可执行注释、按语句类型检查危险动词。
 * 真正的权限边界是数据库账号授权与人工审批；这里负责把模型最容易误用、或提示注入最容易利用的写法挡在执行前。
 * <p>
 * 返回的是清理后的 SQL（注释已删、末尾分号已去掉），调用方应直接执行返回值。
 */
public final class DbStatementGuard {

    public enum Kind {
        QUERY, WRITE, DDL
    }

    private static final int MAX_SQL_LENGTH = 20_000;

    private static final Set<String> CTE_MAIN_VERBS =
            Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "REPLACE");

    private static final Set<String> WRITE_VERBS =
            Set.of("INSERT", "UPDATE", "DELETE", "REPLACE");

    private static final Set<String> DDL_VERBS =
            Set.of("CREATE", "ALTER", "DROP", "TRUNCATE", "RENAME");

    private static final Set<String> DDL_OBJECTS =
            Set.of("TABLE", "VIEW", "INDEX");

    private static final Set<String> DDL_FORBIDDEN_OBJECTS = Set.of(
            "USER", "ROLE", "EVENT", "TRIGGER", "PROCEDURE", "FUNCTION",
            "DATABASE", "SCHEMA", "SERVER", "TABLESPACE");

    private static final Set<String> QUERY_FORBIDDEN_VERBS = Set.of(
            "INSERT", "UPDATE", "DELETE", "REPLACE",
            "CREATE", "ALTER", "DROP", "TRUNCATE", "RENAME", "SHOW");

    /**
     * SET 不在此列：UPDATE / INSERT ... SET 是写入语句的合法子句，作为主语句时会被类型判断直接拒绝
     */
    private static final Set<String> GLOBAL_FORBIDDEN_VERBS = Set.of(
            "CALL", "EXEC", "EXECUTE", "PREPARE", "DEALLOCATE",
            "GRANT", "REVOKE", "LOCK", "UNLOCK", "HANDLER", "LOAD",
            "SHUTDOWN", "KILL", "ANALYZE", "OPTIMIZE", "USE",
            "BEGIN", "COMMIT", "ROLLBACK");

    private DbStatementGuard() {
    }

    /**
     * 只读查询：SELECT、WITH→SELECT、EXPLAIN SELECT/WITH、DESC/DESCRIBE。
     */
    public static String validateQuery(String sql) {
        return validate(sql, Kind.QUERY);
    }

    /**
     * 数据写入：单条 INSERT/UPDATE/DELETE/REPLACE，UPDATE/DELETE 必须带最外层 WHERE。
     */
    public static String validateWrite(String sql) {
        return validate(sql, Kind.WRITE);
    }

    /**
     * 结构变更：只允许对 TABLE / VIEW / INDEX 的 CREATE/ALTER/DROP/TRUNCATE/RENAME。
     */
    public static String validateDdl(String sql) {
        return validate(sql, Kind.DDL);
    }

    static String validate(String rawSql, Kind kind) {
        String sql = requireSql(rawSql);
        Scan primary = scan(sql, true, true);
        Scan alternative = scan(sql, false, false);
        // 反斜杠是否转义在 MySQL 默认模式与 NO_BACKSLASH_ESCAPES 下不同，两种解释都不能出现内部分号
        if (primary.internalSemicolon || alternative.internalSemicolon) {
            throw new IllegalArgumentException("一次只能执行一条 SQL 语句");
        }
        switch (kind) {
            case QUERY -> checkQuery(primary.tokens);
            case WRITE -> checkWrite(primary.tokens);
            case DDL -> checkDdl(primary.tokens);
        }
        return primary.sql;
    }

    private static String requireSql(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL 不能为空");
        }
        if (sql.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("SQL 含非法字符");
        }
        if (sql.length() > MAX_SQL_LENGTH) {
            throw new IllegalArgumentException("SQL 长度不能超过 " + MAX_SQL_LENGTH + " 字符");
        }
        return sql;
    }

    private static void checkQuery(List<Token> tokens) {
        String verb = mainVerb(tokens);
        switch (verb) {
            case "SELECT" -> checkSelectTokens(tokens);
            case "EXPLAIN" -> checkExplainTokens(tokens);
            case "DESC", "DESCRIBE" -> checkDescribeTokens(tokens);
            default -> throw new IllegalArgumentException("查询工具只允许 SELECT / EXPLAIN SELECT / DESC 语句");
        }
    }

    private static void checkSelectTokens(List<Token> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.depth == 0 && "FOR".equals(token.text) && i + 1 < tokens.size()) {
                Token next = tokens.get(i + 1);
                if ("UPDATE".equals(next.text) || "SHARE".equals(next.text)) {
                    throw new IllegalArgumentException("查询工具不允许 FOR UPDATE / FOR SHARE 加锁读");
                }
            }
            if (token.depth == 0 && QUERY_FORBIDDEN_VERBS.contains(token.text)) {
                throw new IllegalArgumentException("查询工具不允许 " + token.text + " 语句");
            }
        }
        for (Token token : tokens) {
            if ("INTO".equals(token.text)) {
                throw new IllegalArgumentException("查询工具不允许 SELECT ... INTO（写文件或变量）");
            }
            if ("LOAD_FILE".equals(token.text)) {
                throw new IllegalArgumentException("查询工具不允许调用 LOAD_FILE 读取服务器文件");
            }
        }
        rejectGlobalForbidden(tokens);
    }

    private static void checkExplainTokens(List<Token> tokens) {
        if (tokens.size() > 1 && "ANALYZE".equals(tokens.get(1).text)) {
            throw new IllegalArgumentException("不支持 EXPLAIN ANALYZE（会真实执行语句），请改用 EXPLAIN");
        }
        String verb = null;
        for (int i = 1; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.depth == 0 && (CTE_MAIN_VERBS.contains(token.text) || "TABLE".equals(token.text))) {
                verb = token.text;
                break;
            }
        }
        if (!"SELECT".equals(verb)) {
            throw new IllegalArgumentException("EXPLAIN 只允许分析 SELECT / WITH 查询");
        }
        checkSelectTokens(tokens);
    }

    private static void checkDescribeTokens(List<Token> tokens) {
        for (Token token : tokens) {
            if (token.depth == 0 && (QUERY_FORBIDDEN_VERBS.contains(token.text)
                    || CTE_MAIN_VERBS.contains(token.text))) {
                throw new IllegalArgumentException("DESC 只用于查看表结构");
            }
        }
        rejectGlobalForbidden(tokens);
    }

    private static void checkWrite(List<Token> tokens) {
        String verb = mainVerb(tokens);
        if (!WRITE_VERBS.contains(verb)) {
            throw new IllegalArgumentException("写入工具只允许 INSERT / UPDATE / DELETE / REPLACE 单条语句");
        }
        if ("WITH".equals(tokens.get(0).text)) {
            throw new IllegalArgumentException("暂不支持 CTE 后接写入语句");
        }
        if ("UPDATE".equals(verb) || "DELETE".equals(verb)) {
            requireWhere(tokens, verb);
        }
        for (Token token : tokens) {
            if (token.depth == 0 && DDL_VERBS.contains(token.text)) {
                throw new IllegalArgumentException("写入工具不允许执行 " + token.text + " 等结构变更语句");
            }
        }
        rejectGlobalForbidden(tokens);
    }

    private static void requireWhere(List<Token> tokens, String verb) {
        for (Token token : tokens) {
            if (token.depth == 0 && "WHERE".equals(token.text)) {
                return;
            }
        }
        throw new IllegalArgumentException(verb + " 必须带 WHERE 条件（仅接受最外层 WHERE）");
    }

    private static void checkDdl(List<Token> tokens) {
        Token first = tokens.get(0);
        if (first.depth != 0 || !DDL_VERBS.contains(first.text)) {
            throw new IllegalArgumentException("DDL 工具只允许 CREATE / ALTER / DROP / TRUNCATE / RENAME 语句");
        }
        if ("TRUNCATE".equals(first.text)
                && (tokens.size() < 2 || !"TABLE".equals(tokens.get(1).text))) {
            throw new IllegalArgumentException("TRUNCATE 必须写成 TRUNCATE TABLE 表名");
        }
        String object = null;
        for (int i = 1; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.depth != 0) {
                continue;
            }
            if (DDL_FORBIDDEN_OBJECTS.contains(token.text)) {
                throw new IllegalArgumentException("不允许对 " + token.text + " 执行 DDL");
            }
            if (DDL_OBJECTS.contains(token.text)) {
                object = token.text;
                break;
            }
        }
        if (object == null) {
            throw new IllegalArgumentException("DDL 只能作用于 TABLE / VIEW / INDEX");
        }
        rejectGlobalForbidden(tokens);
    }

    private static void rejectGlobalForbidden(List<Token> tokens) {
        for (Token token : tokens) {
            if (token.depth == 0 && GLOBAL_FORBIDDEN_VERBS.contains(token.text)) {
                throw new IllegalArgumentException("不允许执行 " + token.text + " 语句");
            }
        }
    }

    /**
     * WITH 语句的主语句：深度 0 的第一个 SELECT/INSERT/UPDATE/DELETE/REPLACE，
     * 跳过 REPLACE(...)、INSERT(...) 这类与 CTE 同名的函数调用。
     */
    private static String mainVerb(List<Token> tokens) {
        Token first = tokens.get(0);
        if (first.depth != 0) {
            throw new IllegalArgumentException("SQL 不能以括号开头");
        }
        if (!"WITH".equals(first.text)) {
            return first.text;
        }
        for (int i = 1; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.depth == 0 && !token.parenAfter && CTE_MAIN_VERBS.contains(token.text)) {
                return token.text;
            }
        }
        throw new IllegalArgumentException("WITH 语句缺少主查询");
    }

    private static Scan scan(String sql, boolean backslashEscapes, boolean strict) {
        int n = sql.length();
        StringBuilder executable = new StringBuilder(n);
        StringBuilder masked = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                int end = scanQuoted(sql, i, c, backslashEscapes && c == '\'');
                if (end < 0) {
                    if (strict) {
                        throw new IllegalArgumentException("SQL 字符串或标识符未闭合");
                    }
                    end = n;
                }
                executable.append(sql, i, end);
                appendSpaces(masked, end - i);
                i = end;
                continue;
            }
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-'
                    && (i + 2 >= n || isSpace(sql.charAt(i + 2)))) {
                i = maskLineComment(sql, i, executable, masked);
                continue;
            }
            if (c == '#') {
                i = maskLineComment(sql, i, executable, masked);
                continue;
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                if (strict && i + 2 < n && sql.charAt(i + 2) == '!') {
                    throw new IllegalArgumentException("SQL 不允许使用 MySQL 可执行注释（/*! ... */）");
                }
                int close = sql.indexOf("*/", i + 2);
                if (close < 0) {
                    if (strict) {
                        throw new IllegalArgumentException("SQL 注释未闭合");
                    }
                    appendSpaces(masked, n - i);
                    executable.append(' ');
                    i = n;
                    continue;
                }
                int end = close + 2;
                appendSpaces(masked, end - i);
                executable.append(' ');
                i = end;
                continue;
            }
            executable.append(c);
            masked.append(c);
            i++;
        }
        return new Scan(cleanSql(executable.toString()), tokenize(masked), hasInternalSemicolon(masked));
    }

    /**
     * @return 引号闭合后的下标（不含）；未闭合返回 -1
     */
    private static int scanQuoted(String sql, int start, char quote, boolean backslashEscapes) {
        int n = sql.length();
        int i = start + 1;
        while (i < n) {
            char c = sql.charAt(i);
            if (backslashEscapes && c == '\\' && i + 1 < n) {
                i += 2;
                continue;
            }
            if (c == quote) {
                if (i + 1 < n && sql.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return -1;
    }

    private static int maskLineComment(String sql, int start, StringBuilder executable, StringBuilder masked) {
        int end = start;
        while (end < sql.length() && sql.charAt(end) != '\n' && sql.charAt(end) != '\r') {
            end++;
        }
        appendSpaces(masked, end - start);
        executable.append(' ');
        return end;
    }

    private static String cleanSql(String sql) {
        String cleaned = sql.strip();
        if (cleaned.endsWith(";")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).stripTrailing();
        }
        return cleaned;
    }

    private static List<Token> tokenize(StringBuilder masked) {
        List<Token> tokens = new ArrayList<>();
        int depth = 0;
        int n = masked.length();
        for (int i = 0; i < n; i++) {
            char c = masked.charAt(i);
            if (c == '(') {
                depth++;
                continue;
            }
            if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
                continue;
            }
            if (!isIdentStart(c)) {
                continue;
            }
            int start = i;
            while (i + 1 < n && isIdentPart(masked.charAt(i + 1))) {
                i++;
            }
            int after = i + 1;
            while (after < n && Character.isWhitespace(masked.charAt(after))) {
                after++;
            }
            boolean parenAfter = after < n && masked.charAt(after) == '(';
            tokens.add(new Token(masked.substring(start, i + 1).toUpperCase(Locale.ROOT), depth, parenAfter));
        }
        return tokens;
    }

    private static boolean hasInternalSemicolon(StringBuilder masked) {
        int lastNonSpace = -1;
        for (int i = 0; i < masked.length(); i++) {
            if (!Character.isWhitespace(masked.charAt(i))) {
                lastNonSpace = i;
            }
        }
        int depth = 0;
        for (int i = 0; i < masked.length(); i++) {
            char c = masked.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
            } else if (c == ';' && depth == 0 && i != lastNonSpace) {
                return true;
            }
        }
        return false;
    }

    private static void appendSpaces(StringBuilder builder, int count) {
        for (int i = 0; i < count; i++) {
            builder.append(' ');
        }
    }

    private static boolean isSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private record Token(String text, int depth, boolean parenAfter) {
    }

    private record Scan(String sql, List<Token> tokens, boolean internalSemicolon) {
    }
}
