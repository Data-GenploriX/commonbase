package io.github.datagenplorix.commonbase.governance.connector;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared dialect behaviour for the Hive-family JDBC metadata connectors (Hive,
 * Spark Thrift Server and Impala).
 *
 * <p>All three engines expose databases as JDBC schemas and speak the
 * HiveServer2/Thrift metadata protocol. Capabilities are deliberately limited
 * to what the shared JDBC connector can really read: {@code SCHEMAS},
 * {@code TABLES}, {@code VIEWS}, {@code COLUMNS} and {@code COMMENTS}.
 * Table and column comments are read from the {@code REMARKS} columns of
 * {@code DatabaseMetaData.getTables}/{@code getColumns}; the empty maps
 * returned below make {@link AbstractJdbcMetadataConnector} use those values
 * without issuing provider-specific SQL. Whether a comment string is present
 * depends on the server and driver version (some older Hive/Impala drivers
 * leave {@code REMARKS} empty); this is a data-availability limitation, not a
 * silently fabricated value. Primary keys and indexes are not enforced by
 * these engines, so those capabilities are deliberately not advertised and
 * the reads return {@code null}/empty instead of fabricating key metadata.
 *
 * <p>Timeouts: these drivers do not share a portable
 * {@code connectTimeout}/{@code socketTimeout} URL convention (Hive and
 * Impala use driver-specific semicolon properties), so
 * {@link #applyTimeoutDefaults(String)} leaves the URL untouched. Connection
 * establishment is still bounded by {@code DriverManager.setLoginTimeout}
 * (10 seconds, see {@link #connectTimeoutSeconds()}) inside
 * {@link AbstractJdbcMetadataConnector#open(ConnectorConfig)}, and the
 * {@code SHOW DATABASES} schema probe sets a 30 second query timeout (see
 * {@link #queryTimeoutSeconds()}) through {@code Statement.setQueryTimeout}.
 * The JDBC {@code DatabaseMetaData.getTables/getColumns} calls used for the
 * bulk metadata read have no query-timeout hook in the JDBC API; their
 * duration is bound only by the driver's own socket timeout, and the
 * {@code getSchemas} fallback is likewise not covered by a statement timeout.
 * This residual limitation is documented instead of being hidden behind URL
 * parameters that the deployed driver might reject.
 */
abstract class AbstractBigDataDialect implements JdbcDialect {

    /**
     * Advertises only the capabilities that are actually read through the
     * shared JDBC connector. Primary keys and indexes are intentionally absent.
     */
    @Override
    public MetadataCapabilities capabilities() {
        return new MetadataCapabilities(List.of(
                MetadataCapabilities.SCHEMAS,
                MetadataCapabilities.TABLES,
                MetadataCapabilities.VIEWS,
                MetadataCapabilities.COLUMNS,
                MetadataCapabilities.COMMENTS));
    }

    @Override
    public String validationQuery() {
        return "select 1";
    }

    /**
     * HiveServer2 can map JDBC {@code TABLE}/{@code VIEW} filters to metastore
     * types differently depending on {@code hive.server2.table.type.mapping}.
     * Returning {@code null} asks the driver for every relation type;
     * {@link AbstractJdbcMetadataConnector} classifies a relation as a view
     * when its type contains {@code VIEW}.
     */
    @Override
    public String[] tableTypes() {
        return null;
    }

    /**
     * The Hive/Spark/Impala drivers do not share a portable
     * {@code connectTimeout}/{@code socketTimeout} URL convention (Hive and
     * Impala use driver-specific semicolon properties). The URL is therefore
     * left untouched; connection time is bounded by
     * {@link #connectTimeoutSeconds()} through {@code DriverManager}'s login
     * timeout and the {@code SHOW DATABASES} probe uses {@code Statement}
     * {@code setQueryTimeout}. See the class Javadoc for the
     * {@code DatabaseMetaData} timeout limitation.
     */
    @Override
    public String applyTimeoutDefaults(String jdbcUrl) {
        return jdbcUrl;
    }

    @Override
    public int connectTimeoutSeconds() {
        return 10;
    }

    @Override
    public String catalogFor(String schema) {
        return null;
    }

    @Override
    public String schemaPatternFor(String schema) {
        return schema;
    }

    @Override
    public List<String> listSchemas(Connection connection) throws SQLException {
        List<String> schemas;
        try {
            schemas = showDatabases(connection);
        } catch (SQLException showFailure) {
            // Some driver versions do not implement the SHOW DATABASES
            // statement path; fall back to the JDBC metadata call, which the
            // Hive/Spark/Impala drivers implement through the same HS2
            // metadata operation.
            schemas = new ArrayList<>();
            try (ResultSet resultSet = connection.getMetaData().getSchemas()) {
                while (resultSet.next()) {
                    String schema = resultSet.getString(1);
                    if (schema != null && !schema.isBlank()) {
                        schemas.add(schema);
                    }
                }
            } catch (SQLException metadataFailure) {
                metadataFailure.addSuppressed(showFailure);
                throw metadataFailure;
            }
        }
        schemas.sort(String::compareTo);
        return schemas;
    }

    private List<String> showDatabases(Connection connection) throws SQLException {
        List<String> schemas = new ArrayList<>();
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(queryTimeoutSeconds());
            try (ResultSet resultSet = statement.executeQuery("show databases")) {
                while (resultSet.next()) {
                    String schema = resultSet.getString(1);
                    if (schema != null && !schema.isBlank()) {
                        schemas.add(schema);
                    }
                }
            }
        }
        return schemas;
    }

    @Override
    public Map<String, String> readTableComments(Connection connection, String schema) throws SQLException {
        return Map.of();
    }

    @Override
    public Map<String, String> readColumnComments(Connection connection, String schema) throws SQLException {
        return Map.of();
    }

    @Override
    public IndexMetadata readPrimaryKey(Connection connection, String schema, String table) throws SQLException {
        // Hive, Spark Thrift Server and Impala do not expose primary keys
        // through JDBC metadata; never invent key metadata.
        return null;
    }

    @Override
    public List<IndexMetadata> readIndexes(Connection connection, String schema, String table) throws SQLException {
        // Hive, Spark Thrift Server and Impala do not expose indexes through
        // JDBC metadata; never invent index metadata.
        return List.of();
    }

    @Override
    public String normalizeType(int jdbcType, String typeName, int columnSize, int decimalDigits) {
        String raw = typeName == null ? "" : typeName.trim().toLowerCase(Locale.ROOT);
        if (raw.isEmpty()) {
            return "UNKNOWN";
        }
        int openParen = raw.indexOf('(');
        if (openParen > 0) {
            // Spark and Impala drivers may already include parameters in
            // TYPE_NAME (for example "decimal(10,2)" or "varchar(32)").
            String base = raw.substring(0, openParen).trim();
            String parameters = raw.substring(openParen).replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
            return switch (base) {
                case "decimal", "numeric" -> "DECIMAL" + parameters;
                case "varchar" -> "VARCHAR" + parameters;
                case "char" -> "CHAR" + parameters;
                default -> raw.toUpperCase(Locale.ROOT);
            };
        }
        return switch (raw) {
            case "tinyint" -> "TINYINT";
            case "smallint" -> "SMALLINT";
            case "int", "integer" -> "INT";
            case "bigint" -> "BIGINT";
            case "boolean", "bool" -> "BOOLEAN";
            case "float" -> "FLOAT";
            case "double", "double precision" -> "DOUBLE";
            case "decimal", "numeric" -> withPrecision("DECIMAL", columnSize, decimalDigits);
            case "string" -> "STRING";
            case "varchar" -> withLength("VARCHAR", columnSize);
            case "char" -> withLength("CHAR", columnSize);
            case "binary" -> "BINARY";
            case "date" -> "DATE";
            case "timestamp" -> "TIMESTAMP";
            case "timestamp_ntz" -> "TIMESTAMP_NTZ";
            case "timestamp with local time zone" -> "TIMESTAMP WITH LOCAL TIME ZONE";
            case "interval" -> "INTERVAL";
            case "interval_year_month" -> "INTERVAL_YEAR_MONTH";
            case "interval_day_time" -> "INTERVAL_DAY_TIME";
            case "interval year to month" -> "INTERVAL YEAR TO MONTH";
            case "interval day to second" -> "INTERVAL DAY TO SECOND";
            case "array" -> "ARRAY";
            case "map" -> "MAP";
            case "struct" -> "STRUCT";
            case "uniontype", "union" -> "UNIONTYPE";
            case "void" -> "VOID";
            default -> raw.toUpperCase(Locale.ROOT);
        };
    }

    private static String withLength(String base, int length) {
        return length > 0 ? base + "(" + length + ")" : base;
    }

    private static String withPrecision(String base, int precision, int scale) {
        if (precision <= 0) {
            return base;
        }
        return scale > 0 ? base + "(" + precision + "," + scale + ")" : base + "(" + precision + ")";
    }
}
