package io.github.datagenplorix.commonbase.governance.identifiers;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;

/**
 * Dialect-aware identifier comparison shared by collection copies, wide-table
 * materialization and the collection self-copy guard.
 *
 * <p>PostgreSQL identifiers are case-sensitive because every statement in the
 * copy/materialization path quotes schema, table and column names. MySQL column
 * names are always case-insensitive; schema (database) and table names are
 * case-insensitive only when the server's {@code lower_case_table_names} is
 * non-zero (on Linux it is usually 0, on Windows 1, on macOS 2). Callers that
 * have a MySQL target connection must read the actual value with
 * {@link #mysqlLowerCaseTableNames(Connection)} and pass it to the table/schema
 * comparison methods; identifying a MySQL target without a connection (for
 * example the definition-time self-copy guard) must use the conservative
 * {@link #MYSQL_CASE_INSENSITIVE} setting.</p>
 */
public final class JdbcIdentifierRules {

    public static final String POSTGRESQL = "POSTGRESQL";
    public static final String MYSQL = "MYSQL";

    /** Conservative setting when the MySQL table-name case mode is unknown. */
    public static final int MYSQL_CASE_INSENSITIVE = 1;
    /** MySQL {@code lower_case_table_names=0}: table/database names are case-sensitive. */
    public static final int MYSQL_CASE_SENSITIVE = 0;

    private JdbcIdentifierRules() {
    }

    public static boolean isMySql(String sourceType) {
        return MYSQL.equals(sourceType);
    }

    public static boolean isPostgreSql(String sourceType) {
        return POSTGRESQL.equals(sourceType);
    }

    /** Case mode for MySQL table/database names: 0 is case-sensitive, 1/2 are not. */
    public static boolean mysqlCaseInsensitiveTableNames(int lowerCaseTableNames) {
        return lowerCaseTableNames != 0;
    }

    /**
     * Reads {@code @@lower_case_table_names} from a MySQL connection.
     *
     * @throws SQLException when the setting cannot be read; callers must fail
     *         closed rather than guess the identifier case mode
     */
    public static int mysqlLowerCaseTableNames(Connection connection) throws SQLException {
        return mysqlLowerCaseTableNames(connection, 30);
    }

    /**
     * Reads {@code @@lower_case_table_names} with a bounded statement timeout
     * so a stalled MySQL target cannot hold a request or scheduler thread.
     *
     * @param queryTimeoutSeconds positive statement timeout in seconds
     */
    public static int mysqlLowerCaseTableNames(Connection connection, int queryTimeoutSeconds)
            throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = executeWithTimeout(statement, queryTimeoutSeconds)) {
            if (!resultSet.next()) {
                throw new SQLException("@@lower_case_table_names returned no row");
            }
            return resultSet.getInt(1);
        }
    }

    private static ResultSet executeWithTimeout(Statement statement, int queryTimeoutSeconds)
            throws SQLException {
        if (queryTimeoutSeconds > 0) {
            statement.setQueryTimeout(queryTimeoutSeconds);
        }
        return statement.executeQuery("SELECT @@lower_case_table_names");
    }

    /**
     * Column names are case-sensitive for PostgreSQL (quoted identifiers) and
     * case-insensitive for MySQL regardless of {@code lower_case_table_names}.
     */
    public static boolean columnEquals(String sourceType, String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        if (isMySql(sourceType)) {
            return left.toLowerCase(Locale.ROOT).equals(right.toLowerCase(Locale.ROOT));
        }
        return left.equals(right);
    }

    /**
     * Schema/database and table names follow {@code lower_case_table_names} on
     * MySQL and are exact on PostgreSQL.
     */
    public static boolean tableOrSchemaEquals(
            String sourceType, int mysqlLowerCaseTableNames, String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        if (isMySql(sourceType)) {
            if (mysqlCaseInsensitiveTableNames(mysqlLowerCaseTableNames)) {
                return left.toLowerCase(Locale.ROOT).equals(right.toLowerCase(Locale.ROOT));
            }
            return left.equals(right);
        }
        return left.equals(right);
    }

    /** Convenience for comparing a full schema + table pair. */
    public static boolean relationEquals(
            String sourceType,
            int mysqlLowerCaseTableNames,
            String leftSchema,
            String leftTable,
            String rightSchema,
            String rightTable) {
        return tableOrSchemaEquals(sourceType, mysqlLowerCaseTableNames, leftSchema, rightSchema)
                && tableOrSchemaEquals(sourceType, mysqlLowerCaseTableNames, leftTable, rightTable);
    }
}
