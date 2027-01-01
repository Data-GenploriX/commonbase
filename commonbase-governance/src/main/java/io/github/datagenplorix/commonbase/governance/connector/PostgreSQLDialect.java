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
 * PostgreSQL dialect: schemas are real namespaces, comments live in
 * {@code pg_description}, keys/indexes in {@code pg_index}.
 */
public class PostgreSQLDialect implements JdbcDialect {

    public static final String SOURCE_TYPE = "POSTGRESQL";

    @Override
    public String sourceType() {
        return SOURCE_TYPE;
    }

    @Override
    public String label() {
        return "PostgreSQL";
    }

    @Override
    public MetadataCapabilities capabilities() {
        return MetadataCapabilities.jdbcStandard();
    }

    @Override
    public String jdbcUrlPrefix() {
        return "jdbc:postgresql://";
    }

    @Override
    public String validationQuery() {
        return "select 1";
    }

    @Override
    public String[] tableTypes() {
        // pgjdbc reports partitioned tables / materialized views with these
        // provider-specific TABLE_TYPE values; plain {"TABLE","VIEW"} silently
        // drops them even though the comment/key queries include relkind p/m.
        return new String[] {"TABLE", "PARTITIONED TABLE", "VIEW", "MATERIALIZED VIEW"};
    }

    @Override
    public String applyTimeoutDefaults(String jdbcUrl) {
        // PostgreSQL JDBC timeouts are expressed in seconds.
        return JdbcUrlPolicy.appendDefaults(
                jdbcUrl, "connectTimeout", "10", "socketTimeout", "30");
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
        return lower.equals("information_schema") || lower.startsWith("pg_");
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
    public String normalizeType(int jdbcType, String typeName, int columnSize, int decimalDigits) {
        String raw = typeName == null ? "" : typeName.trim().toLowerCase(Locale.ROOT);
        return switch (raw) {
            case "int2", "smallint", "smallserial", "serial2" -> "SMALLINT";
            case "int4", "integer", "int", "serial", "serial4" -> "INTEGER";
            case "int8", "bigint", "bigserial", "serial8" -> "BIGINT";
            case "float4", "real" -> "REAL";
            case "float8", "double precision" -> "DOUBLE PRECISION";
            case "bool", "boolean" -> "BOOLEAN";
            case "varchar", "character varying" -> withLength("VARCHAR", columnSize);
            case "bpchar", "char", "character" -> withLength("CHAR", columnSize);
            case "numeric", "decimal" -> withPrecision("NUMERIC", columnSize, decimalDigits);
            case "timestamptz", "timestamp with time zone" -> "TIMESTAMP WITH TIME ZONE";
            case "timestamp", "timestamp without time zone" -> "TIMESTAMP";
            case "timetz", "time with time zone" -> "TIME WITH TIME ZONE";
            case "time", "time without time zone" -> "TIME";
            case "text" -> "TEXT";
            case "date" -> "DATE";
            case "uuid" -> "UUID";
            case "json" -> "JSON";
            case "jsonb" -> "JSONB";
            case "bit" -> withLength("BIT", columnSize);
            case "varbit", "bit varying" -> withLength("VARBIT", columnSize);
            case "bytea" -> "BYTEA";
            case "inet" -> "INET";
            case "cidr" -> "CIDR";
            case "xml" -> "XML";
            case "interval" -> "INTERVAL";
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
                "select nspname from pg_namespace order by nspname")) {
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
                "select c.relname as table_name, obj_description(c.oid, 'pg_class') as comment "
                        + "from pg_class c join pg_namespace n on n.oid = c.relnamespace "
                        + "where n.nspname = ? and c.relkind in ('r', 'p', 'v', 'm', 'f') "
                        + "order by c.relname")) {
            statement.setString(1, schema);
            statement.setQueryTimeout(queryTimeoutSeconds());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    comments.put(resultSet.getString("table_name"), resultSet.getString("comment"));
                }
            }
        }
        return comments;
    }

    @Override
    public Map<String, String> readColumnComments(Connection connection, String schema) throws SQLException {
        Map<String, String> comments = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "select c.relname as table_name, a.attname as column_name, "
                        + "col_description(c.oid, a.attnum) as comment "
                        + "from pg_class c join pg_namespace n on n.oid = c.relnamespace "
                        + "join pg_attribute a on a.attrelid = c.oid "
                        + "and a.attnum > 0 and not a.attisdropped "
                        + "where n.nspname = ? and c.relkind in ('r', 'p', 'v', 'm', 'f')")) {
            statement.setString(1, schema);
            statement.setQueryTimeout(queryTimeoutSeconds());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    comments.put(
                            resultSet.getString("table_name") + "\u0000" + resultSet.getString("column_name"),
                            resultSet.getString("comment"));
                }
            }
        }
        return comments;
    }

    @Override
    public IndexMetadata readPrimaryKey(Connection connection, String schema, String table) throws SQLException {
        String sql = "select a.attname as column_name "
                + "from pg_index i "
                + "join pg_class t on t.oid = i.indrelid "
                + "join pg_namespace n on n.oid = t.relnamespace "
                + "join pg_class ic on ic.oid = i.indexrelid "
                + "cross join lateral unnest(i.indkey) with ordinality as k(attnum, ord) "
                + "join pg_attribute a on a.attrelid = t.oid and a.attnum = k.attnum "
                + "where i.indisprimary and n.nspname = ? and t.relname = ? "
                + "order by k.ord";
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
        // V5 documents gov_asset_index.name as "PRIMARY" for primary keys.
        return columns.isEmpty() ? null : new IndexMetadata("PRIMARY", true, true, columns);
    }

    @Override
    public List<IndexMetadata> readIndexes(Connection connection, String schema, String table) throws SQLException {
        String sql = "select ic.relname as index_name, i.indisunique as is_unique, a.attname as column_name "
                + "from pg_index i "
                + "join pg_class t on t.oid = i.indrelid "
                + "join pg_namespace n on n.oid = t.relnamespace "
                + "join pg_class ic on ic.oid = i.indexrelid "
                + "cross join lateral unnest(i.indkey) with ordinality as k(attnum, ord) "
                + "join pg_attribute a on a.attrelid = t.oid and a.attnum = k.attnum "
                + "where not i.indisprimary and n.nspname = ? and t.relname = ? "
                + "order by ic.relname, k.ord";
        Map<String, IndexMetadata> indexes = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, schema);
            statement.setString(2, table);
            statement.setQueryTimeout(queryTimeoutSeconds());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String name = resultSet.getString("index_name");
                    boolean unique = resultSet.getBoolean("is_unique");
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
