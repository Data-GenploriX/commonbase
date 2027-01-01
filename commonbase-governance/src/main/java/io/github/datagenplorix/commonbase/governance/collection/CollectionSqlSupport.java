package io.github.datagenplorix.commonbase.governance.collection;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure SQL helpers for collection copy jobs: identifier quoting, canonical
 * type mapping and compatibility checks, SELECT/INSERT/DELETE statements and
 * CREATE TABLE DDL including table/column comments. Kept free of database
 * access so the PostgreSQL/MySQL SQL shapes can be unit tested.
 */
public final class CollectionSqlSupport {

    public static final String POSTGRESQL = "POSTGRESQL";
    public static final String MYSQL = "MYSQL";

    private static final int MAX_COMMENT_LENGTH = 1024;
    private static final int PG_IDENTIFIER_BYTES = 63;
    private static final int MYSQL_IDENTIFIER_CHARS = 64;

    private CollectionSqlSupport() {
    }

    /**
     * One source column to be created on the target. {@code canonicalSourceType}
     * is the type stored on {@code gov_column.data_type}.
     */
    public record ColumnSpec(String name, String canonicalSourceType, String comment) {
    }

    public static boolean isSupportedType(String sourceType) {
        return POSTGRESQL.equals(sourceType) || MYSQL.equals(sourceType);
    }

    public static void requireSupportedType(String sourceType, String role) {
        if (!isSupportedType(sourceType)) {
            throw new IllegalArgumentException(
                    role + " data source type is not supported (PostgreSQL/MySQL): " + sourceType);
        }
    }

    public static boolean identifierTooLong(String sourceType, String identifier) {
        if (identifier == null) {
            return false;
        }
        if (POSTGRESQL.equals(sourceType)) {
            return identifier.getBytes(StandardCharsets.UTF_8).length > PG_IDENTIFIER_BYTES;
        }
        if (MYSQL.equals(sourceType)) {
            return identifier.length() > MYSQL_IDENTIFIER_CHARS;
        }
        return false;
    }

    public static String quote(String sourceType, String identifier) {
        if (identifier == null || identifier.isBlank()) {
            throw new IllegalArgumentException("identifier must not be blank");
        }
        if (POSTGRESQL.equals(sourceType)) {
            return '"' + identifier.replace("\"", "\"\"") + '"';
        }
        if (MYSQL.equals(sourceType)) {
            return '`' + identifier.replace("`", "``") + '`';
        }
        throw new IllegalArgumentException("unsupported data source type: " + sourceType);
    }

    public static String qualifiedTable(String sourceType, String schema, String table) {
        return quote(sourceType, schema) + "." + quote(sourceType, table);
    }

    public static String selectSql(
            String sourceType, String schema, String table, List<String> columns) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("at least one column is required");
        }
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(quote(sourceType, columns.get(i)));
        }
        sql.append(" FROM ").append(qualifiedTable(sourceType, schema, table));
        return sql.toString();
    }

    public static String insertSql(
            String sourceType, String schema, String table, List<String> columns) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("at least one column is required");
        }
        StringBuilder sql = new StringBuilder("INSERT INTO ")
                .append(qualifiedTable(sourceType, schema, table))
                .append(" (");
        StringBuilder placeholders = new StringBuilder();
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
                placeholders.append(", ");
            }
            sql.append(quote(sourceType, columns.get(i)));
            placeholders.append('?');
        }
        sql.append(") VALUES (").append(placeholders).append(')');
        return sql.toString();
    }

    public static String deleteAllSql(String sourceType, String schema, String table) {
        return "DELETE FROM " + qualifiedTable(sourceType, schema, table);
    }

    /**
     * @return the DDL statements needed to create the target table with
     *         non-blank table and column comments. PostgreSQL uses separate
     *         {@code COMMENT ON} statements; MySQL uses inline comments.
     */
    public static List<String> createTableStatements(
            String targetType,
            String schema,
            String table,
            List<ColumnSpec> columns,
            String tableComment) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("at least one column is required");
        }
        String qualified = qualifiedTable(targetType, schema, table);
        String comment = comment(tableComment, "collection table " + table);
        List<String> statements = new ArrayList<>();
        if (POSTGRESQL.equals(targetType)) {
            StringBuilder create = new StringBuilder("CREATE TABLE ").append(qualified).append(" (");
            for (int i = 0; i < columns.size(); i++) {
                ColumnSpec column = columns.get(i);
                if (i > 0) {
                    create.append(", ");
                }
                create.append(quote(targetType, column.name()))
                        .append(' ')
                        .append(mapType(targetType, column.canonicalSourceType()));
            }
            create.append(')');
            statements.add(create.toString());
            statements.add("COMMENT ON TABLE " + qualified + " IS " + stringLiteral(targetType, comment));
            for (ColumnSpec column : columns) {
                statements.add("COMMENT ON COLUMN " + qualified + "."
                        + quote(targetType, column.name())
                        + " IS "
                        + stringLiteral(targetType, comment(column.comment(), "column " + column.name())));
            }
            return statements;
        }
        if (MYSQL.equals(targetType)) {
            StringBuilder create = new StringBuilder("CREATE TABLE ").append(qualified).append(" (");
            for (int i = 0; i < columns.size(); i++) {
                ColumnSpec column = columns.get(i);
                if (i > 0) {
                    create.append(", ");
                }
                create.append(quote(targetType, column.name()))
                        .append(' ')
                        .append(mapType(targetType, column.canonicalSourceType()))
                        .append(" COMMENT ")
                        .append(stringLiteral(targetType, comment(column.comment(), "column " + column.name())));
            }
            create.append(") ENGINE=InnoDB COMMENT=").append(stringLiteral(targetType, comment));
            statements.add(create.toString());
            return statements;
        }
        throw new IllegalArgumentException("unsupported target data source type: " + targetType);
    }

    /**
     * Maps a canonical {@code gov_column.data_type} of the source dialect to a
     * type usable in the target dialect.
     */
    public static String mapType(String targetType, String sourceType) {
        if (sourceType == null || sourceType.isBlank()) {
            throw new IllegalArgumentException("column type is missing");
        }
        if (sourceType.toUpperCase(Locale.ROOT).contains("UNSIGNED")) {
            throw new IllegalArgumentException(
                    "unsigned integer type is not supported for " + targetType + " target: " + sourceType
                            + "; cast the source column to a signed type or expose it through a view");
        }
        String base = baseOf(sourceType);
        String args = argsOf(sourceType);
        String withArgs = args.isEmpty() ? "" : "(" + args + ")";
        if (POSTGRESQL.equals(targetType)) {
            return switch (base) {
                case "TINYINT", "SMALLINT", "SMALLSERIAL" -> "SMALLINT";
                case "MEDIUMINT", "INT", "INTEGER", "SERIAL", "INT4" -> "INTEGER";
                case "BIGINT", "BIGSERIAL", "INT8" -> "BIGINT";
                case "FLOAT", "REAL", "FLOAT4" -> "REAL";
                case "DOUBLE", "DOUBLE PRECISION", "FLOAT8" -> "DOUBLE PRECISION";
                case "DECIMAL", "NUMERIC" -> "NUMERIC" + withArgs;
                case "BOOLEAN", "BOOL" -> "BOOLEAN";
                // Only a one-bit value is a boolean. Wider BIT(n) values cannot be
                // inserted into BOOLEAN without losing bits, so reject them clearly
                // instead of silently narrowing the column.
                case "BIT" -> bitWidth(sourceType, args) <= 1
                        ? "BOOLEAN"
                        : unsupportedType("BIT(" + args + ") cannot be mapped to a PostgreSQL target"
                                + " without losing bit width", sourceType);
                case "CHAR", "CHARACTER", "BPCHAR" -> "CHAR" + withArgs;
                case "VARCHAR", "CHARACTER VARYING" -> "VARCHAR" + withArgs;
                case "TINYTEXT", "TEXT", "MEDIUMTEXT", "LONGTEXT" -> "TEXT";
                case "TINYBLOB", "BLOB", "MEDIUMBLOB", "LONGBLOB", "BINARY", "VARBINARY", "BYTEA" -> "BYTEA";
                case "DATE" -> "DATE";
                case "DATETIME", "TIMESTAMP", "TIMESTAMP WITHOUT TIME ZONE" -> "TIMESTAMP";
                case "TIMESTAMP WITH TIME ZONE", "TIMESTAMPTZ" -> "TIMESTAMP WITH TIME ZONE";
                case "TIME", "TIME WITHOUT TIME ZONE" -> "TIME";
                case "TIME WITH TIME ZONE", "TIMETZ" -> "TIME WITH TIME ZONE";
                case "JSON" -> "JSON";
                case "JSONB" -> "JSONB";
                case "UUID" -> "UUID";
                case "YEAR" -> "SMALLINT";
                case "ENUM", "SET" -> "TEXT";
                case "INET", "CIDR", "XML", "INTERVAL" -> base;
                default -> throw new IllegalArgumentException(
                        "unsupported column type for PostgreSQL target: " + sourceType);
            };
        }
        if (MYSQL.equals(targetType)) {
            return switch (base) {
                case "TINYINT", "MEDIUMINT", "SMALLINT", "SMALLSERIAL" -> base;
                case "INT", "INTEGER", "SERIAL", "INT4" -> "INT";
                case "BIGINT", "BIGSERIAL", "INT8" -> "BIGINT";
                case "FLOAT", "REAL", "FLOAT4" -> "FLOAT";
                case "DOUBLE", "DOUBLE PRECISION", "FLOAT8" -> "DOUBLE";
                case "DECIMAL", "NUMERIC" -> "DECIMAL" + withArgs;
                case "BOOLEAN", "BOOL" -> "TINYINT(1)";
                case "CHAR", "CHARACTER", "BPCHAR" -> "CHAR" + withArgs;
                case "VARCHAR", "CHARACTER VARYING" -> "VARCHAR" + withArgs;
                // PostgreSQL TEXT is unbounded and the canonical TEXT type is
                // shared with MySQL TEXT; map it to LONGTEXT (MySQL TEXT is only
                // 64 KiB). Existing TEXT targets remain compatible in
                // typeCompatible() so previously created tables keep working.
                case "TEXT" -> "LONGTEXT";
                case "TINYTEXT", "MEDIUMTEXT", "LONGTEXT" -> base;
                case "BINARY" -> "BINARY" + withArgs;
                case "VARBINARY" -> "VARBINARY" + withArgs;
                case "BYTEA" -> "LONGBLOB";
                case "TINYBLOB", "BLOB", "MEDIUMBLOB", "LONGBLOB" -> base;
                case "DATE" -> "DATE";
                case "DATETIME", "TIMESTAMP", "TIMESTAMP WITHOUT TIME ZONE" -> "DATETIME";
                // MySQL has no time-zone-aware temporal types. Mapping these to
                // DATETIME/TIME silently drops the offset or converts through the
                // session time zone, so refuse with explicit guidance instead.
                case "TIMESTAMP WITH TIME ZONE", "TIMESTAMPTZ" -> unsupportedType(
                        "TIMESTAMP WITH TIME ZONE cannot be mapped to a MySQL target without losing"
                                + " the time zone; cast/convert it to TIMESTAMP WITHOUT TIME ZONE in the"
                                + " source or use a PostgreSQL target",
                        sourceType);
                case "TIME WITH TIME ZONE", "TIMETZ" -> unsupportedType(
                        "TIME WITH TIME ZONE cannot be mapped to a MySQL target without losing"
                                + " the time zone; cast/convert it to TIME WITHOUT TIME ZONE in the"
                                + " source or use a PostgreSQL target",
                        sourceType);
                case "TIME", "TIME WITHOUT TIME ZONE" -> "TIME";
                case "JSON", "JSONB" -> "JSON";
                case "UUID" -> "VARCHAR(36)";
                case "YEAR" -> "YEAR";
                // Preserve the bit width for MySQL targets (BIT is a bit-field
                // type there); only default to BIT(1) when no width is known.
                case "BIT" -> "BIT(" + bitWidth(sourceType, args) + ")";
                case "ENUM", "SET" -> "VARCHAR(255)";
                case "INET", "CIDR", "XML", "INTERVAL" -> "TEXT";
                default -> throw new IllegalArgumentException(
                        "unsupported column type for MySQL target: " + sourceType);
            };
        }
        throw new IllegalArgumentException("unsupported target data source type: " + targetType);
    }

    /**
     * Checks that an existing target column type can receive the mapped source
     * type without silently truncating values. Both arguments are canonical
     * types of the target dialect.
     */
    public static boolean typeCompatible(String expectedType, String actualType) {
        if (expectedType == null || actualType == null) {
            return false;
        }
        String expectedBase = baseOf(expectedType);
        String actualBase = baseOf(actualType);
        // Legacy compatibility: targets created before M10c mapped TEXT to MySQL
        // TEXT. They are still accepted for the wider LONGTEXT expectation;
        // smaller target types are never accepted for an unbounded source TEXT.
        if ("LONGTEXT".equals(expectedBase) && "TEXT".equals(actualBase)) {
            return true;
        }
        if (!expectedBase.equals(actualBase)) {
            return false;
        }
        String expectedArgs = argsOf(expectedType);
        String actualArgs = argsOf(actualType);
        if (expectedArgs.isEmpty() || actualArgs.isEmpty()) {
            return true;
        }
        if (expectedBase.equals("BIT")) {
            long expectedBits = firstLong(expectedArgs);
            long actualBits = firstLong(actualArgs);
            return expectedBits < 0 || actualBits < 0 || actualBits >= expectedBits;
        }
        if (expectedBase.equals("VARCHAR") || expectedBase.equals("CHAR")
                || expectedBase.equals("BINARY") || expectedBase.equals("VARBINARY")) {
            long expectedLength = firstLong(expectedArgs);
            long actualLength = firstLong(actualArgs);
            return expectedLength < 0 || actualLength < 0 || actualLength >= expectedLength;
        }
        if (expectedBase.equals("NUMERIC") || expectedBase.equals("DECIMAL")) {
            long expectedPrecision = firstLong(expectedArgs);
            long expectedScale = secondLong(expectedArgs, 0);
            long actualPrecision = firstLong(actualArgs);
            long actualScale = secondLong(actualArgs, 0);
            if (expectedPrecision < 0 || actualPrecision < 0) {
                return true;
            }
            long expectedIntegerDigits = expectedPrecision - expectedScale;
            long actualIntegerDigits = actualPrecision - actualScale;
            return actualScale >= expectedScale && actualIntegerDigits >= expectedIntegerDigits;
        }
        return true;
    }

    private static int bitWidth(String sourceType, String args) {
        if (args.isEmpty()) {
            // PostgreSQL BIT and MySQL BIT both default to one bit.
            return 1;
        }
        long bits = firstLong(args);
        if (bits <= 0 || bits > 64) {
            throw new IllegalArgumentException("unsupported BIT width for " + sourceType + ": " + args);
        }
        return (int) bits;
    }

    private static String unsupportedType(String message, String sourceType) {
        throw new IllegalArgumentException(message + ": " + sourceType);
    }

    static String baseOf(String type) {
        String upper = type.trim().toUpperCase(Locale.ROOT);
        int index = upper.indexOf('(');
        String base = index >= 0 ? upper.substring(0, index) : upper;
        return base.replaceAll("\\s+", " ").trim();
    }

    static String argsOf(String type) {
        int open = type.indexOf('(');
        int close = type.lastIndexOf(')');
        if (open < 0 || close <= open) {
            return "";
        }
        return type.substring(open + 1, close).replace(" ", "");
    }

    private static long firstLong(String args) {
        int comma = args.indexOf(',');
        String first = comma >= 0 ? args.substring(0, comma) : args;
        try {
            return Long.parseLong(first.trim());
        } catch (NumberFormatException exception) {
            return -1L;
        }
    }

    private static long secondLong(String args, long fallback) {
        int comma = args.indexOf(',');
        if (comma < 0) {
            return fallback;
        }
        try {
            return Long.parseLong(args.substring(comma + 1).trim());
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    private static String comment(String raw, String fallback) {
        String value = raw == null || raw.isBlank() ? fallback : raw.trim();
        return value.length() <= MAX_COMMENT_LENGTH ? value : value.substring(0, MAX_COMMENT_LENGTH);
    }

    /**
     * Quotes a table/column comment as a SQL string literal for the target
     * dialect. PostgreSQL (default {@code standard_conforming_strings=on}) only
     * doubles single quotes and keeps backslashes literal. MySQL treats
     * backslash as a string escape character by default, so backslashes are
     * escaped first and single quotes are then doubled: a comment such as
     * {@code x\'); DROP TABLE victim; -- } cannot terminate the literal. The
     * doubled-quote form is also safe when {@code NO_BACKSLASH_ESCAPES} is set.
     */
    private static String stringLiteral(String targetType, String value) {
        if (MYSQL.equals(targetType)) {
            return "'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
        }
        return "'" + value.replace("'", "''") + "'";
    }
}
