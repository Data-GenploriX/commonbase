package io.github.datagenplorix.commonbase.governance.wide;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.governance.identifiers.JdbcIdentifierRules;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Full-rebuild materialization of a wide table into a PostgreSQL or MySQL
 * target.
 *
 * <p>Strategy: create a uniquely named temporary table with
 * {@code CREATE TABLE ... AS SELECT * FROM (<definition_sql>) ...}, add table
 * and column comments, then switch it into place.</p>
 * <ul>
 *   <li>PostgreSQL: the temporary table, comments, rename swap
 *       ({@code target -> old, tmp -> target}, {@code DROP old}) all run in one
 *       transaction, so a failure at any point rolls back and the old target
 *       table is preserved.</li>
 *   <li>MySQL: DDL commits implicitly, so the temporary table is built and
 *       commented first and the switch is a single atomic
 *       {@code RENAME TABLE target TO old, tmp TO target} (or
 *       {@code RENAME TABLE tmp TO target} when the target does not exist).
 *       A failed build only drops the temporary table; the old target table is
 *       untouched.</li>
 * </ul>
 *
 * <p>The caller supplies a {@link TargetOwnership} check that runs before the
 * build and again immediately before the switch. It rejects an existing target
 * table that is not associated with the wide table, so unknown tables are
 * never overwritten.</p>
 *
 * <p>Immediately before the switch the caller's {@code beforeSwitch} hook has
 * already persisted the durable {@code PENDING} switch state, so a crash
 * between the switch and the build-row finalization can be reconciled from
 * the physical target table. On MySQL the multi-table {@code RENAME TABLE} is
 * atomic; once it has been applied the build is treated as switched even if a
 * cancellation or timeout arrived in the meantime (the outcome is inspected
 * from the physical tables when the driver reports an error). MySQL temporary
 * tables are created explicitly with {@code ENGINE=InnoDB}.</p>
 *
 * <p><strong>Trusted modeling SQL and error redaction.</strong> The wide-table
 * {@code definition_sql} is configured by trusted modeling users holding
 * {@code governance:model:update}; {@link ReadOnlyQueryGuard} is a defense-in-
 * depth read-only check, not a sandbox. Target database failures are never
 * propagated with the driver's raw message (which may contain data values or
 * credentials); only a self-generated summary plus the SQLState code is kept,
 * and no raw SQLException is attached as a cause so scheduler/root-cause
 * logging cannot surface it.</p>
 */
@Component
public class WideTableMaterializer {

    private static final Logger log = LoggerFactory.getLogger(WideTableMaterializer.class);

    private static final int PG_IDENTIFIER_MAX_BYTES = 63;
    private static final int MYSQL_IDENTIFIER_MAX_CHARS = 64;
    private static final int DEFAULT_STATEMENT_TIMEOUT_SECONDS = 3600;
    // Connection timeouts mirror the data-source defaults used by metadata
    // sync: PostgreSQL connectTimeout/socketTimeout are seconds, MySQL
    // Connector/J expects milliseconds. They are passed as connection
    // properties only; global DriverManager login timeout is never modified.
    static final int DEFAULT_CONNECT_TIMEOUT_SECONDS = 10;
    static final int DEFAULT_SOCKET_TIMEOUT_SECONDS = 30;
    static final int DEFAULT_PROBE_TIMEOUT_SECONDS = 30;
    private static final int MAX_COMMENT_LENGTH = 1000;
    private static final String TEMP_PREFIX = "__cbwt_";
    private static final String SWAP_PREFIX = "__cbol_";
    private static final String SOURCE_ALIAS = "__cb_wide_src";

    private static final String MUST_BE_READ_ONLY = "definitionSql must be a read-only SELECT/WITH query";

    /** One wide-table field: output column name and its comment. */
    public record ColumnSpec(String name, String description) {
        public ColumnSpec {
            if (name == null || name.isBlank()) {
                throw new BadRequestException("wide table field name must not be blank");
            }
        }
    }

    /** Everything the materializer needs to build the target table. */
    public record Request(
            long targetSourceId,
            String sourceType,
            String jdbcUrl,
            String username,
            String password,
            String targetSchema,
            String targetTable,
            String definitionSql,
            String modelName,
            String modelDescription,
            List<ColumnSpec> columns) {
        public Request {
            columns = columns == null ? List.of() : List.copyOf(columns);
        }
    }

    /** Result of a successful materialization. */
    public record Result(long rowsWritten, List<String> commentedColumns, List<String> warnings) {
        public Result {
            commentedColumns = commentedColumns == null ? List.of() : List.copyOf(commentedColumns);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    /** Ownership check invoked with whether the target table currently exists. */
    @FunctionalInterface
    public interface TargetOwnership {
        void verify(boolean tableExists);
    }

    /**
     * Materializes the wide table. The definition SQL must already be validated
     * with {@link ReadOnlyQueryGuard} by the caller.
     */
    public Result materialize(
            Request request,
            TargetOwnership ownership,
            Runnable beforeSwitch,
            BooleanSupplier cancelled,
            BooleanSupplier timedOut,
            Integer timeoutSeconds) {
        if (request == null) {
            throw new BadRequestException("materialization request is required");
        }
        if (ownership == null) {
            throw new IllegalArgumentException("ownership check is required");
        }
        String sourceType = normalizeTargetType(request.sourceType());
        validateTargetNames(sourceType, request.targetSchema(), request.targetTable());
        if (request.definitionSql() == null || request.definitionSql().isBlank()) {
            throw new BadRequestException(MUST_BE_READ_ONLY);
        }
        if ("POSTGRESQL".equals(sourceType)) {
            return materializePostgres(request, ownership, beforeSwitch, cancelled, timedOut, timeoutSeconds);
        }
        return materializeMysql(request, ownership, beforeSwitch, cancelled, timedOut, timeoutSeconds);
    }

    public static String normalizeTargetType(String sourceType) {
        if (sourceType == null || sourceType.isBlank()) {
            throw new BadRequestException("wide-table target source type is required");
        }
        String normalized = sourceType.trim().toUpperCase(Locale.ROOT);
        if (!"POSTGRESQL".equals(normalized) && !"MYSQL".equals(normalized)) {
            throw new BadRequestException(
                    "wide-table materialization supports only POSTGRESQL and MYSQL targets: " + sourceType);
        }
        return normalized;
    }

    /**
     * Opens a short-lived connection to the target and reports whether the
     * target table already exists. Used by the build REST endpoint to fail
     * fast with 409 when a pre-existing table is not owned by the wide table.
     */
    public boolean targetTableExists(
            String sourceType, String jdbcUrl, String username, String password,
            String schemaName, String tableName) {
        return targetTableExists(sourceType, jdbcUrl, username, password, schemaName, tableName, null);
    }

    /**
     * Timeout-aware variant used by the handler/trigger path. {@code
     * timeoutSeconds} is the scheduler task timeout when available; the
     * connect/socket/statement timeouts are derived from it and never mutate
     * the process-wide {@link DriverManager} login timeout.
     */
    public boolean targetTableExists(
            String sourceType, String jdbcUrl, String username, String password,
            String schemaName, String tableName, Integer timeoutSeconds) {
        String type = normalizeTargetType(sourceType);
        int probeTimeout = probeTimeoutSeconds(timeoutSeconds);
        try (Connection connection = openConnection(type, jdbcUrl, username, password, timeoutSeconds)) {
            boolean caseInsensitive = false;
            if ("MYSQL".equals(type)) {
                caseInsensitive = JdbcIdentifierRules.mysqlCaseInsensitiveTableNames(
                        JdbcIdentifierRules.mysqlLowerCaseTableNames(connection, probeTimeout));
            }
            return tableExists(connection, schemaName, tableName, caseInsensitive, probeTimeout);
        } catch (SQLException exception) {
            throw sqlFailure("failed to inspect wide-table target", exception);
        }
    }

    /**
     * @return whether the target's MySQL table names are case-insensitive
     *         ({@code lower_case_table_names != 0}); always {@code false} for
     *         PostgreSQL. Used by target ownership queries whose natural key
     *         lives in the governance database while the target metadata may
     *         store the server's normalized table-name case.
     */
    public boolean caseInsensitiveTableNames(
            String sourceType, String jdbcUrl, String username, String password) {
        return caseInsensitiveTableNames(sourceType, jdbcUrl, username, password, null);
    }

    public boolean caseInsensitiveTableNames(
            String sourceType, String jdbcUrl, String username, String password,
            Integer timeoutSeconds) {
        String type = normalizeTargetType(sourceType);
        if (!"MYSQL".equals(type)) {
            return false;
        }
        try (Connection connection = openConnection(type, jdbcUrl, username, password, timeoutSeconds)) {
            return JdbcIdentifierRules.mysqlCaseInsensitiveTableNames(
                    JdbcIdentifierRules.mysqlLowerCaseTableNames(
                            connection, probeTimeoutSeconds(timeoutSeconds)));
        } catch (SQLException exception) {
            throw sqlFailure("failed to inspect MySQL identifier case mode", exception);
        }
    }

    /**
     * @return connect timeout in seconds: default 10s, capped by a positive task
     *         timeout (never below 1s)
     */
    static int connectTimeoutSeconds(Integer taskTimeoutSeconds) {
        int timeout = taskTimeoutSeconds == null || taskTimeoutSeconds <= 0
                ? DEFAULT_CONNECT_TIMEOUT_SECONDS
                : Math.min(DEFAULT_CONNECT_TIMEOUT_SECONDS, taskTimeoutSeconds);
        return Math.max(1, timeout);
    }

    /**
     * @return socket timeout in seconds: the task timeout when configured,
     *         otherwise 30s. It is bounded by the same task budget as the
     *         target DDL/DML query timeouts and never shorter than 1s.
     */
    static int socketTimeoutSeconds(Integer taskTimeoutSeconds) {
        if (taskTimeoutSeconds == null || taskTimeoutSeconds <= 0) {
            return DEFAULT_SOCKET_TIMEOUT_SECONDS;
        }
        return Math.max(1, taskTimeoutSeconds);
    }

    /**
     * @return bounded timeout for metadata/information-schema checks: default
     *         30s, capped by a positive task timeout.
     */
    static int probeTimeoutSeconds(Integer taskTimeoutSeconds) {
        int timeout = taskTimeoutSeconds == null || taskTimeoutSeconds <= 0
                ? DEFAULT_PROBE_TIMEOUT_SECONDS
                : Math.min(DEFAULT_PROBE_TIMEOUT_SECONDS, taskTimeoutSeconds);
        return Math.max(1, timeout);
    }

    /**
     * Connection properties carrying credentials plus driver-level connect and
     * socket timeouts. PostgreSQL expects seconds, MySQL Connector/J expects
     * milliseconds. No global {@link DriverManager} timeout is touched.
     */
    static Properties connectionProperties(
            String targetType, String username, String password, Integer timeoutSeconds) {
        String type = normalizeTargetType(targetType);
        Properties properties = new Properties();
        properties.setProperty("user", username == null ? "" : username);
        properties.setProperty("password", password == null ? "" : password);
        int connect = connectTimeoutSeconds(timeoutSeconds);
        int socket = socketTimeoutSeconds(timeoutSeconds);
        if ("POSTGRESQL".equals(type)) {
            properties.setProperty("connectTimeout", String.valueOf(connect));
            properties.setProperty("socketTimeout", String.valueOf(socket));
        } else {
            properties.setProperty("connectTimeout", String.valueOf(connect * 1000L));
            properties.setProperty("socketTimeout", String.valueOf(socket * 1000L));
        }
        return properties;
    }

    private static Connection openConnection(
            String targetType, String jdbcUrl, String username, String password, Integer timeoutSeconds)
            throws SQLException {
        return DriverManager.getConnection(
                jdbcUrl, connectionProperties(targetType, username, password, timeoutSeconds));
    }

    /**
     * Validates that the target schema/table names fit the dialect's identifier
     * limit. Exposed so the REST endpoint can reject invalid targets with 400
     * before creating a scheduler run.
     */
    public static void validateTargetNames(String sourceType, String schema, String table) {
        normalizeTargetType(sourceType);
        if (schema == null || schema.isBlank()) {
            throw new BadRequestException("targetSchemaName is required for wide-table materialization");
        }
        if (table == null || table.isBlank()) {
            throw new BadRequestException("targetTableName is required for wide-table materialization");
        }
        if (schema.indexOf('\0') >= 0 || table.indexOf('\0') >= 0) {
            throw new BadRequestException("targetSchemaName/targetTableName must not contain NUL characters");
        }
        if ("POSTGRESQL".equals(sourceType)) {
            int schemaBytes = schema.getBytes(StandardCharsets.UTF_8).length;
            int tableBytes = table.getBytes(StandardCharsets.UTF_8).length;
            if (schemaBytes > PG_IDENTIFIER_MAX_BYTES) {
                throw new BadRequestException(
                        "targetSchemaName exceeds the PostgreSQL identifier limit of "
                                + PG_IDENTIFIER_MAX_BYTES + " bytes");
            }
            if (tableBytes > PG_IDENTIFIER_MAX_BYTES) {
                throw new BadRequestException(
                        "targetTableName exceeds the PostgreSQL identifier limit of "
                                + PG_IDENTIFIER_MAX_BYTES + " bytes");
            }
        } else if (schema.length() > MYSQL_IDENTIFIER_MAX_CHARS
                || table.length() > MYSQL_IDENTIFIER_MAX_CHARS) {
            throw new BadRequestException(
                    "targetSchemaName/targetTableName must be at most "
                            + MYSQL_IDENTIFIER_MAX_CHARS + " characters");
        }
    }

    // ------------------------------------------------------------------
    // PostgreSQL
    // ------------------------------------------------------------------

    private Result materializePostgres(
            Request request,
            TargetOwnership ownership,
            Runnable beforeSwitch,
            BooleanSupplier cancelled,
            BooleanSupplier timedOut,
            Integer timeoutSeconds) {
        String schema = request.targetSchema();
        String target = request.targetTable();
        String temp = uniqueName(TEMP_PREFIX);
        String swap = uniqueName(SWAP_PREFIX);
        String targetQualified = pgQuote(schema) + "." + pgQuote(target);
        String tempQualified = pgQuote(schema) + "." + pgQuote(temp);
        String swapQualified = pgQuote(schema) + "." + pgQuote(swap);

        int probeTimeout = probeTimeoutSeconds(timeoutSeconds);
        try (Connection connection = openConnection(request, timeoutSeconds)) {
            boolean originalAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                checkAborted(cancelled, timedOut);
                boolean exists = tableExists(connection, schema, target, false, probeTimeout);
                ownership.verify(exists);
                checkAborted(cancelled, timedOut);
                execute(connection, createTableSql(tempQualified, request.definitionSql(), true),
                        cancelled, timedOut, timeoutSeconds);

                Map<String, String> tempColumns =
                        readColumns(connection, schema, temp, false, false, probeTimeout);
                List<String> commented = validateAndComment(
                        connection, tempQualified, tempColumns, request.columns(), false, "POSTGRESQL",
                        request.modelName(), request.modelDescription(), cancelled, timedOut);

                long rows = countRows(connection, tempQualified, cancelled, timedOut, timeoutSeconds);
                checkAborted(cancelled, timedOut);

                boolean existsNow = tableExists(connection, schema, target, false, probeTimeout);
                ownership.verify(existsNow);
                checkAborted(cancelled, timedOut);
                runBeforeSwitch(beforeSwitch);
                if (existsNow) {
                    execute(connection,
                            "ALTER TABLE " + targetQualified + " RENAME TO " + pgQuote(swap),
                            cancelled, timedOut, timeoutSeconds);
                    execute(connection,
                            "ALTER TABLE " + tempQualified + " RENAME TO " + pgQuote(target),
                            cancelled, timedOut, timeoutSeconds);
                    execute(connection, "DROP TABLE " + swapQualified,
                            cancelled, timedOut, timeoutSeconds);
                } else {
                    execute(connection,
                            "ALTER TABLE " + tempQualified + " RENAME TO " + pgQuote(target),
                            cancelled, timedOut, timeoutSeconds);
                }
                connection.commit();
                return new Result(rows, commented, List.of());
            } catch (Exception exception) {
                rollbackQuietly(connection);
                throw translate(exception, cancelled, timedOut);
            } finally {
                try {
                    connection.setAutoCommit(originalAutoCommit);
                } catch (SQLException ignored) {
                    // connection is about to be closed
                }
            }
        } catch (SQLException exception) {
            throw sqlFailure("failed to connect to wide-table target data source", exception);
        }
    }

    // ------------------------------------------------------------------
    // MySQL
    // ------------------------------------------------------------------

    private Result materializeMysql(
            Request request,
            TargetOwnership ownership,
            Runnable beforeSwitch,
            BooleanSupplier cancelled,
            BooleanSupplier timedOut,
            Integer timeoutSeconds) {
        String schema = request.targetSchema();
        String target = request.targetTable();
        String temp = uniqueName(TEMP_PREFIX);
        String swap = uniqueName(SWAP_PREFIX);
        String targetQualified = mysqlQuote(schema) + "." + mysqlQuote(target);
        String tempQualified = mysqlQuote(schema) + "." + mysqlQuote(temp);
        String swapQualified = mysqlQuote(schema) + "." + mysqlQuote(swap);
        boolean switched = false;
        List<String> warnings = new ArrayList<>();

        int probeTimeout = probeTimeoutSeconds(timeoutSeconds);
        try (Connection connection = openConnection(request, timeoutSeconds)) {
            try {
                boolean caseInsensitiveTableNames = JdbcIdentifierRules.mysqlCaseInsensitiveTableNames(
                        JdbcIdentifierRules.mysqlLowerCaseTableNames(connection, probeTimeout));
                checkAborted(cancelled, timedOut);
                boolean exists =
                        tableExists(connection, schema, target, caseInsensitiveTableNames, probeTimeout);
                ownership.verify(exists);
                checkAborted(cancelled, timedOut);
                execute(connection, createTableSql(tempQualified, request.definitionSql(), false),
                        cancelled, timedOut, timeoutSeconds);

                Map<String, String> tempColumns = readColumns(
                        connection, schema, temp, true, caseInsensitiveTableNames, probeTimeout);
                List<String> commented = new ArrayList<>();
                Map<String, String> actualColumns = validateColumns(tempColumns, request.columns(), "MYSQL");
                execute(connection, mysqlTableCommentSql(tempQualified, tableComment(
                                request.modelName(), request.modelDescription())),
                        cancelled, timedOut, timeoutSeconds);
                for (ColumnSpec column : request.columns()) {
                    String actualName = actualColumns.get(column.name());
                    String columnType = actualName == null ? null : tempColumns.get(actualName);
                    if (actualName == null || columnType == null) {
                        continue;
                    }
                    execute(connection,
                            mysqlColumnCommentSql(tempQualified, actualName, columnType, columnComment(column)),
                            cancelled, timedOut, timeoutSeconds);
                    commented.add(actualName);
                }

                long rows = countRows(connection, tempQualified, cancelled, timedOut, timeoutSeconds);
                checkAborted(cancelled, timedOut);

                boolean existsNow =
                        tableExists(connection, schema, target, caseInsensitiveTableNames, probeTimeout);
                ownership.verify(existsNow);
                checkAborted(cancelled, timedOut);
                runBeforeSwitch(beforeSwitch);
                // The multi-table RENAME is atomic on MySQL and commits implicitly.
                // Once it has been applied the build is switched: a cancellation or
                // timeout that arrives during/after the RENAME must not turn the
                // build into CANCELLED/FAILED and lose the target ownership marker.
                // Abort checks therefore only run before the switch starts; when the
                // driver reports an error the physical tables decide the outcome.
                try {
                    executeSwitch(connection,
                            mysqlSwitchSql(existsNow, targetQualified, tempQualified, swapQualified),
                            cancelled, timedOut, timeoutSeconds);
                    switched = true;
                } catch (SQLException switchFailure) {
                    boolean applied = mysqlSwitchApplied(
                            connection, schema, target, temp, swap, caseInsensitiveTableNames, probeTimeout);
                    if (!applied) {
                        throw switchFailure;
                    }
                    switched = true;
                    warnings.add("target switch outcome was ambiguous after a database error, but the"
                            + " physical target table shows the switch was applied; treating the build as"
                            + " successful");
                }
                try {
                    executeSwitch(connection, "DROP TABLE IF EXISTS " + swapQualified,
                            cancelled, timedOut, timeoutSeconds);
                } catch (Exception dropFailure) {
                    String summary = dropFailure instanceof SQLException sqlException
                            ? sqlStateSummary("old target table drop failed", sqlException)
                            : "old target table drop failed";
                    warnings.add("old target table " + swapQualified + " could not be dropped: " + summary);
                    log.warn("Wide-table build for {} succeeded but old target table {} was not dropped: {}",
                            request.targetSourceId(), swapQualified, summary);
                }
                return new Result(rows, commented, warnings);
            } catch (Exception exception) {
                if (!switched) {
                    dropQuietly(connection, tempQualified);
                }
                throw translate(exception, cancelled, timedOut);
            }
        } catch (SQLException exception) {
            throw sqlFailure("failed to connect to wide-table target data source", exception);
        }
    }

    // ------------------------------------------------------------------
    // Shared SQL and comment helpers
    // ------------------------------------------------------------------

    static String createTableSql(
            String tempQualified, String definitionSql, boolean postgresql) {
        // MySQL temporary tables are explicitly InnoDB: comments/DDL and the
        // resulting target table must not silently depend on the server's
        // default storage engine.
        String tableOptions = postgresql ? "" : " ENGINE=InnoDB";
        return "CREATE TABLE " + tempQualified + tableOptions + " AS SELECT * FROM ("
                + definitionSql + "\n) AS " + (postgresql ? pgQuote(SOURCE_ALIAS) : mysqlQuote(SOURCE_ALIAS));
    }

    private List<String> validateAndComment(
            Connection connection,
            String tempQualified,
            Map<String, String> tempColumns,
            List<ColumnSpec> columns,
            boolean mysql,
            String targetType,
            String modelName,
            String modelDescription,
            BooleanSupplier cancelled,
            BooleanSupplier timedOut) throws SQLException {
        Map<String, String> actualColumns = validateColumns(tempColumns, columns, targetType);
        String tableComment = tableComment(modelName, modelDescription);
        if (!mysql) {
            execute(connection,
                    "COMMENT ON TABLE " + tempQualified + " IS " + pgLiteral(tableComment),
                    cancelled, timedOut, null);
        }
        List<String> commented = new ArrayList<>();
        for (ColumnSpec column : columns) {
            String actualName = actualColumns.get(column.name());
            if (actualName == null || !tempColumns.containsKey(actualName)) {
                continue;
            }
            if (mysql) {
                execute(connection,
                        mysqlColumnCommentSql(tempQualified, actualName,
                                tempColumns.get(actualName), columnComment(column)),
                        cancelled, timedOut, null);
            } else {
                execute(connection,
                        "COMMENT ON COLUMN " + tempQualified + "." + pgQuote(actualName)
                                + " IS " + pgLiteral(columnComment(column)),
                        cancelled, timedOut, null);
            }
            commented.add(actualName);
        }
        return commented;
    }

    /**
     * Validates the temporary table's output columns against the declared
     * fields and returns the actual temporary column name for each field.
     * PostgreSQL matching is exact (quoted identifiers are case-sensitive);
     * MySQL column names are case-insensitive. A MySQL field that would map to
     * the same physical column as another field is rejected instead of writing
     * two fields into one column.
     */
    private static Map<String, String> validateColumns(
            Map<String, String> tempColumns, List<ColumnSpec> columns, String targetType) {
        Map<String, String> actualNames = new LinkedHashMap<>();
        Set<String> matched = new LinkedHashSet<>();
        List<String> missing = new ArrayList<>();
        for (ColumnSpec column : columns) {
            String actual = null;
            for (String candidate : tempColumns.keySet()) {
                if (JdbcIdentifierRules.columnEquals(targetType, column.name(), candidate)) {
                    actual = candidate;
                    break;
                }
            }
            if (actual == null || !matched.add(actual)) {
                missing.add(column.name());
            } else {
                actualNames.put(column.name(), actual);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "wide table fields are not produced by definitionSql: " + missing);
        }
        // The output schema must match the declared field set exactly: extra
        // columns would be uncommented/unmanaged and invisible to datasets.
        List<String> extra = new ArrayList<>();
        for (String name : tempColumns.keySet()) {
            if (!matched.contains(name)) {
                extra.add(name);
            }
        }
        if (!extra.isEmpty()) {
            throw new IllegalStateException(
                    "definitionSql produces columns not declared as wide-table fields: " + extra);
        }
        return actualNames;
    }

    static String tableComment(String name, String description) {
        String base = name == null || name.isBlank() ? "wide table" : name.trim();
        String desc = description == null ? "" : description.trim();
        String comment = desc.isEmpty() ? base : base + " - " + desc;
        return truncateComment(comment);
    }

    static String columnComment(ColumnSpec column) {
        String description = column.description() == null ? "" : column.description().trim();
        return truncateComment(description.isEmpty() ? column.name() : description);
    }

    private static String truncateComment(String comment) {
        String cleaned = comment.replaceAll("[\\p{Cntrl}]+", " ").trim();
        if (cleaned.isEmpty()) {
            cleaned = "wide table";
        }
        return cleaned.length() <= MAX_COMMENT_LENGTH
                ? cleaned
                : cleaned.substring(0, MAX_COMMENT_LENGTH);
    }

    static String pgLiteral(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    static String mysqlLiteral(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
    }

    static String mysqlTableCommentSql(String qualified, String comment) {
        return "ALTER TABLE " + qualified + " COMMENT = " + mysqlLiteral(comment);
    }

    static String mysqlColumnCommentSql(
            String qualified, String column, String columnType, String comment) {
        // The column comes from a fresh CREATE TABLE AS SELECT, so it has no
        // default/generated/auto-increment definition to preserve.
        return "ALTER TABLE " + qualified + " MODIFY COLUMN " + mysqlQuote(column) + " " + columnType
                + " NULL COMMENT " + mysqlLiteral(comment);
    }

    /**
     * MySQL's atomic switch statement. With an existing target both tables are
     * renamed in one {@code RENAME TABLE} statement; without a target the
     * temporary table is simply renamed into place.
     */
    static String mysqlSwitchSql(
            boolean targetExists, String targetQualified, String tempQualified, String swapQualified) {
        if (targetExists) {
            return "RENAME TABLE " + targetQualified + " TO " + swapQualified + ", "
                    + tempQualified + " TO " + targetQualified;
        }
        return "RENAME TABLE " + tempQualified + " TO " + targetQualified;
    }

    private Map<String, String> readColumns(
            Connection connection,
            String schema,
            String table,
            boolean mysql,
            boolean caseInsensitiveTableNames,
            int queryTimeoutSeconds) throws SQLException {
        String sql = mysql
                ? (caseInsensitiveTableNames
                        ? "SELECT COLUMN_NAME, COLUMN_TYPE FROM information_schema.COLUMNS"
                                + " WHERE LOWER(TABLE_SCHEMA) = LOWER(?) AND LOWER(TABLE_NAME) = LOWER(?)"
                                + " ORDER BY ORDINAL_POSITION"
                        : "SELECT COLUMN_NAME, COLUMN_TYPE FROM information_schema.COLUMNS"
                                + " WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION")
                : "SELECT column_name, data_type FROM information_schema.columns"
                        + " WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position";
        Map<String, String> columns = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (queryTimeoutSeconds > 0) {
                statement.setQueryTimeout(queryTimeoutSeconds);
            }
            statement.setString(1, schema);
            statement.setString(2, table);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    columns.put(resultSet.getString(1), resultSet.getString(2));
                }
            }
        }
        return columns;
    }

    private static boolean tableExists(
            Connection connection,
            String schema,
            String table,
            boolean caseInsensitiveTableNames,
            int queryTimeoutSeconds)
            throws SQLException {
        String sql = caseInsensitiveTableNames
                ? "SELECT COUNT(*) FROM information_schema.tables"
                        + " WHERE LOWER(table_schema) = LOWER(?) AND LOWER(table_name) = LOWER(?)"
                : "SELECT COUNT(*) FROM information_schema.tables"
                        + " WHERE table_schema = ? AND table_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (queryTimeoutSeconds > 0) {
                statement.setQueryTimeout(queryTimeoutSeconds);
            }
            statement.setString(1, schema);
            statement.setString(2, table);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() && resultSet.getLong(1) > 0;
            }
        }
    }

    private static long countRows(
            Connection connection,
            String qualified,
            BooleanSupplier cancelled,
            BooleanSupplier timedOut,
            Integer timeoutSeconds) throws SQLException {
        checkAborted(cancelled, timedOut);
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(statementTimeoutSeconds(timeoutSeconds));
            try (ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM " + qualified)) {
                return resultSet.next() ? resultSet.getLong(1) : 0L;
            }
        }
    }

    private static Connection openConnection(Request request, Integer timeoutSeconds) throws SQLException {
        return openConnection(
                request.sourceType(),
                request.jdbcUrl(),
                request.username(),
                request.password(),
                timeoutSeconds);
    }

    private static void execute(
            Connection connection,
            String sql,
            BooleanSupplier cancelled,
            BooleanSupplier timedOut,
            Integer timeoutSeconds) throws SQLException {
        checkAborted(cancelled, timedOut);
        try (Statement statement = connection.createStatement()) {
            // DDL/DML on the target (CREATE TABLE, comments, RENAME, DROP) is
            // bounded by the scheduler timeout or the default 3600s.
            statement.setQueryTimeout(statementTimeoutSeconds(timeoutSeconds));
            AtomicBoolean done = new AtomicBoolean(false);
            Thread watchdog = startWatchdog(statement, cancelled, timedOut, done);
            try {
                statement.execute(sql);
            } catch (SQLException exception) {
                if (isAborted(cancelled, timedOut)) {
                    throw aborted(cancelled, timedOut);
                }
                throw exception;
            } finally {
                done.set(true);
                if (watchdog != null) {
                    watchdog.interrupt();
                }
            }
            if (isAborted(cancelled, timedOut)) {
                throw aborted(cancelled, timedOut);
            }
        }
    }

    /**
     * Executes a MySQL switch/cleanup statement. Unlike {@link #execute}, an
     * abort observed after {@code Statement.execute} returns is intentionally
     * ignored: DDL commits implicitly, so once {@code RENAME TABLE} ran the
     * switch is a fact. When the driver throws, the caller inspects the
     * physical tables instead of assuming the switch failed.
     */
    private static void executeSwitch(
            Connection connection,
            String sql,
            BooleanSupplier cancelled,
            BooleanSupplier timedOut,
            Integer timeoutSeconds) throws SQLException {
        checkAborted(cancelled, timedOut);
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(statementTimeoutSeconds(timeoutSeconds));
            AtomicBoolean done = new AtomicBoolean(false);
            Thread watchdog = startWatchdog(statement, cancelled, timedOut, done);
            try {
                statement.execute(sql);
            } finally {
                done.set(true);
                if (watchdog != null) {
                    watchdog.interrupt();
                }
            }
        }
    }

    /**
     * Decides whether the MySQL RENAME switch was applied after a database
     * error. {@code RENAME TABLE} with multiple tables is atomic:
     * <ul>
     *   <li>existing target: a successful switch leaves the old target as the
     *       swap table and removes the temporary table;</li>
     *   <li>first build (target was absent): a successful switch removes the
     *       temporary table and creates the target.</li>
     * </ul>
     * If the physical state cannot be inspected, the outcome is uncertain and
     * the build keeps {@code switch_state = PENDING} for startup recovery.
     */
    private static boolean mysqlSwitchApplied(
            Connection connection,
            String schema,
            String target,
            String temp,
            String swap,
            boolean caseInsensitiveTableNames,
            int queryTimeoutSeconds) {
        try {
            boolean swapExists =
                    tableExists(connection, schema, swap, caseInsensitiveTableNames, queryTimeoutSeconds);
            boolean tempExists =
                    tableExists(connection, schema, temp, caseInsensitiveTableNames, queryTimeoutSeconds);
            boolean targetExists =
                    tableExists(connection, schema, target, caseInsensitiveTableNames, queryTimeoutSeconds);
            return swapExists || (!tempExists && targetExists);
        } catch (SQLException exception) {
            throw new WideTableSwitchUncertainException(
                    "target switch outcome could not be determined after a database error"
                            + " (SQLState " + safeState(exception) + "); startup recovery will reconcile it");
        }
    }

    private static String safeState(SQLException exception) {
        String state = exception == null ? null : exception.getSQLState();
        if (state == null || state.isBlank()) {
            return "unknown";
        }
        String safe = state.replaceAll("[^A-Za-z0-9]", "");
        if (safe.isEmpty()) {
            return "unknown";
        }
        return safe.length() <= 12 ? safe : safe.substring(0, 12);
    }

    private static void runBeforeSwitch(Runnable beforeSwitch) {
        if (beforeSwitch != null) {
            beforeSwitch.run();
        }
    }

    private static Thread startWatchdog(
            Statement statement,
            BooleanSupplier cancelled,
            BooleanSupplier timedOut,
            AtomicBoolean done) {
        if (cancelled == null && timedOut == null) {
            return null;
        }
        Thread thread = new Thread(() -> {
            while (!done.get()) {
                try {
                    Thread.sleep(200L);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (isAborted(cancelled, timedOut)) {
                    try {
                        statement.cancel();
                    } catch (SQLException ignored) {
                        // best effort; the scheduler may also interrupt the thread
                    }
                    return;
                }
            }
        }, "cb-wide-build-watchdog");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static boolean isAborted(BooleanSupplier cancelled, BooleanSupplier timedOut) {
        return (cancelled != null && cancelled.getAsBoolean())
                || (timedOut != null && timedOut.getAsBoolean());
    }

    private static void checkAborted(BooleanSupplier cancelled, BooleanSupplier timedOut) {
        if (isAborted(cancelled, timedOut)) {
            throw aborted(cancelled, timedOut);
        }
    }

    private static WideTableCancelledException aborted(
            BooleanSupplier cancelled, BooleanSupplier timedOut) {
        boolean timeout = timedOut != null && timedOut.getAsBoolean();
        if (timeout) {
            return new WideTableCancelledException("wide-table build timed out", true);
        }
        return new WideTableCancelledException("wide-table build was cancelled", false);
    }

    /**
     * Translates an exception from the build block. Abort exceptions and
     * {@link BadRequestException}/{@link io.github.datagenplorix.commonbase.system.security.ConflictException}
     * are passed through so callers can map them; SQL failures become an
     * {@link IllegalStateException} carrying only a self-generated summary and
     * the SQLState code. The raw {@link SQLException} is deliberately not
     * attached as a cause: the scheduler reports the root cause message, which
     * could otherwise leak data values or credentials embedded in driver
     * errors.
     */
    private static RuntimeException translate(
            Exception exception, BooleanSupplier cancelled, BooleanSupplier timedOut) {
        if (exception instanceof WideTableCancelledException cancelledException) {
            return cancelledException;
        }
        if (exception instanceof RuntimeException runtime
                && !(exception instanceof SQLException)) {
            return runtime;
        }
        if (isAborted(cancelled, timedOut)) {
            return aborted(cancelled, timedOut);
        }
        if (exception instanceof SQLException sqlException) {
            return sqlFailure("wide-table materialization failed", sqlException);
        }
        return new IllegalStateException(
                "wide-table materialization failed: " + sanitize(exception.getMessage()));
    }

    /**
     * Builds the only error detail kept for a target database failure: a
     * caller-supplied summary and the JDBC SQLState code (normalized to
     * {@code [A-Za-z0-9]}). The driver message is never included.
     */
    static String sqlStateSummary(String context, SQLException exception) {
        String state = exception == null ? null : exception.getSQLState();
        String safeState = state == null ? "" : state.replaceAll("[^A-Za-z0-9]", "");
        if (safeState.isEmpty()) {
            safeState = "unknown";
        } else if (safeState.length() > 12) {
            safeState = safeState.substring(0, 12);
        }
        return context + " (SQLState " + safeState + ")";
    }

    private static IllegalStateException sqlFailure(String context, SQLException exception) {
        return new IllegalStateException(sqlStateSummary(context, exception));
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // connection is about to be closed; PostgreSQL rolls back on close
        }
    }

    private static void dropQuietly(Connection connection, String qualified) {
        try (Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + qualified);
        } catch (SQLException ignored) {
            // best-effort cleanup of the temporary table
        }
    }

    private static String uniqueName(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    /**
     * @return the JDBC query timeout for target DDL/DML statements: the
     *         scheduler-provided timeout when positive, otherwise the default
     *         of 3600 seconds so an unbounded or missing timeout never turns a
     *         target statement into an unbounded wait.
     */
    static int statementTimeoutSeconds(Integer timeoutSeconds) {
        return timeoutSeconds != null && timeoutSeconds > 0
                ? timeoutSeconds
                : DEFAULT_STATEMENT_TIMEOUT_SECONDS;
    }

    private static String pgQuote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static String mysqlQuote(String identifier) {
        return "`" + identifier.replace("`", "``") + "`";
    }

    static String sanitize(String message) {
        if (message == null || message.isBlank()) {
            return "unknown error";
        }
        String cleaned = message.replaceAll("(?i)(password|passwd|pwd)\\s*[=:]\\s*\\S+", "$1=***");
        cleaned = cleaned.replaceAll("[\\p{Cntrl}]+", " ").trim();
        return cleaned.length() <= 1000 ? cleaned : cleaned.substring(0, 1000);
    }
}
