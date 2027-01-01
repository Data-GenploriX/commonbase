package io.github.datagenplorix.commonbase.governance.connector;

import java.util.List;

/**
 * Unified SPI for reading metadata from a governance data source. Connectors
 * are read-only and must never execute DDL or DML on the source.
 */
public interface MetadataConnector {

    /**
     * @return stable source type code, for example {@code POSTGRESQL}
     */
    String sourceType();

    /**
     * @return human readable source type label for the API
     */
    String label();

    MetadataCapabilities capabilities();

    /**
     * @return allowed JDBC URL prefix for this connector, including {@code ://}
     */
    String jdbcUrlPrefix();

    /**
     * @return whether the JDBC URL is syntactically valid for this connector
     */
    boolean supportsJdbcUrl(String jdbcUrl);

    ConnectionTestResult testConnection(ConnectorConfig config);

    /**
     * @return non-system schemas (PostgreSQL) or databases (MySQL)
     */
    List<String> listSchemas(ConnectorConfig config);

    /**
     * @return tables, views, columns, keys, indexes and comments of the schema
     */
    SchemaMetadata readMetadata(ConnectorConfig config, String schema);
}
