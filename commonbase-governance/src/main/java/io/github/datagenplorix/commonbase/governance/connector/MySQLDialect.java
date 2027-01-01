package io.github.datagenplorix.commonbase.governance.connector;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MySQL dialect: databases are treated as schemas through the JDBC catalog,
 * comments come from {@code information_schema}, keys/indexes from
 * {@code information_schema.statistics}.
 */
public class MySQLDialect implements JdbcDialect {

    public static final String SOURCE_TYPE = "MYSQL";

    @Override
    public String sourceType() {
        return SOURCE_TYPE;
    }

    @Override
    public String label() {
        return "MySQL";
    }

    @Override
    public MetadataCapabilities capabilities() {
        return MetadataCapabilities.jdbcStandard();
    }

    @Override
    public String jdbcUrlPrefix() {
        return "jdbc:mysql://";
    }

    @Override
    public String validationQuery() {
        return "select 1";
    }

    @Override
    public String[] tableTypes() {
        return new String[] {"TABLE", "VIEW"};
    }

    @Override
    public String applyTimeoutDefaults(String jdbcUrl) {
        // MySQL Connector/J timeouts are expressed in milliseconds. The type
        // fidelity flags keep TINYINT(1) numeric (Connector/J would otherwise
        // report it as BIT/Boolean) and YEAR numeric instead of a SQL date, so
        // metadata mapping and cross-database copies see the real column type.
        return JdbcUrlPolicy.appendDefaults(
                jdbcUrl,
                "connectTimeout", "10000",
                "socketTimeout", "30000",
                "tinyInt1isBit", "false",
                "yearIsDateType", "false");
    }

    @Override
    public int connectTimeoutSeconds() {
        return 10;
    }

    @Override
    public boolean isSystemSchema(String schema) {
        if (schema == null || schema.isBlank()) {
            return true;
        }
        String lower = schema.toLowerCase(Locale.ROOT);
        return lower.equals("information_schema")
                || lower.equals("mysql")
                || lower.equals("performance_schema")
                || lower.equals("sys");
    }

    @Override
    public String catalogFor(String schema) {
        return schema;
    }

    @Override
    public String schemaPatternFor(String schema) {
        return null;
    }

    @Override
    public String normalizeType(int jdbcType, String typeName, int columnSize, int decimalDigits) {
        String raw = typeName == null ? "" : typeName.trim().toLowerCase(Locale.ROOT);
        if (raw.contains("unsigned") || raw.contains("zerofill")) {
            // Keep the unsigned marker visible so mapType() can reject it with an
            // explicit message instead of treating it as a different type.
            return raw.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        }
        return switch (raw) {
            case "tinyint" -> "TINYINT";
            case "smallint" -> "SMALLINT";
            case "mediumint" -> "MEDIUMINT";
            case "int", "integer" -> "INT";
            case "bigint" -> "BIGINT";
            case "float" -> "FLOAT";
            case "double" -> "DOUBLE";
            case "decimal", "numeric" -> withPrecision("DECIMAL", columnSize, decimalDigits);
            // BIT(n) is a bit-field type: preserve the width, never assume 1 bit.
            case "bit" -> withLength("BIT", columnSize);
            case "year" -> "YEAR";
            case "char" -> withLength("CHAR", columnSize);
            case "varchar" -> withLength("VARCHAR", columnSize);
            case "binary" -> withLength("BINARY", columnSize);
            case "varbinary" -> withLength("VARBINARY", columnSize);
            case "tinytext" -> "TINYTEXT";
            case "text" -> "TEXT";
            case "mediumtext" -> "MEDIUMTEXT";
            case "longtext" -> "LONGTEXT";
            case "tinyblob" -> "TINYBLOB";
            case "blob" -> "BLOB";
            case "mediumblob" -> "MEDIUMBLOB";
            case "longblob" -> "LONGBLOB";
            case "date" -> "DATE";
            case "time" -> "TIME";
            case "datetime" -> "DATETIME";
            case "timestamp" -> "TIMESTAMP";
            case "json" -> "JSON";
            case "enum", "set" -> raw.toUpperCase(Locale.ROOT);
            default -> raw.isEmpty() ? "UNKNOWN" : raw.toUpperCase(Locale.ROOT);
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

    @Override
    public List<String> listSchemas(Connection connection) throws SQLException {
        List<String> schemas = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "select schema_name from information_schema.schemata order by schema_name")) {
            statement.setQueryTimeout(queryTimeoutSeconds());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    schemas.add(resultSet.getString(1));
                }
            }
        }
        return schemas;
    }

    @Override
    public Map<String, String> readTableComments(Connection connection, String schema) throws SQLException {
        Map<String, String> comments = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "select table_name, table_comment from information_schema.tables "
                        + "where table_schema = ? and table_type in ('BASE TABLE', 'VIEW')")) {
            statement.setString(1, schema);
            statement.setQueryTimeout(queryTimeoutSeconds());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    comments.put(resultSet.getString("table_name"), resultSet.getString("table_comment"));
                }
            }
        }
        return comments;
    }

    @Override
    public Map<String, String> readColumnComments(Connection connection, String schema) throws SQLException {
        Map<String, String> comments = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "select table_name, column_name, column_comment from information_schema.columns "
                        + "where table_schema = ?")) {
            statement.setString(1, schema);
            statement.setQueryTimeout(queryTimeoutSeconds());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    comments.put(
                            resultSet.getString("table_name") + "\u0000" + resultSet.getString("column_name"),
                            resultSet.getString("column_comment"));
                }
            }
        }
        return comments;
    }

    @Override
    public IndexMetadata readPrimaryKey(Connection connection, String schema, String table) throws SQLException {
        String sql = "select column_name from information_schema.statistics "
                + "where table_schema = ? and table_name = ? and index_name = 'PRIMARY' "
                + "order by seq_in_index";
        List<String> columns = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, schema);
            statement.setString(2, table);
            statement.setQueryTimeout(queryTimeoutSeconds());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    columns.add(resultSet.getString("column_name"));
                }
            }
        }
        return columns.isEmpty() ? null : new IndexMetadata("PRIMARY", true, true, columns);
    }

    @Override
    public List<IndexMetadata> readIndexes(Connection connection, String schema, String table) throws SQLException {
        String sql = "select index_name, non_unique, column_name from information_schema.statistics "
                + "where table_schema = ? and table_name = ? and index_name <> 'PRIMARY' "
                + "order by index_name, seq_in_index";
        Map<String, IndexMetadata> indexes = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, schema);
            statement.setString(2, table);
            statement.setQueryTimeout(queryTimeoutSeconds());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String name = resultSet.getString("index_name");
                    boolean unique = resultSet.getInt("non_unique") == 0;
                    IndexMetadata existing = indexes.get(name);
                    if (existing == null) {
                        List<String> columns = new ArrayList<>();
                        columns.add(resultSet.getString("column_name"));
                        indexes.put(name, new IndexMetadata(name, false, unique, columns));
                    } else {
                        List<String> columns = new ArrayList<>(existing.columnNames());
                        columns.add(resultSet.getString("column_name"));
                        indexes.put(name, new IndexMetadata(name, false, unique, columns));
                    }
                }
            }
        }
        return new ArrayList<>(indexes.values());
    }
}
