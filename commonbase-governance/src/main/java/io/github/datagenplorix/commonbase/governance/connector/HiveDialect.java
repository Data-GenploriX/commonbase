package io.github.datagenplorix.commonbase.governance.connector;

import java.util.Locale;

/**
 * Hive dialect: HiveServer2 databases are JDBC schemas and the JDBC URL uses
 * the {@code jdbc:hive2://} scheme. Hive does not expose reliable primary key
 * or index metadata through JDBC, so those capabilities are not advertised.
 */
public class HiveDialect extends AbstractBigDataDialect {

    public static final String SOURCE_TYPE = "HIVE";

    @Override
    public String sourceType() {
        return SOURCE_TYPE;
    }

    @Override
    public String label() {
        return "Hive";
    }

    @Override
    public String jdbcUrlPrefix() {
        return "jdbc:hive2://";
    }

    @Override
    public boolean isSystemSchema(String schema) {
        if (schema == null || schema.isBlank()) {
            return true;
        }
        String lower = schema.toLowerCase(Locale.ROOT);
        return lower.equals("information_schema") || lower.equals("sys");
    }
}
