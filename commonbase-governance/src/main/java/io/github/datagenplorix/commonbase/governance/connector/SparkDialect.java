package io.github.datagenplorix.commonbase.governance.connector;

import java.util.Locale;

/**
 * Spark Thrift Server dialect. Spark SQL is reached through the Hive JDBC
 * driver with a {@code jdbc:hive2://} URL, and databases are JDBC schemas.
 * Spark does not expose primary key or index metadata through this protocol,
 * so those capabilities are not advertised.
 */
public class SparkDialect extends AbstractBigDataDialect {

    public static final String SOURCE_TYPE = "SPARK";

    @Override
    public String sourceType() {
        return SOURCE_TYPE;
    }

    @Override
    public String label() {
        return "Spark";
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
        // global_temp holds Spark's global temporary views; it is not a
        // user-managed database and must not be offered for metadata sync.
        return lower.equals("information_schema") || lower.equals("global_temp");
    }
}
