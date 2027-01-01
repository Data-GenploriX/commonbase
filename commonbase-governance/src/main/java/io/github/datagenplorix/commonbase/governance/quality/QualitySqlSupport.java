package io.github.datagenplorix.commonbase.governance.quality;

/**
 * Identifier quoting for the system-run quality aggregate SQL. The quality
 * executor is read-only and only generates COUNT/aggregate queries against
 * active physical columns of PostgreSQL/MySQL sources.
 */
final class QualitySqlSupport {

    static final String POSTGRESQL = "POSTGRESQL";
    static final String MYSQL = "MYSQL";

    private QualitySqlSupport() {
    }

    static boolean isSupportedType(String sourceType) {
        return POSTGRESQL.equals(sourceType) || MYSQL.equals(sourceType);
    }

    static String quote(String sourceType, String identifier) {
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

    static String qualifiedTable(String sourceType, String schema, String table) {
        return quote(sourceType, schema) + "." + quote(sourceType, table);
    }
}
