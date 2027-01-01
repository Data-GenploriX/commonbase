package io.github.datagenplorix.commonbase.governance.connector;

import java.util.Locale;

/**
 * Impala dialect: databases are JDBC schemas and the JDBC URL uses the
 * {@code jdbc:impala://} scheme. Impala does not enforce primary keys or
 * indexes on tables, so those capabilities are not advertised.
 */
public class ImpalaDialect extends AbstractBigDataDialect {

    public static final String SOURCE_TYPE = "IMPALA";

    @Override
    public String sourceType() {
        return SOURCE_TYPE;
    }

    @Override
    public String label() {
        return "Impala";
    }

    @Override
    public String jdbcUrlPrefix() {
        return "jdbc:impala://";
    }

    @Override
    public boolean isSystemSchema(String schema) {
        if (schema == null || schema.isBlank()) {
            return true;
        }
        String lower = schema.toLowerCase(Locale.ROOT);
        return lower.equals("information_schema") || lower.equals("_impala_builtins");
    }
}
