package io.github.datagenplorix.commonbase.governance.connector;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Shared JDBC implementation of the metadata SPI: connection handling,
 * {@link DatabaseMetaData} table/column reads, type mapping and comment
 * reading. {@link JdbcDialect} supplies the PostgreSQL/MySQL differences, so
 * future JDBC-based big data adapters can reuse this class instead of copying
 * the JDBC logic. No reflection or Hibernate-style entity sniffing is used.
 */
public abstract class AbstractJdbcMetadataConnector implements MetadataConnector {

    private static final int MAX_ERROR_MESSAGE = 500;

    protected abstract JdbcDialect dialect();

    @Override
    public String sourceType() {
        return dialect().sourceType();
    }

    @Override
    public String label() {
        return dialect().label();
    }

    @Override
    public MetadataCapabilities capabilities() {
        return dialect().capabilities();
    }

    @Override
    public String jdbcUrlPrefix() {
        return dialect().jdbcUrlPrefix();
    }

    @Override
    public boolean supportsJdbcUrl(String jdbcUrl) {
        return jdbcUrl != null
                && jdbcUrl.trim().startsWith(dialect().jdbcUrlPrefix());
    }

    @Override
    public ConnectionTestResult testConnection(ConnectorConfig config) {
        long startedAt = System.nanoTime();
        try (Connection connection = open(config)) {
            try (var statement = connection.createStatement()) {
                statement.setQueryTimeout(dialect().queryTimeoutSeconds());
                statement.execute(dialect().validationQuery());
            }
            long latency = (System.nanoTime() - startedAt) / 1_000_000L;
            return new ConnectionTestResult(true, "connection ok", latency);
        } catch (Exception exception) {
            long latency = (System.nanoTime() - startedAt) / 1_000_000L;
            return new ConnectionTestResult(false, sanitize(exception.getMessage(), config.password()), latency);
        }
    }

    @Override
    public List<String> listSchemas(ConnectorConfig config) {
        try (Connection connection = open(config)) {
            Set<String> schemas = new LinkedHashSet<>();
            for (String schema : dialect().listSchemas(connection)) {
                if (schema != null && !schema.isBlank() && !dialect().isSystemSchema(schema)) {
                    schemas.add(schema);
                }
            }
            return new ArrayList<>(schemas);
        } catch (SQLException exception) {
            throw new MetadataConnectorException(
                    "failed to list schemas: " + sanitize(exception.getMessage(), config.password()), exception);
        }
    }

    @Override
    public SchemaMetadata readMetadata(ConnectorConfig config, String schema) {
        if (schema == null || schema.isBlank()) {
            throw new MetadataConnectorException("schema must not be blank");
        }
        try (Connection connection = open(config)) {
            DatabaseMetaData metaData = connection.getMetaData();
            String catalog = dialect().catalogFor(schema);
            String schemaPattern = dialect().schemaPatternFor(schema);
            String escapedSchemaPattern = schemaPattern == null ? null : escapeSearch(metaData, schemaPattern);
            Map<String, String> tableComments = dialect().readTableComments(connection, schema);
            Map<String, String> columnComments = dialect().readColumnComments(connection, schema);

            List<TableRef> tableRefs = new ArrayList<>();
            try (ResultSet tables = metaData.getTables(
                    catalog, escapedSchemaPattern, "%", dialect().tableTypes())) {
                while (tables.next()) {
                    String tableName = tables.getString("TABLE_NAME");
                    if (tableName == null || tableName.isBlank()) {
                        continue;
                    }
                    String tableType = tables.getString("TABLE_TYPE");
                    boolean view = tableType != null && tableType.toUpperCase(Locale.ROOT).contains("VIEW");
                    tableRefs.add(new TableRef(
                            tableName,
                            view ? TableMetadata.VIEW : TableMetadata.TABLE,
                            tables.getString("REMARKS")));
                }
            }
            tableRefs.sort(Comparator.comparing(TableRef::name));

            List<TableMetadata> tables = new ArrayList<>();
            for (TableRef tableRef : tableRefs) {
                List<ColumnMetadata> columns = readColumns(
                        metaData, catalog, escapedSchemaPattern, tableRef.name(), columnComments);
                String tableComment = tableComments.containsKey(tableRef.name())
                        ? tableComments.get(tableRef.name())
                        : tableRef.remark();
                List<IndexMetadata> indexes = new ArrayList<>();
                IndexMetadata primaryKey = dialect().readPrimaryKey(connection, schema, tableRef.name());
                if (primaryKey != null) {
                    indexes.add(primaryKey);
                }
                List<IndexMetadata> nonPrimary = new ArrayList<>(
                        dialect().readIndexes(connection, schema, tableRef.name()));
                nonPrimary.sort(Comparator.comparing(IndexMetadata::name));
                indexes.addAll(nonPrimary);
                tables.add(new TableMetadata(
                        tableRef.name(), tableRef.type(), tableComment, columns, indexes));
            }
            return new SchemaMetadata(schema, tables);
        } catch (SQLException exception) {
            throw new MetadataConnectorException(
                    "failed to read metadata for schema '" + schema + "': "
                            + sanitize(exception.getMessage(), config.password()),
                    exception);
        }
    }

    private List<ColumnMetadata> readColumns(
            DatabaseMetaData metaData,
            String catalog,
            String schemaPattern,
            String tableName,
            Map<String, String> columnComments) throws SQLException {
        List<ColumnMetadata> columns = new ArrayList<>();
        try (ResultSet resultSet = metaData.getColumns(
                catalog, schemaPattern, escapeSearch(metaData, tableName), "%")) {
            while (resultSet.next()) {
                String columnName = resultSet.getString("COLUMN_NAME");
                if (columnName == null || columnName.isBlank()) {
                    continue;
                }
                String typeName = resultSet.getString("TYPE_NAME");
                int jdbcType = resultSet.getInt("DATA_TYPE");
                int columnSize = resultSet.getInt("COLUMN_SIZE");
                int decimalDigits = resultSet.getInt("DECIMAL_DIGITS");
                String dataType = dialect().normalizeType(jdbcType, typeName, columnSize, decimalDigits);
                int nullableFlag = resultSet.getInt("NULLABLE");
                Boolean nullable = nullableFlag != DatabaseMetaData.columnNoNulls;
                String defaultValue = resultSet.getString("COLUMN_DEF");
                String commentKey = tableName + "\u0000" + columnName;
                String comment = columnComments.containsKey(commentKey)
                        ? columnComments.get(commentKey)
                        : resultSet.getString("REMARKS");
                columns.add(new ColumnMetadata(
                        columnName,
                        resultSet.getInt("ORDINAL_POSITION"),
                        dataType,
                        nullable,
                        defaultValue,
                        comment));
            }
        }
        columns.sort(Comparator.comparingInt(ColumnMetadata::ordinalPosition)
                .thenComparing(ColumnMetadata::name));
        return columns;
    }

    protected Connection open(ConnectorConfig config) throws SQLException {
        if (config == null) {
            throw new MetadataConnectorException("connector config must not be null");
        }
        try {
            JdbcUrlPolicy.validate(config.jdbcUrl(), dialect().jdbcUrlPrefix());
        } catch (IllegalArgumentException exception) {
            throw new MetadataConnectorException(exception.getMessage(), exception);
        }
        int connectTimeout = dialect().connectTimeoutSeconds();
        int currentLoginTimeout = DriverManager.getLoginTimeout();
        if (connectTimeout > 0 && (currentLoginTimeout == 0 || currentLoginTimeout > connectTimeout)) {
            DriverManager.setLoginTimeout(connectTimeout);
        }
        Connection connection = DriverManager.getConnection(
                dialect().applyTimeoutDefaults(config.jdbcUrl()),
                config.username() == null ? "" : config.username(),
                config.password() == null ? "" : config.password());
        try {
            connection.setReadOnly(true);
        } catch (SQLException ignored) {
            // Read-only is advisory on some drivers; the connector only runs SELECTs.
        }
        return connection;
    }

    private static String escapeSearch(DatabaseMetaData metaData, String value) throws SQLException {
        String escape = metaData.getSearchStringEscape();
        if (escape == null || escape.isEmpty()) {
            return value;
        }
        StringBuilder escaped = new StringBuilder();
        for (char character : value.toCharArray()) {
            if (character == '_' || character == '%' || String.valueOf(character).equals(escape)) {
                escaped.append(escape);
            }
            escaped.append(character);
        }
        return escaped.toString();
    }

    static String sanitize(String message, String password) {
        String cleaned = message == null || message.isBlank() ? "unknown error" : message;
        if (password != null && !password.isEmpty()) {
            cleaned = cleaned.replace(password, "***");
        }
        cleaned = cleaned.replaceAll("(?i)(password|passwd|pwd)\\s*[=:]\\s*\\S+", "$1=***");
        cleaned = cleaned.replaceAll("[\\p{Cntrl}]+", " ").trim();
        return cleaned.length() <= MAX_ERROR_MESSAGE ? cleaned : cleaned.substring(0, MAX_ERROR_MESSAGE);
    }

    private record TableRef(String name, String type, String remark) {
    }
}
