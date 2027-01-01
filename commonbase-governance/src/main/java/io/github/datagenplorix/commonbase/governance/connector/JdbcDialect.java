package io.github.datagenplorix.commonbase.governance.connector;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * Database-specific behaviour of the JDBC metadata connectors: system schema
 * filtering, {@code schema} vs {@code catalog} semantics, identifier casing,
 * comment reading, primary key/index queries and type name normalization.
 */
public interface JdbcDialect {

    String sourceType();

    String label();

    MetadataCapabilities capabilities();

    /**
     * @return allowed JDBC URL prefix, including the trailing {@code ://}
     */
    String jdbcUrlPrefix();

    String validationQuery();

    /**
     * @return table type names passed to {@code DatabaseMetaData.getTables},
     *         or {@code null} to let the driver return every relation type
     */
    String[] tableTypes();

    /**
     * @return JDBC URL with connection/socket timeout defaults appended when
     *         the URL does not already specify them
     */
    String applyTimeoutDefaults(String jdbcUrl);

    /**
     * @return connect timeout in seconds used for the driver login timeout
     */
    int connectTimeoutSeconds();

    /**
     * @return per-statement query timeout in seconds
     */
    default int queryTimeoutSeconds() {
        return 30;
    }

    boolean isSystemSchema(String schema);

    /**
     * @return JDBC catalog value for {@code DatabaseMetaData} lookups
     */
    String catalogFor(String schema);

    /**
     * @return JDBC schema pattern value for {@code DatabaseMetaData} lookups
     */
    String schemaPatternFor(String schema);

    /**
     * Normalizes a JDBC type name into the canonical type stored on
     * {@code gov_column.data_type}.
     */
    String normalizeType(int jdbcType, String typeName, int columnSize, int decimalDigits);

    List<String> listSchemas(Connection connection) throws SQLException;

    /**
     * @return map of table/view name to source comment for the schema
     */
    Map<String, String> readTableComments(Connection connection, String schema) throws SQLException;

    /**
     * @return map of {@code table + "\u0000" + column} to source comment
     */
    Map<String, String> readColumnComments(Connection connection, String schema) throws SQLException;

    /**
     * @return primary key metadata or {@code null} when the relation has none
     */
    IndexMetadata readPrimaryKey(Connection connection, String schema, String table) throws SQLException;

    /**
     * @return non-primary-key index metadata ordered by index name
     */
    List<IndexMetadata> readIndexes(Connection connection, String schema, String table) throws SQLException;
}
