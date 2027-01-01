package io.github.datagenplorix.commonbase.governance.wide;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.datagenplorix.commonbase.governance.identifiers.JdbcIdentifierRules;

/**
 * Read-only inspection of a wide-table target used by startup recovery.
 *
 * <p>Recovery must not blindly claim a target table because a build row says
 * {@code switch_state = PENDING}: the row may have crashed before the switch,
 * and another table may have appeared under the target name while the process
 * was down. This inspector reads the physical table name, table/column
 * comments and leftover temporary-table markers so the caller can decide
 * whether the table matches the one this wide table build would create.</p>
 */
final class WideTableTargetInspector {

    private WideTableTargetInspector() {
    }

    record TargetState(
            boolean tableExists,
            String actualSchema,
            String actualTable,
            String tableComment,
            Map<String, String> columnComments,
            boolean tempTablePresent,
            boolean swapTablePresent) {

        TargetState {
            columnComments = columnComments == null ? Map.of() : Map.copyOf(columnComments);
        }
    }

    /**
     * Opens a short-lived connection and inspects the target.
     *
     * @throws IllegalStateException with a self-generated summary (SQLState
     *         only) when the target cannot be inspected
     */
    static TargetState inspect(
            String targetType,
            String jdbcUrl,
            String username,
            String password,
            String schema,
            String table) {
        return inspect(targetType, jdbcUrl, username, password, schema, table, null);
    }

    /**
     * Timeout-aware inspection: connection connect/socket timeouts and every
     * catalog statement timeout are bounded (default 10s/30s/30s) and never
     * mutate global DriverManager state.
     */
    static TargetState inspect(
            String targetType,
            String jdbcUrl,
            String username,
            String password,
            String schema,
            String table,
            Integer timeoutSeconds) {
        String type = WideTableMaterializer.normalizeTargetType(targetType);
        int probeTimeout = WideTableMaterializer.probeTimeoutSeconds(timeoutSeconds);
        try (Connection connection = DriverManager.getConnection(
                jdbcUrl, WideTableMaterializer.connectionProperties(type, username, password, timeoutSeconds))) {
            if ("MYSQL".equals(type)) {
                return inspectMysql(connection, schema, table, probeTimeout);
            }
            return inspectPostgres(connection, schema, table, probeTimeout);
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    WideTableMaterializer.sqlStateSummary("failed to inspect wide-table target", exception));
        }
    }

    /**
     * @return whether the physical table looks exactly like the table the given
     *         wide-table build would have produced: same table comment, same
     *         column set (dialect-aware case) and same column comments. This
     *         is the evidence used to adopt a target after a crash between the
     *         switch and the build-row finalization; tables that do not match
     *         are never claimed.
     */
    static boolean matchesMaterializedTable(
            TargetState state,
            String targetType,
            String expectedTableComment,
            Map<String, String> expectedColumnComments) {
        if (state == null || !state.tableExists() || expectedTableComment == null) {
            return false;
        }
        if (!expectedTableComment.equals(state.tableComment())) {
            return false;
        }
        if (state.columnComments().size() != expectedColumnComments.size()) {
            return false;
        }
        String type = WideTableMaterializer.normalizeTargetType(targetType);
        for (Map.Entry<String, String> expected : expectedColumnComments.entrySet()) {
            String actualName = null;
            for (String candidate : state.columnComments().keySet()) {
                if (JdbcIdentifierRules.columnEquals(type, expected.getKey(), candidate)) {
                    actualName = candidate;
                    break;
                }
            }
            if (actualName == null
                    || !expected.getValue().equals(state.columnComments().get(actualName))) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------
    // PostgreSQL
    // ------------------------------------------------------------------

    private static TargetState inspectPostgres(
            Connection connection, String schema, String table, int queryTimeoutSeconds)
            throws SQLException {
        boolean exists = false;
        String tableComment = null;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT tc.oid, obj_description(tc.oid, 'pg_class') FROM pg_class tc"
                        + " JOIN pg_namespace tn ON tn.oid = tc.relnamespace"
                        + " WHERE tn.nspname = ? AND tc.relname = ?"
                        + " AND tc.relkind IN ('r', 'p', 'v', 'm', 'f')")) {
            statement.setQueryTimeout(Math.max(1, queryTimeoutSeconds));
            statement.setString(1, schema);
            statement.setString(2, table);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    exists = true;
                    tableComment = resultSet.getString(2);
                }
            }
        }
        Map<String, String> columns = new LinkedHashMap<>();
        if (exists) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT a.attname, col_description(tc.oid, a.attnum) FROM pg_class tc"
                            + " JOIN pg_namespace tn ON tn.oid = tc.relnamespace"
                            + " JOIN pg_attribute a ON a.attrelid = tc.oid"
                            + " AND a.attnum > 0 AND NOT a.attisdropped"
                            + " WHERE tn.nspname = ? AND tc.relname = ? ORDER BY a.attnum")) {
                statement.setQueryTimeout(Math.max(1, queryTimeoutSeconds));
                statement.setString(1, schema);
                statement.setString(2, table);
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        columns.put(resultSet.getString(1), resultSet.getString(2));
                    }
                }
            }
        }
        int temp = countLeftoverTables(connection, schema, "__cbwt_", false, queryTimeoutSeconds);
        int swap = countLeftoverTables(connection, schema, "__cbol_", false, queryTimeoutSeconds);
        return new TargetState(exists, schema, table, tableComment, columns, temp > 0, swap > 0);
    }

    // ------------------------------------------------------------------
    // MySQL
    // ------------------------------------------------------------------

    private static TargetState inspectMysql(
            Connection connection, String schema, String table, int queryTimeoutSeconds)
            throws SQLException {
        int lowerCaseTableNames =
                JdbcIdentifierRules.mysqlLowerCaseTableNames(connection, Math.max(1, queryTimeoutSeconds));
        boolean caseInsensitive = JdbcIdentifierRules.mysqlCaseInsensitiveTableNames(lowerCaseTableNames);
        String actualSchema = resolveMysqlSchema(connection, schema, caseInsensitive, queryTimeoutSeconds);
        if (actualSchema == null) {
            return new TargetState(false, schema, table, null, Map.of(), false, false);
        }
        boolean exists = false;
        String actualTable = table;
        String tableComment = null;
        String sql = caseInsensitive
                ? "SELECT table_name, table_comment FROM information_schema.tables"
                        + " WHERE LOWER(table_schema) = LOWER(?) AND LOWER(table_name) = LOWER(?)"
                : "SELECT table_name, table_comment FROM information_schema.tables"
                        + " WHERE table_schema = ? AND table_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(Math.max(1, queryTimeoutSeconds));
            statement.setString(1, actualSchema);
            statement.setString(2, table);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    exists = true;
                    actualTable = resultSet.getString(1);
                    tableComment = resultSet.getString(2);
                }
            }
        }
        Map<String, String> columns = new LinkedHashMap<>();
        if (exists) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT column_name, column_comment FROM information_schema.columns"
                            + " WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position")) {
                statement.setQueryTimeout(Math.max(1, queryTimeoutSeconds));
                statement.setString(1, actualSchema);
                statement.setString(2, actualTable);
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        columns.put(resultSet.getString(1), resultSet.getString(2));
                    }
                }
            }
        }
        int temp = countLeftoverTables(connection, actualSchema, "__cbwt_", true, queryTimeoutSeconds);
        int swap = countLeftoverTables(connection, actualSchema, "__cbol_", true, queryTimeoutSeconds);
        return new TargetState(exists, actualSchema, actualTable, tableComment, columns, temp > 0, swap > 0);
    }

    private static String resolveMysqlSchema(
            Connection connection, String schema, boolean caseInsensitive, int queryTimeoutSeconds)
            throws SQLException {
        String sql = caseInsensitive
                ? "SELECT schema_name FROM information_schema.schemata WHERE LOWER(schema_name) = LOWER(?)"
                : "SELECT schema_name FROM information_schema.schemata WHERE schema_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(Math.max(1, queryTimeoutSeconds));
            statement.setString(1, schema);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getString(1) : null;
            }
        }
    }

    private static int countLeftoverTables(
            Connection connection, String schema, String prefix, boolean mysql, int queryTimeoutSeconds)
            throws SQLException {
        String sql = mysql
                ? "SELECT COUNT(*) FROM information_schema.tables"
                        + " WHERE table_schema = ? AND LEFT(table_name, " + prefix.length() + ") = ?"
                : "SELECT COUNT(*) FROM information_schema.tables"
                        + " WHERE table_schema = ? AND starts_with(table_name, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(Math.max(1, queryTimeoutSeconds));
            statement.setString(1, schema);
            statement.setString(2, prefix);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getInt(1) : 0;
            }
        }
    }

    /** Expected column comments keyed by declared wide-table field name. */
    static Map<String, String> expectedColumnComments(List<WideTableBuildRepository.FieldRow> fields) {
        Map<String, String> expected = new LinkedHashMap<>();
        for (WideTableBuildRepository.FieldRow field : fields) {
            if (!field.active()) {
                continue;
            }
            expected.put(
                    field.name(),
                    WideTableMaterializer.columnComment(
                            new WideTableMaterializer.ColumnSpec(field.name(), field.description())));
        }
        return expected;
    }

}
