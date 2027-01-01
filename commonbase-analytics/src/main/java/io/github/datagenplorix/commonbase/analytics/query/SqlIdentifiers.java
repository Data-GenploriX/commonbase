package io.github.datagenplorix.commonbase.analytics.query;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Dialect-aware identifier quoting for server-generated analytics SQL. Every
 * physical schema, table, view and column name and every dataset field alias
 * goes through this class; user supplied filter values never do.
 *
 * <ul>
 *   <li>PostgreSQL: double quotes.</li>
 *   <li>MySQL, Hive, Spark Thrift and Impala: backticks.</li>
 * </ul>
 */
public final class SqlIdentifiers {

    private SqlIdentifiers() {
    }

    public static String normalizeSourceType(String sourceType) {
        if (sourceType == null || sourceType.isBlank()) {
            throw new BadRequestException("data source type is required for SQL generation");
        }
        String normalized = sourceType.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "POSTGRESQL", "MYSQL", "HIVE", "SPARK", "IMPALA" -> normalized;
            default -> throw new BadRequestException(
                    "unsupported data source type for SQL generation: " + sourceType);
        };
    }

    public static String quote(String identifier, String sourceType) {
        if (identifier == null || identifier.isBlank()) {
            throw new IllegalArgumentException("identifier must not be blank");
        }
        String type = normalizeSourceType(sourceType);
        char quote = "POSTGRESQL".equals(type) ? '"' : '`';
        String escaped = identifier.replace(String.valueOf(quote), String.valueOf(quote) + quote);
        return quote + escaped + quote;
    }

    public static String qualifiedTable(String schemaName, String physicalName, String sourceType) {
        if (physicalName == null || physicalName.isBlank()) {
            throw new BadRequestException("base table or view name is missing");
        }
        String table = quote(physicalName, sourceType);
        if (schemaName == null || schemaName.isBlank()) {
            return table;
        }
        return quote(schemaName, sourceType) + "." + table;
    }
}
