package io.github.datagenplorix.commonbase.engine.sql;

import java.util.List;

/**
 * Lexical rules of the SQL dialects supported by the query engine. The
 * read-only guard must parse each dialect the way the target server does,
 * otherwise a string/comment edge case could hide a second statement or a
 * data-modifying keyword from the validator. When a server version or setting
 * changes the lexical rules, the dialect is validated under every possible
 * mode and a statement is accepted only when it is read-only in all of them.
 *
 * <ul>
 *   <li>PostgreSQL: {@code ''} escapes a quote in ordinary strings (backslash is
 *       only an escape in {@code E'...'} escape strings), dollar-quoted strings
 *       ({@code $$...$$}, {@code $tag$...$tag$}) exist, block comments nest and
 *       {@code --} always starts a line comment.</li>
 *   <li>MySQL: backslash escapes in quoted strings (unless the server runs with
 *       {@code NO_BACKSLASH_ESCAPES}, so the validator checks both modes),
 *       {@code --} only starts a comment when followed by whitespace/control,
 *       {@code #} starts a line comment, block comments do not nest and
 *       executable comments ({@code /*!...*}{@code /}, {@code /*M!...*}{@code /})
 *       run SQL on the server.</li>
 *   <li>Spark: Spark 2 treats block comments as non-nesting while Spark 3+ and
 *       Spark 4 use ANSI nested block comments, so both comment modes are
 *       validated. Spark also supports raw string literals ({@code r'...'} /
 *       {@code R"..."}) that do not process backslashes; the guard rejects raw
 *       literals explicitly instead of mis-lexing them as ordinary strings.
 *       String literals are validated both with the default backslash escaping
 *       and with the legacy {@code spark.sql.parser.escapedStringLiterals=true}
 *       mode.</li>
 *   <li>Hive / Impala: backslash escapes in string literals, {@code --} and
 *       non-nesting {@code /* ... *}{@code /} comments, no dollar-quoted strings
 *       and no executable comments.</li>
 * </ul>
 */
public enum SqlDialect {

    POSTGRESQL(true, false, true, false, false, true),
    MYSQL(false, true, false, true, true, false),
    HIVE(false, true, false, false, false, false),
    SPARK(true, true, false, false, false, false),
    IMPALA(false, true, false, false, false, false);

    private final boolean nestedBlockComments;
    private final boolean backslashEscapes;
    private final boolean dollarQuotedStrings;
    private final boolean hashLineComments;
    private final boolean dashCommentRequiresWhitespace;
    private final boolean escapeStringPrefix;

    SqlDialect(
            boolean nestedBlockComments,
            boolean backslashEscapes,
            boolean dollarQuotedStrings,
            boolean hashLineComments,
            boolean dashCommentRequiresWhitespace,
            boolean escapeStringPrefix) {
        this.nestedBlockComments = nestedBlockComments;
        this.backslashEscapes = backslashEscapes;
        this.dollarQuotedStrings = dollarQuotedStrings;
        this.hashLineComments = hashLineComments;
        this.dashCommentRequiresWhitespace = dashCommentRequiresWhitespace;
        this.escapeStringPrefix = escapeStringPrefix;
    }

    /**
     * One lexical mode a target server may apply. The same SQL text can be
     * parsed differently when block comments nest or when backslashes escape
     * quotes; the validator must therefore accept a statement only when it is
     * read-only under every mode returned by {@link #lexingModes()}.
     *
     * @param nestedBlockComments whether {@code /* ... *}{@code /} comments nest
     * @param backslashEscapes    whether a backslash escapes quotes in ordinary
     *                            string literals
     */
    public record LexMode(boolean nestedBlockComments, boolean backslashEscapes) {
    }

    /**
     * @return whether block comments nest in the primary lexing mode
     *         (PostgreSQL, Spark 3+/4); Spark 2 is additionally validated in
     *         the non-nesting mode, see {@link #lexingModes()}
     */
    public boolean nestedBlockComments() {
        return nestedBlockComments;
    }

    /**
     * @return whether backslash escapes quotes in ordinary string literals in
     *         the primary lexing mode
     */
    public boolean backslashEscapes() {
        return backslashEscapes;
    }

    public boolean dollarQuotedStrings() {
        return dollarQuotedStrings;
    }

    public boolean hashLineComments() {
        return hashLineComments;
    }

    /**
     * @return whether {@code --} starts a comment only when followed by
     *         whitespace or a control character (MySQL)
     */
    public boolean dashCommentRequiresWhitespace() {
        return dashCommentRequiresWhitespace;
    }

    /**
     * @return whether {@code E'...'} / {@code e'...'} escape strings exist
     *         (PostgreSQL); backslash escapes quotes only in those strings
     */
    public boolean escapeStringPrefix() {
        return escapeStringPrefix;
    }

    /**
     * @return every lexical mode the target server may apply to the SQL
     *         guard's dialect; a statement must be read-only in all of them
     */
    public List<LexMode> lexingModes() {
        return switch (this) {
            case MYSQL -> List.of(
                    new LexMode(false, true),
                    new LexMode(false, false));
            // Spark 2: non-nesting block comments. Spark 3+/4: ANSI nested
            // block comments. Both accept the legacy escapedStringLiterals
            // setting, so every combination must be safe.
            case SPARK -> List.of(
                    new LexMode(true, true),
                    new LexMode(true, false),
                    new LexMode(false, true),
                    new LexMode(false, false));
            default -> List.of(new LexMode(nestedBlockComments, backslashEscapes));
        };
    }

    /**
     * @return whether the dialect must be validated under both the
     *         backslash-escape and {@code NO_BACKSLASH_ESCAPES} /
     *         {@code escapedStringLiterals=true} lexing modes (MySQL servers
     *         may run with either setting, Spark supports the legacy
     *         {@code spark.sql.parser.escapedStringLiterals} mode)
     */
    public boolean validatesBothBackslashModes() {
        return this == MYSQL || this == SPARK;
    }

    /**
     * @return whether the dialect must be validated under both the nested and
     *         the non-nesting block-comment modes (Spark 2 versus Spark 3+/4)
     */
    public boolean validatesBothBlockCommentModes() {
        return this == SPARK;
    }

    /**
     * @return whether raw string literals ({@code r'...'} / {@code R"..."})
     *         exist in the dialect and are rejected explicitly by the guard
     *         because they end at the first quote of their kind regardless of
     *         backslashes
     */
    public boolean rejectsRawStringLiterals() {
        return this == SPARK;
    }

    /**
     * @return whether backslash escapes quotes in double-quoted tokens (MySQL,
     *         Hive, Spark, Impala); PostgreSQL double quotes are identifiers
     */
    public boolean backslashEscapesDoubleQuotes() {
        return backslashEscapes;
    }

    /**
     * @return whether backtick-quoted identifiers exist (MySQL, Hive, Spark,
     *         Impala); PostgreSQL treats a backtick as an operator character,
     *         so its content is scanned as SQL instead of being skipped
     */
    public boolean backtickIdentifiers() {
        return this != POSTGRESQL;
    }
}
