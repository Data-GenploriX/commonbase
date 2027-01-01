package io.github.datagenplorix.commonbase.governance.wide;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Read-only SQL guard for the SQL fragments that Phase 7 embeds into
 * server-generated statements: wide-table {@code definition_sql} (materialized
 * with {@code CREATE TABLE ... AS SELECT * FROM (<sql>) ...}) and logical-model
 * {@code definition_sql} (wrapped as a subquery by the analytics dataset
 * query builder).
 *
 * <p>The guard lexes the SQL with the target dialect's rules and only accepts a
 * single {@code SELECT}/{@code WITH} statement:</p>
 * <ul>
 *   <li>data-modifying / schema-changing keywords are rejected wherever they
 *       appear outside string literals, quoted identifiers and comments;</li>
 *   <li>{@code SELECT ... INTO} is rejected (the {@code INTO} keyword is
 *       forbidden);</li>
 *   <li>executable comments ({@code /*!...*}{@code /}, {@code /*M!...*}{@code /})
 *       are rejected;</li>
 *   <li>a semicolon is only accepted as the very last non-whitespace character
 *       of the input (and is removed from the returned SQL), so the fragment can
 *       be wrapped into a subquery without turning into a second statement or a
 *       broken statement;</li>
 *   <li>unterminated string literals, quoted identifiers and block comments
 *       are rejected instead of being silently truncated;</li>
 *   <li>MySQL is validated under both backslash-escape lexing modes because the
 *       server may run with {@code NO_BACKSLASH_ESCAPES}.</li>
 * </ul>
 *
 * <p><strong>Trusted modeling capability.</strong> Wide-table
 * {@code definition_sql} and logical-model {@code definition_sql} are
 * configured by trusted users holding {@code governance:model:create/update}.
 * This guard keeps such SQL read-only and single-statement (defense in depth
 * against accidental writes and injection through the wrapper), but it is not
 * a sandbox for untrusted end users: the modeling permission itself is the
 * trust boundary, and the physical source columns declared in the field
 * lineage must be complete for column data policies to apply.</p>
 */
public final class ReadOnlyQueryGuard {

    private static final Set<String> FORBIDDEN_KEYWORDS = Set.of(
            // DML
            "INSERT", "UPDATE", "DELETE", "MERGE", "REPLACE", "UPSERT", "TRUNCATE",
            // DDL and privilege changes
            "CREATE", "ALTER", "DROP", "RENAME", "GRANT", "REVOKE",
            // other write-capable or administrative statements
            "COPY", "INTO", "CALL", "DO", "LOAD", "LOAD_FILE", "ATTACH", "DETACH", "PRAGMA",
            "VACUUM", "REINDEX", "CLUSTER", "REFRESH", "EXPORT", "IMPORT", "BULK",
            "SHUTDOWN", "KILL", "HANDLER");

    /** Forbidden keywords that are also ordinary scalar function names. */
    private static final Set<String> FUNCTION_CAPABLE_KEYWORDS = Set.of("INSERT", "REPLACE", "TRUNCATE");

    private ReadOnlyQueryGuard() {
    }

    /**
     * Validates the SQL as a single read-only query and returns it without a
     * trailing semicolon, ready to be wrapped in a subquery.
     *
     * @param sql         SQL text
     * @param sourceType  target data source type ({@code POSTGRESQL} or {@code MYSQL})
     * @param maxLength   maximum accepted SQL length
     * @return normalized SQL without the optional trailing semicolon
     * @throws BadRequestException when the SQL is not a single read-only query
     */
    public static String requireReadOnlySelect(String sql, String sourceType, int maxLength) {
        String dialect = normalizeDialect(sourceType);
        if (sql == null || sql.isBlank()) {
            throw new BadRequestException("definitionSql must not be blank");
        }
        if (sql.length() > maxLength) {
            throw new BadRequestException(
                    "definitionSql must be at most " + maxLength + " characters");
        }
        if ("MYSQL".equals(dialect)) {
            validateOnce(sql, dialect, true);
            validateOnce(sql, dialect, false);
        } else {
            validateOnce(sql, dialect, false);
        }
        return normalize(sql);
    }

    private static String normalizeDialect(String sourceType) {
        if (sourceType == null || sourceType.isBlank()) {
            throw new BadRequestException("data source type is required for SQL validation");
        }
        String normalized = sourceType.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "POSTGRESQL", "MYSQL" -> normalized;
            default -> throw new BadRequestException(
                    "unsupported data source type for read-only SQL: " + sourceType);
        };
    }

    private static String normalize(String sql) {
        String trimmed = sql.trim();
        if (trimmed.endsWith(";")) {
            return trimmed.substring(0, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    private static void validateOnce(String sql, String dialect, boolean backslashEscapes) {
        List<Token> tokens = tokenize(sql, dialect, backslashEscapes);
        if (tokens.isEmpty()) {
            throw new BadRequestException("definitionSql must not be blank");
        }
        Token first = tokens.get(0);
        if (first.type() != TokenType.WORD) {
            throw new BadRequestException("definitionSql must start with SELECT or WITH");
        }
        String firstKeyword = first.text().toUpperCase(Locale.ROOT);
        if (!"SELECT".equals(firstKeyword) && !"WITH".equals(firstKeyword)) {
            throw new BadRequestException(
                    "definitionSql must be a read-only SELECT or WITH query; found: " + safeKeyword(firstKeyword));
        }
        boolean hasContent = false;
        boolean semicolonSeen = false;
        for (int index = 0; index < tokens.size(); index++) {
            Token token = tokens.get(index);
            if (semicolonSeen) {
                throw new BadRequestException(
                        "definitionSql must be a single query without embedded semicolons");
            }
            if (token.type() == TokenType.SEMICOLON) {
                if (index != tokens.size() - 1) {
                    throw new BadRequestException(
                            "definitionSql must be a single query without embedded semicolons");
                }
                String after = sql.substring(token.start() + 1);
                if (!after.isBlank()) {
                    throw new BadRequestException(
                            "definitionSql must be a single query without embedded semicolons");
                }
                semicolonSeen = true;
                continue;
            }
            hasContent = true;
            if (token.type() != TokenType.WORD) {
                continue;
            }
            String upper = token.text().toUpperCase(Locale.ROOT);
            if (FORBIDDEN_KEYWORDS.contains(upper)) {
                Token next = index + 1 < tokens.size() ? tokens.get(index + 1) : null;
                if (FUNCTION_CAPABLE_KEYWORDS.contains(upper)
                        && next != null && next.type() == TokenType.LPAREN) {
                    continue;
                }
                throw new BadRequestException(
                        "definitionSql contains a forbidden keyword: " + safeKeyword(upper));
            }
        }
        if (!hasContent) {
            throw new BadRequestException("definitionSql must not be blank");
        }
    }

    private static String safeKeyword(String keyword) {
        String cleaned = keyword.replaceAll("[^A-Za-z0-9_$]", "");
        return cleaned.length() <= 32 ? cleaned : cleaned.substring(0, 32);
    }

    private static List<Token> tokenize(String sql, String dialect, boolean backslashEscapes) {
        boolean postgresql = "POSTGRESQL".equals(dialect);
        boolean mysql = "MYSQL".equals(dialect);
        boolean nestedBlockComments = postgresql;
        boolean dollarQuotedStrings = postgresql;
        boolean hashLineComments = mysql;
        boolean dashCommentRequiresWhitespace = mysql;
        boolean backtickIdentifiers = mysql;
        boolean escapeStringPrefix = postgresql;

        List<Token> tokens = new ArrayList<>();
        int length = sql.length();
        int index = 0;
        while (index < length) {
            char current = sql.charAt(index);
            if (Character.isWhitespace(current)) {
                index++;
                continue;
            }
            if (current == '-' && index + 1 < length && sql.charAt(index + 1) == '-') {
                if (dashCommentRequiresWhitespace && !isCommentWhitespace(sql, index + 2)) {
                    index += 2;
                    continue;
                }
                index = skipLineComment(sql, index + 2);
                continue;
            }
            if (current == '#' && hashLineComments) {
                index = skipLineComment(sql, index + 1);
                continue;
            }
            if (current == '/' && index + 1 < length && sql.charAt(index + 1) == '*') {
                if (isExecutableComment(sql, index)) {
                    throw new BadRequestException("executable comments are not allowed in definitionSql");
                }
                index = nestedBlockComments
                        ? skipNestedBlockComment(sql, index + 2)
                        : skipBlockComment(sql, index + 2);
                continue;
            }
            if (current == '\'') {
                boolean escapes = backslashEscapes
                        || (escapeStringPrefix && isEscapeStringPrefix(sql, index));
                index = skipSingleQuoted(sql, index + 1, escapes);
                continue;
            }
            if (current == '"') {
                index = skipQuoted(sql, index + 1, '"', backslashEscapes);
                continue;
            }
            if (current == '`' && backtickIdentifiers) {
                index = skipQuoted(sql, index + 1, '`', false);
                continue;
            }
            if (current == '$' && dollarQuotedStrings) {
                int next = skipDollarQuoted(sql, index);
                if (next > index) {
                    index = next;
                    continue;
                }
            }
            if (current == ';') {
                tokens.add(new Token(TokenType.SEMICOLON, ";", index));
                index++;
                continue;
            }
            if (current == '(') {
                tokens.add(new Token(TokenType.LPAREN, "(", index));
                index++;
                continue;
            }
            if (isWordStart(current)) {
                int start = index;
                index++;
                while (index < length && isWordPart(sql.charAt(index))) {
                    index++;
                }
                tokens.add(new Token(TokenType.WORD, sql.substring(start, index), start));
                continue;
            }
            index++;
        }
        return tokens;
    }

    private static boolean isCommentWhitespace(String sql, int from) {
        if (from >= sql.length()) {
            return true;
        }
        return sql.charAt(from) <= ' ';
    }

    private static boolean isExecutableComment(String sql, int index) {
        if (index + 2 >= sql.length()) {
            return false;
        }
        char marker = sql.charAt(index + 2);
        if (marker == '!') {
            return true;
        }
        return (marker == 'M' || marker == 'm')
                && index + 3 < sql.length()
                && sql.charAt(index + 3) == '!';
    }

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

    private static int skipNestedBlockComment(String sql, int index) {
        int depth = 1;
        int cursor = index;
        while (cursor < sql.length()) {
            char current = sql.charAt(cursor);
            char next = cursor + 1 < sql.length() ? sql.charAt(cursor + 1) : '\0';
            if (current == '/' && next == '*') {
                depth++;
                cursor += 2;
            } else if (current == '*' && next == '/') {
                depth--;
                cursor += 2;
                if (depth == 0) {
                    return cursor;
                }
            } else {
                cursor++;
            }
        }
        throw new BadRequestException("unterminated block comment in definitionSql");
    }

    private static int skipBlockComment(String sql, int index) {
        int end = sql.indexOf("*/", index);
        if (end < 0) {
            throw new BadRequestException("unterminated block comment in definitionSql");
        }
        return end + 2;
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
        throw new BadRequestException("unterminated string literal in definitionSql");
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
        throw new BadRequestException("unterminated quoted identifier in definitionSql");
    }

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
                if (end < 0) {
                    throw new BadRequestException("unterminated dollar-quoted string in definitionSql");
                }
                return end + tag.length();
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

    private static boolean isWordPart(char character) {
        return Character.isLetterOrDigit(character) || character == '_' || character == '$';
    }

    private enum TokenType {
        WORD,
        SEMICOLON,
        LPAREN
    }

    private record Token(TokenType type, String text, int start) {
    }
}
