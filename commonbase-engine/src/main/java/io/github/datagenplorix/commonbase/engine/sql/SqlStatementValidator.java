package io.github.datagenplorix.commonbase.engine.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;

/**
 * Read-only SQL guard shared by the service and every engine adapter.
 *
 * <p>The guard lexes the SQL with the rules of the target dialect
 * ({@link SqlDialect}) so that the parsed text matches what the database
 * server parses. Rules:</p>
 * <ul>
 *   <li>only the statement families declared by the engine capabilities are
 *       accepted as the first keyword (typically {@code SELECT}, {@code WITH},
 *       {@code SHOW}, {@code DESCRIBE}, {@code EXPLAIN});</li>
 *   <li>exactly one statement is allowed; a trailing semicolon is accepted;</li>
 *   <li>data-modifying or schema-changing keywords ({@code INSERT},
 *       {@code UPDATE}, {@code DELETE}, {@code MERGE}, {@code CREATE},
 *       {@code ALTER}, {@code DROP}, ...) are rejected wherever they appear
 *       outside string literals, quoted identifiers and comments, so a
 *       data-modifying CTE or {@code EXPLAIN ANALYZE INSERT} cannot slip
 *       through;</li>
 *   <li>{@code SELECT ... INTO} (which can create a table or write a file) is
 *       rejected as well;</li>
 *   <li>executable comments ({@code /*!...*}{@code /}, {@code /*M!...*}{@code /})
 *       are rejected outright;</li>
 *   <li>MySQL is validated under both backslash-escape modes, so a server
 *       running with {@code NO_BACKSLASH_ESCAPES} cannot turn a string into a
 *       second statement.</li>
 *   <li>Spark is validated under both the Spark 2 non-nesting and the Spark
 *       3+/4 ANSI nested block-comment modes, and under both the default and
 *       the legacy {@code escapedStringLiterals} string rules; raw string
 *       literals ({@code r'...'} / {@code R"..."}) are rejected explicitly
 *       because they end at the first quote regardless of backslashes.</li>
 *   <li>{@code SHOW} keeps its own syntax exemption because it legitimately
 *       needs {@code CREATE} ({@code SHOW CREATE TABLE}) and has no DML
 *       execution path. {@code DESCRIBE} is not a blanket exemption: it is an
 *       alias of {@code EXPLAIN} on MySQL and is only accepted for
 *       table-structure inspection, so {@code DESCRIBE ANALYZE ...} (which
 *       executes its statement) and DML keywords after {@code DESCRIBE} are
 *       rejected.</li>
 * </ul>
 */
public final class SqlStatementValidator {

    private static final Set<String> FORBIDDEN_KEYWORDS = Set.of(
            // DML
            "INSERT", "UPDATE", "DELETE", "MERGE", "REPLACE", "UPSERT", "TRUNCATE",
            // DDL and privilege changes
            "CREATE", "ALTER", "DROP", "RENAME", "GRANT", "REVOKE",
            // other write-capable or administrative statements
            "COPY", "INTO", "CALL", "DO", "LOAD", "LOAD_FILE", "ATTACH", "DETACH", "PRAGMA",
            "VACUUM", "REINDEX", "CLUSTER", "REFRESH", "EXPORT", "IMPORT", "BULK",
            "SHUTDOWN", "KILL", "HANDLER");

    /**
     * Forbidden keywords that are also names of ordinary scalar functions when
     * directly followed by an opening parenthesis (for example MySQL
     * {@code INSERT(str, pos, len, newstr)}, {@code REPLACE(str, from, to)}
     * and {@code TRUNCATE(number, decimals)}). A keyword used as a function
     * call cannot start a data-modifying statement.
     */
    private static final Set<String> FUNCTION_CAPABLE_KEYWORDS = Set.of("INSERT", "REPLACE", "TRUNCATE");

    /**
     * Keywords rejected after {@code DESCRIBE}. Besides every DML/DDL keyword,
     * {@code EXPLAIN ANALYZE} (reached through {@code DESCRIBE ANALYZE} on MySQL)
     * executes its statement, and query starters turn the statement into an
     * EXPLAIN query instead of a table-structure description. Only the
     * descriptive forms ({@code DESCRIBE [EXTENDED|FORMATTED] table ...}) are
     * accepted.
     */
    private static final Set<String> DESCRIBE_FORBIDDEN_KEYWORDS = describeForbiddenKeywords();

    private SqlStatementValidator() {
    }

    private static Set<String> describeForbiddenKeywords() {
        Set<String> keywords = new java.util.HashSet<>(FORBIDDEN_KEYWORDS);
        keywords.addAll(Set.of("ANALYZE", "SELECT", "WITH", "VALUES", "EXPLAIN"));
        return Set.copyOf(keywords);
    }

    /**
     * @param sql          SQL text
     * @param dialect      lexical rules of the target database
     * @param allowed      statement kinds the engine supports
     * @param maxSqlLength maximum accepted SQL length
     * @return the detected statement kind
     * @throws QueryException with {@link QueryError#INVALID_SQL} when the SQL
     *                        is rejected
     */
    public static SqlStatementKind validate(
            String sql, SqlDialect dialect, Set<SqlStatementKind> allowed, int maxSqlLength) {
        if (dialect == null) {
            throw invalid("SQL dialect must not be null");
        }
        if (sql == null || sql.isBlank()) {
            throw invalid("SQL must not be blank");
        }
        if (sql.length() > maxSqlLength) {
            throw invalid("SQL exceeds the maximum length of " + maxSqlLength + " characters");
        }
        if (allowed == null || allowed.isEmpty()) {
            throw invalid("no read-only statement type is allowed for this engine");
        }
        // MySQL servers may run with NO_BACKSLASH_ESCAPES, Spark 2 and Spark
        // 3+/4 disagree on comment nesting, and Spark may run with the legacy
        // escapedStringLiterals setting. A query is only accepted when it is
        // read-only under every lexing mode the target server may use.
        SqlStatementKind kind = null;
        for (SqlDialect.LexMode mode : dialect.lexingModes()) {
            SqlStatementKind current = validateOnce(sql, dialect, mode, allowed);
            if (kind == null) {
                kind = current;
            } else if (kind != current) {
                throw invalid("SQL is parsed as different statement types under the dialect's lexical modes");
            }
        }
        return kind;
    }

    private static SqlStatementKind validateOnce(
            String sql, SqlDialect dialect, SqlDialect.LexMode mode, Set<SqlStatementKind> allowed) {
        List<Token> tokens = tokenize(sql, dialect, mode);
        if (tokens.isEmpty()) {
            throw invalid("SQL must not be blank");
        }
        Token first = tokens.get(0);
        if (first.type != TokenType.WORD) {
            throw invalid("SQL must start with a read-only statement keyword");
        }
        String keyword = first.text.toUpperCase(Locale.ROOT);
        SqlStatementKind kind = SqlStatementKind.fromKeyword(keyword)
                .orElseThrow(() -> invalid("only read-only statements are allowed; found: " + safeKeyword(keyword)));
        if (!allowed.contains(kind)) {
            throw invalid("statement type " + kind + " is not supported by this engine");
        }
        boolean firstSemicolonSeen = false;
        boolean hasStatementContent = false;
        for (int index = 0; index < tokens.size(); index++) {
            Token token = tokens.get(index);
            if (token.type != TokenType.SEMICOLON) {
                hasStatementContent = true;
            }
            if (index == 0) {
                continue;
            }
            if (token.type == TokenType.SEMICOLON) {
                firstSemicolonSeen = true;
                continue;
            }
            if (firstSemicolonSeen) {
                throw invalid("multiple statements are not allowed");
            }
            if (token.type != TokenType.WORD) {
                continue;
            }
            String upper = token.text.toUpperCase(Locale.ROOT);
            if (kind == SqlStatementKind.SHOW) {
                // SHOW syntax legitimately contains CREATE (SHOW CREATE TABLE)
                // and has no DML execution path; anything after a semicolon is
                // still rejected by the multiple-statement check above.
                continue;
            }
            if (kind == SqlStatementKind.DESCRIBE) {
                // DESCRIBE is an alias of EXPLAIN on MySQL. It must not be a
                // blanket exemption: only table-structure inspection is
                // allowed, so EXPLAIN ANALYZE (which executes its statement)
                // and any DML/DDL keyword are rejected.
                if (DESCRIBE_FORBIDDEN_KEYWORDS.contains(upper)) {
                    throw invalid("DESCRIBE only supports table structure inspection; found keyword: "
                            + safeKeyword(upper));
                }
                continue;
            }
            if (FORBIDDEN_KEYWORDS.contains(upper)) {
                Token next = index + 1 < tokens.size() ? tokens.get(index + 1) : null;
                if (FUNCTION_CAPABLE_KEYWORDS.contains(upper)
                        && next != null && next.type == TokenType.LPAREN) {
                    continue;
                }
                throw invalid("statement contains a forbidden keyword: " + safeKeyword(upper));
            }
        }
        if (!hasStatementContent) {
            throw invalid("SQL must not be blank");
        }
        return kind;
    }

    private static QueryException invalid(String message) {
        return new QueryException(QueryError.INVALID_SQL, message);
    }

    private static String safeKeyword(String keyword) {
        String cleaned = keyword.replaceAll("[^A-Za-z0-9_$]", "");
        return cleaned.length() <= 32 ? cleaned : cleaned.substring(0, 32);
    }

    /**
     * Splits the SQL into the tokens relevant for the guard. Strings, quoted
     * identifiers and comments are skipped according to the dialect; semicolons,
     * opening parentheses and bare words are kept.
     */
    private static List<Token> tokenize(String sql, SqlDialect dialect, SqlDialect.LexMode mode) {
        List<Token> tokens = new ArrayList<>();
        boolean backslashEscapes = mode.backslashEscapes();
        int length = sql.length();
        int index = 0;
        while (index < length) {
            char current = sql.charAt(index);
            if (Character.isWhitespace(current)) {
                index++;
                continue;
            }
            if (current == '-' && index + 1 < length && sql.charAt(index + 1) == '-') {
                if (dialect.dashCommentRequiresWhitespace() && !isCommentWhitespace(sql, index + 2)) {
                    // For MySQL "--1" is double negation, not a comment.
                    index += 2;
                    continue;
                }
                index = skipLineComment(sql, index + 2);
                continue;
            }
            if (current == '#' && dialect.hashLineComments()) {
                index = skipLineComment(sql, index + 1);
                continue;
            }
            if (current == '/' && index + 1 < length && sql.charAt(index + 1) == '*') {
                if (isExecutableComment(sql, index)) {
                    throw invalid("executable comments are not allowed");
                }
                index = mode.nestedBlockComments()
                        ? skipNestedBlockComment(sql, index + 2)
                        : skipBlockComment(sql, index + 2);
                continue;
            }
            if (current == '\'') {
                boolean escapes = backslashEscapes
                        || (dialect.escapeStringPrefix() && isEscapeStringPrefix(sql, index));
                index = skipSingleQuoted(sql, index + 1, escapes);
                continue;
            }
            if (current == '"') {
                index = skipQuoted(sql, index + 1, '"', backslashEscapes && dialect.backslashEscapesDoubleQuotes());
                continue;
            }
            if (current == '`' && dialect.backtickIdentifiers()) {
                index = skipQuoted(sql, index + 1, '`', false);
                continue;
            }
            if (current == '$' && dialect.dollarQuotedStrings()) {
                int next = skipDollarQuoted(sql, index);
                if (next > index) {
                    index = next;
                    continue;
                }
            }
            if (current == ';') {
                tokens.add(new Token(TokenType.SEMICOLON, ";"));
                index++;
                continue;
            }
            if (current == '(') {
                tokens.add(new Token(TokenType.LPAREN, "("));
                index++;
                continue;
            }
            if (isWordStart(current)) {
                int start = index;
                index++;
                while (index < length && isWordPart(sql.charAt(index))) {
                    index++;
                }
                String word = sql.substring(start, index);
                if (dialect.rejectsRawStringLiterals() && isRawStringPrefix(word, sql, index)) {
                    throw invalid("raw string literals are not supported by the read-only SQL guard");
                }
                tokens.add(new Token(TokenType.WORD, word));
                continue;
            }
            // Punctuation and operators are irrelevant for the guard.
            index++;
        }
        return tokens;
    }

    private static boolean isCommentWhitespace(String sql, int from) {
        if (from >= sql.length()) {
            return true;
        }
        char character = sql.charAt(from);
        // MySQL only accepts ASCII whitespace/control characters after "--";
        // any other character (for example a Unicode space) means "--" is
        // double negation, so the following text is scanned as SQL.
        return character <= ' ';
    }

    private static boolean isExecutableComment(String sql, int index) {
        if (index + 2 >= sql.length()) {
            return false;
        }
        char marker = sql.charAt(index + 2);
        if (marker == '!') {
            return true;
        }
        // MariaDB executable comments: /*M! ... */
        return (marker == 'M' || marker == 'm')
                && index + 3 < sql.length()
                && sql.charAt(index + 3) == '!';
    }

    /**
     * @return whether the quote at {@code quoteIndex} directly follows a
     *         PostgreSQL escape-string prefix {@code E}/{@code e}
     */
    private static boolean isEscapeStringPrefix(String sql, int quoteIndex) {
        if (quoteIndex == 0) {
            return false;
        }
        char prefix = sql.charAt(quoteIndex - 1);
        if (prefix != 'E' && prefix != 'e') {
            return false;
        }
        return quoteIndex < 2 || !isWordPart(sql.charAt(quoteIndex - 2));
    }

    private static int skipLineComment(String sql, int index) {
        int cursor = index;
        while (cursor < sql.length()) {
            char current = sql.charAt(cursor);
            if (current == '\n' || current == '\r') {
                return cursor + 1;
            }
            cursor++;
        }
        return sql.length();
    }

    /**
     * Nested block comments (PostgreSQL): the comment ends when the nesting
     * depth returns to zero.
     */
    private static int skipNestedBlockComment(String sql, int index) {
        int depth = 1;
        int cursor = index;
        while (cursor < sql.length() && depth > 0) {
            char current = sql.charAt(cursor);
            char next = cursor + 1 < sql.length() ? sql.charAt(cursor + 1) : '\0';
            if (current == '/' && next == '*') {
                depth++;
                cursor += 2;
            } else if (current == '*' && next == '/') {
                depth--;
                cursor += 2;
            } else {
                cursor++;
            }
        }
        return cursor;
    }

    /**
     * Non-nesting block comments (MySQL, Hive, Spark, Impala): the comment ends
     * at the first {@code *}{@code /}.
     */
    private static int skipBlockComment(String sql, int index) {
        int end = sql.indexOf("*/", index);
        return end < 0 ? sql.length() : end + 2;
    }

    private static int skipSingleQuoted(String sql, int index, boolean backslashEscapes) {
        int cursor = index;
        while (cursor < sql.length()) {
            char current = sql.charAt(cursor);
            if (backslashEscapes && current == '\\' && cursor + 1 < sql.length()) {
                cursor += 2;
                continue;
            }
            if (current == '\'') {
                if (cursor + 1 < sql.length() && sql.charAt(cursor + 1) == '\'') {
                    cursor += 2;
                    continue;
                }
                return cursor + 1;
            }
            cursor++;
        }
        return sql.length();
    }

    private static int skipQuoted(String sql, int index, char closing, boolean backslashEscapes) {
        int cursor = index;
        while (cursor < sql.length()) {
            char current = sql.charAt(cursor);
            if (backslashEscapes && current == '\\' && cursor + 1 < sql.length()) {
                cursor += 2;
                continue;
            }
            if (current == closing) {
                if (cursor + 1 < sql.length() && sql.charAt(cursor + 1) == closing) {
                    cursor += 2;
                    continue;
                }
                return cursor + 1;
            }
            cursor++;
        }
        return sql.length();
    }

    /**
     * @return index after the dollar-quoted string, or {@code index} when the
     *         dollar sign does not start a valid dollar quote
     */
    private static int skipDollarQuoted(String sql, int index) {
        int cursor = index + 1;
        if (cursor < sql.length() && Character.isDigit(sql.charAt(cursor))) {
            return index;
        }
        while (cursor < sql.length()) {
            char current = sql.charAt(cursor);
            if (current == '$') {
                String tag = sql.substring(index, cursor + 1);
                int end = sql.indexOf(tag, cursor + 1);
                return end < 0 ? sql.length() : end + tag.length();
            }
            if (!(Character.isLetterOrDigit(current) || current == '_')) {
                return index;
            }
            cursor++;
        }
        return index;
    }

    private static boolean isWordStart(char character) {
        return Character.isLetter(character) || character == '_';
    }

    /**
     * Raw string literals (Spark) start with an {@code r}/{@code R} directly
     * followed by the quote and end at the first quote of that kind: backslashes
     * are ordinary characters. Lexing them with the regular backslash-escape
     * rules could hide a second statement, so the guard rejects them instead.
     */
    private static boolean isRawStringPrefix(String word, String sql, int nextIndex) {
        if (!("r".equals(word) || "R".equals(word)) || nextIndex >= sql.length()) {
            return false;
        }
        char next = sql.charAt(nextIndex);
        return next == '\'' || next == '"';
    }

    private static boolean isWordPart(char character) {
        return Character.isLetterOrDigit(character) || character == '_' || character == '$';
    }

    private enum TokenType {
        WORD,
        SEMICOLON,
        LPAREN
    }

    private record Token(TokenType type, String text) {
    }
}
