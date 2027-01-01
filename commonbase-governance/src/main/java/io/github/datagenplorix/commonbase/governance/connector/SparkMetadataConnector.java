package io.github.datagenplorix.commonbase.governance.connector;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Component;

/**
 * Spark Thrift Server metadata connector backed by {@link SparkDialect}. It
 * talks JDBC to a Spark Thrift Server through the Hive JDBC driver, which is
 * provided by the deployment environment and is not a build dependency.
 *
 * <p>Spark 2.4's Thrift Server accepts the Hive JDBC session protocol (with a
 * compatible Hive 1.2.x client) but returns empty results for
 * {@code DatabaseMetaData.getTables}/{@code getColumns}; Spark 3.x implements
 * those JDBC metadata calls. When the JDBC path yields no tables (or a table
 * without columns), this connector falls back to the Spark SQL metadata
 * statements: {@code SHOW TABLES IN <schema>} for relations,
 * {@code DESCRIBE TABLE <schema>.<table>} for columns/comments and
 * {@code DESCRIBE FORMATTED <schema>.<table>} for relation type and table
 * comment. The fallback never fabricates primary keys or indexes (the Spark
 * dialect does not advertise them).</p>
 */
@Component
public class SparkMetadataConnector extends AbstractJdbcMetadataConnector {

    private final SparkDialect dialect = new SparkDialect();

    @Override
    protected JdbcDialect dialect() {
        return dialect;
    }

    @Override
    public SchemaMetadata readMetadata(ConnectorConfig config, String schema) {
        SchemaMetadata jdbcMetadata = super.readMetadata(config, schema);
        if (!requiresSqlFallback(jdbcMetadata)) {
            return jdbcMetadata;
        }
        try (Connection connection = open(config)) {
            return readSparkSqlMetadata(connection, schema);
        } catch (SQLException exception) {
            throw new MetadataConnectorException(
                    "failed to read Spark SQL metadata for schema '" + schema + "': "
                            + sanitize(exception.getMessage(), config.password()),
                    exception);
        }
    }

    /**
     * Spark 2.4 returns empty JDBC metadata for tables and columns; Spark 3.x
     * returns populated JDBC metadata and keeps the normal path.
     */
    static boolean requiresSqlFallback(SchemaMetadata metadata) {
        if (metadata == null || metadata.tables().isEmpty()) {
            return true;
        }
        return metadata.tables().stream().anyMatch(table -> table.columns().isEmpty());
    }

    /**
     * Reads Spark metadata through SQL. Package-private for deterministic
     * unit tests with mocked JDBC objects.
     */
    SchemaMetadata readSparkSqlMetadata(Connection connection, String schema) throws SQLException {
        List<String> tableNames = new ArrayList<>();
        String showTables = "SHOW TABLES IN " + quoteIdentifier(schema);
        try (Statement statement = connection.createStatement();
                ResultSet tables = statement.executeQuery(showTables)) {
            int columnCount = tables.getMetaData().getColumnCount();
            while (tables.next()) {
                String tableName = tables.getString(2);
                if (tableName == null || tableName.isBlank()) {
                    continue;
                }
                if (columnCount >= 3) {
                    try {
                        if (tables.getBoolean(3)) {
                            // Session-scoped temporary views/tables are not
                            // persistent catalog assets and must not be synced.
                            continue;
                        }
                    } catch (SQLException ignored) {
                        // Older drivers may not expose the isTemporary column.
                    }
                }
                tableNames.add(tableName);
            }
        }
        tableNames.sort(String::compareTo);

        List<TableMetadata> tables = new ArrayList<>();
        for (String tableName : tableNames) {
            List<ColumnMetadata> columns = readSparkColumns(connection, schema, tableName);
            SparkTableDetails details = readSparkTableDetails(connection, schema, tableName);
            tables.add(new TableMetadata(
                    tableName, details.type(), details.comment(), columns, List.of()));
        }
        return new SchemaMetadata(schema, tables);
    }

    private List<ColumnMetadata> readSparkColumns(Connection connection, String schema, String tableName)
            throws SQLException {
        List<ColumnMetadata> columns = new ArrayList<>();
        String describe = "DESCRIBE TABLE " + qualifiedName(schema, tableName);
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(describe)) {
            int ordinal = 1;
            while (resultSet.next()) {
                String columnName = resultSet.getString(1);
                if (columnName == null || columnName.isBlank()) {
                    continue;
                }
                String trimmedName = columnName.trim();
                if (trimmedName.startsWith("#")) {
                    // "# Partition Information" and everything after it
                    // describes partition columns, not the table schema.
                    break;
                }
                String dataType = resultSet.getString(2);
                String comment = resultSet.getString(3);
                columns.add(new ColumnMetadata(
                        trimmedName,
                        ordinal++,
                        dialect.normalizeType(0, dataType, 0, 0),
                        null,
                        null,
                        comment));
            }
        }
        return columns;
    }

    private SparkTableDetails readSparkTableDetails(Connection connection, String schema, String tableName) {
        String type = TableMetadata.TABLE;
        String comment = null;
        String describe = "DESCRIBE FORMATTED " + qualifiedName(schema, tableName);
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(describe)) {
            boolean detailed = false;
            while (resultSet.next()) {
                String key = resultSet.getString(1);
                if (key == null) {
                    continue;
                }
                String trimmedKey = key.trim();
                if (!detailed) {
                    if (trimmedKey.startsWith("#")) {
                        detailed = true;
                    }
                    continue;
                }
                if (trimmedKey.isEmpty()) {
                    continue;
                }
                String value = resultSet.getString(2);
                if (trimmedKey.equalsIgnoreCase("Type") && value != null) {
                    type = value.toUpperCase(Locale.ROOT).contains("VIEW")
                            ? TableMetadata.VIEW
                            : TableMetadata.TABLE;
                } else if (trimmedKey.equalsIgnoreCase("Comment") && comment == null) {
                    comment = value;
                }
            }
        } catch (SQLException ignored) {
            // Relation type/comment are best-effort; columns stay usable even
            // when a server/driver does not implement DESCRIBE FORMATTED.
        }
        return new SparkTableDetails(type, comment);
    }

    private static String qualifiedName(String schema, String tableName) {
        return quoteIdentifier(schema) + "." + quoteIdentifier(tableName);
    }

    private static String quoteIdentifier(String identifier) {
        return "`" + identifier.replace("`", "``") + "`";
    }

    private record SparkTableDetails(String type, String comment) {
    }
}
