package io.github.datagenplorix.commonbase.governance.collection;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.governance.connector.JdbcDialect;
import io.github.datagenplorix.commonbase.governance.connector.MySQLDialect;
import io.github.datagenplorix.commonbase.governance.connector.PostgreSQLDialect;
import io.github.datagenplorix.commonbase.governance.identifiers.JdbcIdentifierRules;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnectionResolver;
import io.github.datagenplorix.commonbase.scheduler.api.TaskCancelledException;
import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskTimeoutException;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;

/**
 * Executes one collection copy for {@code governance.collection-run}:
 *
 * <ul>
 *   <li>reads the active columns of the source physical table/view with a
 *       read-only, dialect-quoted SELECT and JDBC streaming/batching;</li>
 *   <li>validates an existing target table (all source columns present, types
 *       compatible, extra columns nullable/defaulted) or creates it when
 *       {@code createTarget=true}, always with table/column comments. An
 *       existing compatible target table is intentionally allowed: it is not
 *       rejected with 409 (unknown-target ownership protection only applies to
 *       wide-table materialization), and {@code FULL_OVERWRITE} replaces its
 *       rows after the column/type validation;</li>
 *   <li>{@code FULL_OVERWRITE} deletes and re-inserts inside one target
 *       transaction (transactional DML for PostgreSQL and MySQL/InnoDB), so a
 *       failed write rolls back and never leaves a half-replaced table; a table
 *       created by this run is dropped on failure;</li>
 *   <li>{@code APPEND} inserts inside one transaction; retries/re-runs may
 *       duplicate rows (at-least-once, no exactly-once claim).</li>
 *   <li>source and target must not be the same physical relation. The
 *       same data source/schema/table self-copy and a same-source view that
 *       references the target table are rejected before any target DDL/DML
 *       runs (see {@link CollectionSelfCopyGuard}); the check is repeated
 *       here because the view definition or the related tables can change
 *       after the definition was validated, and a full overwrite must never
 *       delete rows that the source query then fails to reproduce.</li>
 * </ul>
 *
 * <p>The target table is created/updated for data only. Metadata of the target
 * data source is not refreshed automatically; after a run users sync the
 * target data source metadata (data source page) to see the target asset in
 * the catalog. Every error/log summary is sanitized: no passwords, no checked
 * data values and no raw driver messages (only our own messages or a SQLState)
 * are persisted or logged.</p>
 *
 * <p>The source SELECT and the target DDL/DML statements (CREATE TABLE,
 * COMMENT, DELETE, INSERT) run with a statement query timeout (default
 * {@value #DEFAULT_QUERY_TIMEOUT_SECONDS}s, reduced to the task timeout when
 * one is configured) and connections use a login timeout (default
 * {@value #DEFAULT_LOGIN_TIMEOUT_SECONDS}s, also capped by the task timeout)
 * plus the driver {@code connectTimeout} property. Cancellation/timeout flags
 * are still checked for every read row.</p>
 */
@Service
public class CollectionExecutionService {

    static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 300;
    static final int DEFAULT_LOGIN_TIMEOUT_SECONDS = 10;
    private static final int BATCH_SIZE = 500;
    private static final int MAX_ERROR_LENGTH = 2048;
    private static final int MAX_DETAIL_LENGTH = 1024;
    private static final int MAX_ACTOR_LENGTH = 128;
    /**
     * Durable marker written to the run row when the completion audit could not
     * be recorded. The data operation keeps its truthful status, but the run is
     * visibly flagged for reconciliation instead of silently appearing fully
     * audited.
     */
    static final String AUDIT_PENDING_MESSAGE =
            "audit pending: run completion audit could not be recorded; see application ERROR log";
    private static final JdbcDialect POSTGRES_DIALECT = new PostgreSQLDialect();
    private static final JdbcDialect MYSQL_DIALECT = new MySQLDialect();

    private final CollectionRepository repository;
    private final CollectionRunRepository runRepository;
    private final CollectionSelfCopyGuard selfCopyGuard;
    private final DataSourceConnectionResolver connectionResolver;
    private final AuditService auditService;

    public CollectionExecutionService(
            CollectionRepository repository,
            CollectionRunRepository runRepository,
            CollectionSelfCopyGuard selfCopyGuard,
            DataSourceConnectionResolver connectionResolver,
            AuditService auditService) {
        this.repository = repository;
        this.runRepository = runRepository;
        this.selfCopyGuard = selfCopyGuard;
        this.connectionResolver = connectionResolver;
        this.auditService = auditService;
    }

    public void execute(UUID collectionId, TaskContext context) {
        if (context == null) {
            throw new IllegalArgumentException("task context must not be null");
        }
        Instant startedAt = Instant.now();
        UUID runId = context.runId();
        String taskCode = context.taskCode();
        CollectionRepository.CollectionRow collection = collectionId == null
                ? null
                : repository.findById(collectionId).orElse(null);
        if (collection == null) {
            context.logger().error("collection not found: " + collectionId);
            throw new IllegalStateException("collection not found: " + collectionId);
        }
        runRepository.markRunning(runId, collectionId, taskCode, startedAt);
        CopyState state = new CopyState();
        try {
            if (!collection.enabled()) {
                throw new CollectionExecutionException("collection is disabled: " + collectionId);
            }
            if (stopped(context)) {
                throw new CopyStoppedException(context.isTimedOut());
            }
            copy(collection, context, state);
            Instant finishedAt = Instant.now();
            boolean audited = recordAudit(
                    context, collectionId, runId, taskCode, "SUCCEEDED", state.rowsRead, state.rowsWritten);
            runRepository.finish(
                    runId,
                    collectionId,
                    taskCode,
                    "SUCCEEDED",
                    state.rowsRead,
                    state.rowsWritten,
                    audited ? null : AUDIT_PENDING_MESSAGE,
                    startedAt,
                    finishedAt);
            if (audited) {
                context.logger().info("collection run SUCCEEDED: runId=" + runId
                        + "; rowsRead=" + state.rowsRead + "; rowsWritten=" + state.rowsWritten);
            } else {
                context.logger().error("collection run SUCCEEDED with audit pending: runId=" + runId
                        + "; rowsRead=" + state.rowsRead + "; rowsWritten=" + state.rowsWritten
                        + "; run flagged with '" + AUDIT_PENDING_MESSAGE + "'");
            }
        } catch (Exception error) {
            boolean timedOut = context.isTimedOut()
                    || (error instanceof CopyStoppedException copyStopped && copyStopped.timedOut());
            boolean cancelled = error instanceof CopyStoppedException
                    || context.isCancelled()
                    || Thread.currentThread().isInterrupted();
            // Every target write happens in one transaction, so a failed or
            // cancelled run persisted no rows.
            state.rowsWritten = 0;
            if (cancelled) {
                String message = timedOut ? "collection run timed out" : "collection run cancelled";
                boolean audited = recordAudit(
                        context, collectionId, runId, taskCode, "CANCELLED", state.rowsRead, state.rowsWritten);
                runRepository.finish(
                        runId,
                        collectionId,
                        taskCode,
                        "CANCELLED",
                        state.rowsRead,
                        state.rowsWritten,
                        audited ? message : withAuditPending(message),
                        startedAt,
                        Instant.now());
                context.logger().warn(message + ": runId=" + runId + "; rowsRead=" + state.rowsRead);
                if (timedOut) {
                    throw new TaskTimeoutException(message + ": " + runId);
                }
                throw new TaskCancelledException(message + ": " + runId);
            }
            String message = sanitize(error);
            boolean audited = recordAudit(
                    context, collectionId, runId, taskCode, "FAILED", state.rowsRead, state.rowsWritten);
            runRepository.finish(
                    runId,
                    collectionId,
                    taskCode,
                    "FAILED",
                    state.rowsRead,
                    state.rowsWritten,
                    audited ? message : withAuditPending(message),
                    startedAt,
                    Instant.now());
            context.logger().error("collection run FAILED: runId=" + runId + "; " + message);
            throw new IllegalStateException(message);
        }
    }

    private void copy(
            CollectionRepository.CollectionRow collection, TaskContext context, CopyState state)
            throws SQLException {
        CollectionRepository.AssetRef sourceAsset = repository.findAsset(collection.sourceAssetId())
                .orElseThrow(() -> new CollectionExecutionException(
                        "source asset not found: " + collection.sourceAssetId()));
        if (!"PHYSICAL_TABLE".equals(sourceAsset.assetType())
                && !"PHYSICAL_VIEW".equals(sourceAsset.assetType())) {
            throw new CollectionExecutionException(
                    "source asset must be a PHYSICAL_TABLE or PHYSICAL_VIEW: " + sourceAsset.id());
        }
        if (!sourceAsset.enabled()) {
            throw new CollectionExecutionException("source asset is disabled: " + sourceAsset.id());
        }
        if (!sourceAsset.active()) {
            throw new CollectionExecutionException("source asset is not active: " + sourceAsset.id());
        }
        if (sourceAsset.sourceId() == null
                || isBlank(sourceAsset.schemaName())
                || isBlank(sourceAsset.physicalName())) {
            throw new CollectionExecutionException(
                    "source asset is not a physical relation: " + sourceAsset.id());
        }
        List<CollectionRepository.ColumnRow> columns = repository.findActiveColumns(sourceAsset.id());
        if (columns.isEmpty()) {
            throw new CollectionExecutionException(
                    "source asset has no active columns: " + sourceAsset.id());
        }
        CollectionRepository.DataSourceRef sourceRef = repository.findDataSource(sourceAsset.sourceId())
                .orElseThrow(() -> new CollectionExecutionException(
                        "source data source not found: " + sourceAsset.sourceId()));
        requireEnabledSource(sourceRef, "source");
        CollectionRepository.DataSourceRef targetRef = repository.findDataSource(collection.targetSourceId())
                .orElseThrow(() -> new CollectionExecutionException(
                        "target data source not found: " + collection.targetSourceId()));
        requireEnabledSource(targetRef, "target");
        if (collection.targetSchemaName() == null || collection.targetSchemaName().isBlank()
                || collection.targetTableName() == null || collection.targetTableName().isBlank()) {
            throw new CollectionExecutionException("target schema/table name is required");
        }
        DataSourceConnection sourceInfo = connectionResolver.resolve(sourceRef.id());
        DataSourceConnection targetInfo = connectionResolver.resolve(targetRef.id());
        String sourceType = sourceInfo.sourceType();
        String targetType = targetInfo.sourceType();
        if (!CollectionSqlSupport.isSupportedType(sourceType)) {
            throw new CollectionExecutionException(
                    "unsupported source data source type: " + sourceType);
        }
        if (!CollectionSqlSupport.isSupportedType(targetType)) {
            throw new CollectionExecutionException(
                    "unsupported target data source type: " + targetType);
        }
        String schema = collection.targetSchemaName().trim();
        String table = collection.targetTableName().trim();
        if (CollectionSqlSupport.identifierTooLong(targetType, schema)) {
            throw new CollectionExecutionException("target schema name is too long for " + targetType);
        }
        if (CollectionSqlSupport.identifierTooLong(targetType, table)) {
            throw new CollectionExecutionException("target table name is too long for " + targetType);
        }
        // Re-check immediately before any target table is inspected, created,
        // cleared or inserted into. A view can be replaced (CREATE OR REPLACE
        // VIEW) after the definition passed validation, and definitions can
        // predate the guard, so the definition-time check alone is not enough.
        String selfCopyRejection = selfCopyGuard.selfCopyViolation(
                sourceAsset, sourceRef, targetRef, schema, table);
        if (selfCopyRejection != null) {
            throw new CollectionExecutionException(selfCopyRejection);
        }
        List<String> sourceColumnNames = new ArrayList<>();
        List<CollectionSqlSupport.ColumnSpec> specs = new ArrayList<>();
        for (CollectionRepository.ColumnRow column : columns) {
            String columnName = columnName(column);
            if (isBlank(columnName)) {
                throw new CollectionExecutionException(
                        "source column has no name: " + column.id());
            }
            if (CollectionSqlSupport.identifierTooLong(targetType, columnName)) {
                throw new CollectionExecutionException(
                        "source column name is too long for " + targetType + ": " + columnName);
            }
            if (isBlank(column.dataType())) {
                throw new CollectionExecutionException(
                        "source column type is missing: " + columnName);
            }
            sourceColumnNames.add(columnName);
            specs.add(new CollectionSqlSupport.ColumnSpec(
                    columnName, column.dataType(), columnComment(column, columnName)));
        }
        // Build the explicit runtime conversion plan before any target DDL/DML.
        // A source/target type combination that SQL mapping accepts but runtime
        // conversion does not support fails closed here instead of writing a
        // target row that the other driver cannot bind.
        List<CollectionValueConverter.Conversion> conversions = new ArrayList<>(specs.size());
        for (CollectionSqlSupport.ColumnSpec spec : specs) {
            String mappedTargetType;
            try {
                mappedTargetType = CollectionSqlSupport.mapType(targetType, spec.canonicalSourceType());
            } catch (IllegalArgumentException exception) {
                throw new CollectionExecutionException(exception.getMessage());
            }
            try {
                conversions.add(CollectionValueConverter.resolve(
                        sourceType, targetType, spec.canonicalSourceType(), mappedTargetType));
            } catch (IllegalArgumentException exception) {
                throw new CollectionExecutionException(exception.getMessage());
            }
        }
        String selectSql = CollectionSqlSupport.selectSql(
                sourceType, sourceAsset.schemaName(), sourceAsset.physicalName(), sourceColumnNames);
        String targetTableComment = firstNonBlank(
                collection.description(), collection.name(), collection.code());
        int loginTimeout = loginTimeoutSeconds(context.timeoutSeconds());
        int queryTimeout = queryTimeoutSeconds(context.timeoutSeconds());

        try (Connection sourceConnection = open(sourceInfo, loginTimeout);
                Connection targetConnection = open(targetInfo, loginTimeout)) {
            prepareSource(sourceConnection);
            targetConnection.setAutoCommit(false);
            boolean createdTable = false;
            try {
                TargetTable targetTable = inspectTargetTable(targetConnection, targetType, schema, table);
                if (targetTable != null) {
                    // MySQL with lower_case_table_names != 0 may store the table
                    // with a different name case than configured; every later
                    // statement and the ownership/lineage lookup use the actual
                    // database name.
                    schema = targetTable.schemaName();
                    table = targetTable.tableName();
                }
                List<String> insertColumns;
                if (targetTable == null) {
                    if (!collection.createTarget()) {
                        throw new CollectionExecutionException(
                                "target table does not exist and createTarget is false: "
                                        + CollectionSqlSupport.qualifiedTable(targetType, schema, table));
                    }
                    for (String statement : CollectionSqlSupport.createTableStatements(
                            targetType, schema, table, specs, targetTableComment)) {
                        try (Statement ddl = targetConnection.createStatement()) {
                            ddl.setQueryTimeout(queryTimeout);
                            ddl.execute(statement);
                        }
                    }
                    createdTable = true;
                    insertColumns = new ArrayList<>(sourceColumnNames);
                } else {
                    insertColumns = validateTargetColumns(
                            targetTable, targetType, sourceColumnNames, specs);
                }
                if (CollectionWriteMode.FULL_OVERWRITE.name().equals(collection.writeMode())) {
                    try (Statement delete = targetConnection.createStatement()) {
                        delete.setQueryTimeout(queryTimeout);
                        delete.executeUpdate(CollectionSqlSupport.deleteAllSql(targetType, schema, table));
                    }
                }
                String insertSql = CollectionSqlSupport.insertSql(targetType, schema, table, insertColumns);
                try (Statement select = sourceConnection.createStatement(
                                ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
                        PreparedStatement insert = targetConnection.prepareStatement(insertSql)) {
                    select.setQueryTimeout(queryTimeout);
                    select.setFetchSize(BATCH_SIZE);
                    insert.setQueryTimeout(queryTimeout);
                    try (ResultSet resultSet = select.executeQuery(selectSql)) {
                        int columnCount = sourceColumnNames.size();
                        int pending = 0;
                        while (resultSet.next()) {
                            if (stopped(context)) {
                                throw new CopyStoppedException(context.isTimedOut());
                            }
                            for (int index = 1; index <= columnCount; index++) {
                                conversions.get(index - 1).copy(resultSet, index, insert, index);
                            }
                            insert.addBatch();
                            pending++;
                            state.rowsRead++;
                            if (pending >= BATCH_SIZE) {
                                insert.executeBatch();
                                state.rowsWritten += pending;
                                pending = 0;
                                runRepository.updateProgress(
                                        context.runId(), state.rowsRead, state.rowsWritten);
                                context.logger().info("collection copy progress: runId=" + context.runId()
                                        + "; rowsRead=" + state.rowsRead
                                        + "; rowsWritten=" + state.rowsWritten);
                            }
                        }
                        if (pending > 0) {
                            insert.executeBatch();
                            state.rowsWritten += pending;
                            runRepository.updateProgress(
                                    context.runId(), state.rowsRead, state.rowsWritten);
                        }
                    }
                }
                targetConnection.commit();
            } catch (SQLException | RuntimeException error) {
                rollbackQuietly(targetConnection);
                if (createdTable) {
                    dropCreatedTableQuietly(targetConnection, targetType, schema, table);
                }
                throw error;
            }
        }
    }

    private static void prepareSource(Connection sourceConnection) throws SQLException {
        try {
            sourceConnection.setReadOnly(true);
        } catch (SQLException ignored) {
            // read-only is a hint for some drivers; SELECT is still read-only
        }
        sourceConnection.setAutoCommit(false);
    }

    private static Connection open(DataSourceConnection info, int loginTimeoutSeconds)
            throws SQLException {
        // Never mutate the process-wide DriverManager login timeout: it would
        // affect unrelated engines and concurrent runs. Timeouts are passed as
        // per-connection driver properties instead.
        return DriverManager.getConnection(
                info.jdbcUrl(), connectionProperties(info, loginTimeoutSeconds));
    }

    /**
     * Connection properties for a collection connection: credentials plus a
     * driver-level connect timeout so a hung connect/decrypt/auth handshake
     * cannot block a run forever. PostgreSQL's {@code connectTimeout} is in
     * seconds; MySQL Connector/J expects milliseconds.
     */
    static Properties connectionProperties(DataSourceConnection info, int loginTimeoutSeconds) {
        int effective = loginTimeoutSeconds <= 0 ? DEFAULT_LOGIN_TIMEOUT_SECONDS : loginTimeoutSeconds;
        Properties properties = new Properties();
        properties.setProperty("user", info.username());
        properties.setProperty("password", info.password());
        if (CollectionSqlSupport.POSTGRESQL.equals(info.sourceType())) {
            properties.setProperty("connectTimeout", String.valueOf(effective));
        } else if (CollectionSqlSupport.MYSQL.equals(info.sourceType())) {
            properties.setProperty("connectTimeout", String.valueOf(effective * 1000L));
            // Connector/J maps TINYINT(1) to BIT/Boolean and YEAR to a SQL date
            // by default. Keep the raw numeric representation so TINYINT(1)
            // stays an integer (values 0..127 are not silently collapsed to a
            // boolean) and YEAR can be bound explicitly as an integer.
            properties.setProperty("tinyInt1isBit", "false");
            properties.setProperty("yearIsDateType", "false");
        }
        return properties;
    }

    /**
     * Query timeout for the source SELECT: default 300s, capped by the task
     * timeout when the scheduler definition (or ManualTaskRequest) sets one.
     */
    static int queryTimeoutSeconds(Integer taskTimeoutSeconds) {
        if (taskTimeoutSeconds == null || taskTimeoutSeconds <= 0) {
            return DEFAULT_QUERY_TIMEOUT_SECONDS;
        }
        return Math.min(DEFAULT_QUERY_TIMEOUT_SECONDS, taskTimeoutSeconds);
    }

    /**
     * Login/connect timeout for collection connections: default 10s, capped
     * by the task timeout when one is configured.
     */
    static int loginTimeoutSeconds(Integer taskTimeoutSeconds) {
        if (taskTimeoutSeconds == null || taskTimeoutSeconds <= 0) {
            return DEFAULT_LOGIN_TIMEOUT_SECONDS;
        }
        return Math.min(DEFAULT_LOGIN_TIMEOUT_SECONDS, taskTimeoutSeconds);
    }

    private static void requireEnabledSource(
            CollectionRepository.DataSourceRef source, String role) {
        if (!source.enabled()) {
            throw new CollectionExecutionException(
                    role + " data source is disabled: " + source.id());
        }
    }

    private static String columnName(CollectionRepository.ColumnRow column) {
        return isBlank(column.physicalName()) ? column.name() : column.physicalName();
    }

    private static String columnComment(CollectionRepository.ColumnRow column, String name) {
        return firstNonBlank(
                column.sourceComment(), column.description(), "collection column " + name);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            if (!connection.getAutoCommit()) {
                connection.rollback();
            }
        } catch (SQLException ignored) {
            // best effort
        }
    }

    private static void dropCreatedTableQuietly(
            Connection connection, String targetType, String schema, String table) {
        try {
            connection.setAutoCommit(true);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DROP TABLE IF EXISTS "
                        + CollectionSqlSupport.qualifiedTable(targetType, schema, table));
            }
        } catch (SQLException ignored) {
            // best effort; the original failure is reported to the run record
        }
    }

    private static List<String> validateTargetColumns(
            TargetTable targetTable,
            String targetType,
            List<String> sourceColumnNames,
            List<CollectionSqlSupport.ColumnSpec> specs) {
        List<String> actualNames = new ArrayList<>();
        for (int index = 0; index < sourceColumnNames.size(); index++) {
            String name = sourceColumnNames.get(index);
            // PostgreSQL quoted identifiers are case-sensitive; MySQL column
            // names are case-insensitive (JdbcIdentifierRules).
            TargetColumn actual = targetTable.byName(targetType, name);
            if (actual == null) {
                throw new CollectionExecutionException("target table is missing column: " + name);
            }
            String expected;
            try {
                expected = CollectionSqlSupport.mapType(
                        targetType, specs.get(index).canonicalSourceType());
            } catch (IllegalArgumentException exception) {
                throw new CollectionExecutionException(exception.getMessage());
            }
            if (!CollectionSqlSupport.typeCompatible(expected, actual.normalizedType())) {
                throw new CollectionExecutionException("target column " + actual.name()
                        + " has incompatible type " + actual.normalizedType()
                        + "; expected " + expected);
            }
            actualNames.add(actual.name());
        }
        for (TargetColumn actual : targetTable.columns().values()) {
            boolean matchedSource = false;
            for (String sourceName : sourceColumnNames) {
                if (JdbcIdentifierRules.columnEquals(targetType, sourceName, actual.name())) {
                    matchedSource = true;
                    break;
                }
            }
            if (matchedSource) {
                continue;
            }
            if (!actual.nullable()
                    && !actual.autoIncrement()
                    && (actual.defaultValue() == null || actual.defaultValue().isBlank())) {
                throw new CollectionExecutionException(
                        "target table has an extra NOT NULL column without default: " + actual.name());
            }
        }
        return actualNames;
    }

    private static TargetTable inspectTargetTable(
            Connection connection, String targetType, String schema, String table) throws SQLException {
        if (CollectionSqlSupport.MYSQL.equals(targetType)) {
            return inspectMySqlTargetTable(connection, schema, table);
        }
        return inspectPostgresTargetTable(connection, schema, table);
    }

    /**
     * PostgreSQL target inspection: identifiers are exact (quoted); the table
     * must match schema and name exactly and columns are keyed by exact name.
     */
    private static TargetTable inspectPostgresTargetTable(
            Connection connection, String schema, String table) throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        String catalog = connection.getCatalog();
        boolean exists = false;
        try (ResultSet tables = metaData.getTables(catalog, schema, table, null)) {
            while (tables.next()) {
                if (!table.equals(tables.getString("TABLE_NAME"))) {
                    continue;
                }
                String schemaName = tables.getString("TABLE_SCHEM");
                if (schemaName != null && !schema.equals(schemaName)) {
                    continue;
                }
                exists = true;
                String tableType = tables.getString("TABLE_TYPE");
                if (tableType != null
                        && tableType.toUpperCase(Locale.ROOT).contains("VIEW")) {
                    throw new CollectionExecutionException(
                            "target relation is a view and cannot be written: "
                                    + CollectionSqlSupport.qualifiedTable("POSTGRESQL", schema, table));
                }
                break;
            }
        }
        if (!exists) {
            return null;
        }
        return new TargetTable(readColumns(metaData, catalog, schema, table, "POSTGRESQL"), schema, table);
    }

    /**
     * MySQL target inspection. The table name is resolved through
     * {@code information_schema.tables} using the server's
     * {@code lower_case_table_names} mode so a mixed-case configuration finds
     * the actual stored table (and uses its actual name for every later
     * statement). Existing target tables are accepted only when their storage
     * engine is InnoDB: FULL_OVERWRITE and APPEND rely on transactional DML and
     * a non-transactional engine (for example MyISAM) could leave an empty or
     * half-written target after a failure. Unknown or unreadable engine
     * information fails closed before any DML.
     */
    private static TargetTable inspectMySqlTargetTable(
            Connection connection, String schema, String table) {
        int lowerCaseTableNames;
        try {
            lowerCaseTableNames = JdbcIdentifierRules.mysqlLowerCaseTableNames(connection);
        } catch (SQLException exception) {
            throw new CollectionExecutionException(
                    "unable to determine MySQL identifier case mode; refusing to write target table "
                            + schema + "." + table + " (SQLState " + safeState(exception) + ")");
        }
        boolean caseInsensitiveTableNames =
                JdbcIdentifierRules.mysqlCaseInsensitiveTableNames(lowerCaseTableNames);
        String lookupSql = caseInsensitiveTableNames
                ? "SELECT table_schema, table_name, table_type, engine FROM information_schema.tables"
                        + " WHERE LOWER(table_schema) = LOWER(?) AND LOWER(table_name) = LOWER(?)"
                : "SELECT table_schema, table_name, table_type, engine FROM information_schema.tables"
                        + " WHERE table_schema = ? AND table_name = ?";
        boolean exists = false;
        String actualSchema = schema;
        String actualTable = table;
        String engine = null;
        try (PreparedStatement statement = connection.prepareStatement(lookupSql)) {
            statement.setString(1, schema);
            statement.setString(2, table);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    exists = true;
                    actualSchema = resultSet.getString(1);
                    actualTable = resultSet.getString(2);
                    String tableType = resultSet.getString(3);
                    if (tableType != null && tableType.toUpperCase(Locale.ROOT).contains("VIEW")) {
                        throw new CollectionExecutionException(
                                "target relation is a view and cannot be written: "
                                        + CollectionSqlSupport.qualifiedTable(
                                                "MYSQL", actualSchema, actualTable));
                    }
                    engine = resultSet.getString(4);
                }
            }
        } catch (SQLException exception) {
            throw new CollectionExecutionException(
                    "failed to inspect MySQL target table " + schema + "." + table
                            + " (SQLState " + safeState(exception) + "); refusing to write");
        }
        if (!exists) {
            return null;
        }
        validateMySqlTargetEngine(actualSchema, actualTable, engine);
        try {
            DatabaseMetaData metaData = connection.getMetaData();
            Map<String, TargetColumn> columns =
                    readColumns(metaData, actualSchema, null, actualTable, "MYSQL");
            return new TargetTable(columns, actualSchema, actualTable);
        } catch (SQLException exception) {
            throw new CollectionExecutionException(
                    "failed to inspect MySQL target table columns (SQLState " + safeState(exception)
                            + "); refusing to write");
        }
    }

    private static Map<String, TargetColumn> readColumns(
            DatabaseMetaData metaData,
            String catalog,
            String schemaPattern,
            String table,
            String targetType) throws SQLException {
        Map<String, TargetColumn> columns = new LinkedHashMap<>();
        try (ResultSet resultSet = metaData.getColumns(catalog, schemaPattern, table, "%")) {
            while (resultSet.next()) {
                if (!table.equals(resultSet.getString("TABLE_NAME"))) {
                    continue;
                }
                String schemaName = resultSet.getString("TABLE_SCHEM");
                if (!CollectionSqlSupport.MYSQL.equals(targetType)
                        && schemaPattern != null
                        && schemaName != null
                        && !schemaPattern.equals(schemaName)) {
                    continue;
                }
                String columnName = resultSet.getString("COLUMN_NAME");
                int jdbcType = resultSet.getInt("DATA_TYPE");
                String typeName = resultSet.getString("TYPE_NAME");
                int size = resultSet.getInt("COLUMN_SIZE");
                int digits = resultSet.getInt("DECIMAL_DIGITS");
                if (resultSet.wasNull()) {
                    digits = 0;
                }
                String normalized = dialect(targetType).normalizeType(
                        jdbcType, typeName, size, digits);
                boolean nullable = !"NO".equalsIgnoreCase(resultSet.getString("IS_NULLABLE"));
                String defaultValue = resultSet.getString("COLUMN_DEF");
                boolean autoIncrement = false;
                try {
                    autoIncrement = "YES".equalsIgnoreCase(resultSet.getString("IS_AUTOINCREMENT"));
                } catch (SQLException ignored) {
                    // optional JDBC 4.1 column
                }
                columns.putIfAbsent(
                        columnName,
                        new TargetColumn(columnName, normalized, nullable, defaultValue, autoIncrement));
            }
        }
        return columns;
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

    /**
     * Existing MySQL target tables must be InnoDB: FULL_OVERWRITE and APPEND run
     * DELETE/INSERT inside one JDBC transaction and a non-transactional engine
     * (for example MyISAM) could leave the target empty or half-written after a
     * failure. Unknown engine information fails closed as well.
     */
    static void validateMySqlTargetEngine(String schema, String table, String engine) {
        if (engine != null && "InnoDB".equalsIgnoreCase(engine.trim())) {
            return;
        }
        throw new CollectionExecutionException(
                "MySQL target table " + schema + "." + table + " uses storage engine "
                        + (engine == null || engine.isBlank() ? "unknown" : engine)
                        + "; only InnoDB is supported because FULL_OVERWRITE and APPEND rely on"
                        + " transactional DML");
    }

    private static JdbcDialect dialect(String targetType) {
        if (CollectionSqlSupport.POSTGRESQL.equals(targetType)) {
            return POSTGRES_DIALECT;
        }
        if (CollectionSqlSupport.MYSQL.equals(targetType)) {
            return MYSQL_DIALECT;
        }
        throw new CollectionExecutionException("unsupported target data source type: " + targetType);
    }

    private static boolean stopped(TaskContext context) {
        return context.isCancelled() || context.isTimedOut() || Thread.currentThread().isInterrupted();
    }

    private static String sanitize(Throwable error) {
        if (error instanceof CollectionExecutionException executionException) {
            return truncate(executionException.getMessage(), MAX_ERROR_LENGTH);
        }
        SQLException sqlException = findSqlException(error);
        if (sqlException != null) {
            String state = sqlException.getSQLState();
            return "database operation failed"
                    + (state == null || state.isBlank() ? "" : " (SQLState=" + state + ")");
        }
        if (error instanceof TaskTimeoutException || error instanceof TaskCancelledException) {
            return truncate(error.getMessage(), MAX_ERROR_LENGTH);
        }
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            message = error.getClass().getSimpleName();
        }
        // Defense in depth for unexpected messages: never keep quoted literals.
        message = message
                .replaceAll("'(?:[^']|'')*'", "'***'")
                .replaceAll("\"(?:[^\"]|\"\")*\"", "\"***\"");
        return truncate(message, MAX_ERROR_LENGTH);
    }

    private static SQLException findSqlException(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException sqlException) {
                return sqlException;
            }
            current = current.getCause();
        }
        return null;
    }

    /**
     * @return whether the audit event was persisted. On failure an ERROR line
     *         is written to the task log (persisted in sched_task_run_log) and
     *         the caller marks the run row with {@link #AUDIT_PENDING_MESSAGE};
     *         the data status itself is never rewritten just because auditing
     *         failed.
     */
    private boolean recordAudit(
            TaskContext context,
            UUID collectionId,
            UUID runId,
            String taskCode,
            String status,
            long rowsRead,
            long rowsWritten) {
        try {
            auditService.record(new AuditEvent(
                    truncate("scheduler:" + taskCode, MAX_ACTOR_LENGTH),
                    "GOV_COLLECTION_RUN",
                    "collection_run",
                    runId.toString(),
                    "SUCCEEDED".equals(status) ? AuditResult.SUCCESS : AuditResult.FAILED,
                    null,
                    null,
                    truncate("collectionId=" + collectionId
                            + "; status=" + status
                            + "; rowsRead=" + rowsRead
                            + "; rowsWritten=" + rowsWritten, MAX_DETAIL_LENGTH)));
            return true;
        } catch (RuntimeException exception) {
            // TaskContext ERROR logs are persisted to sched_task_run_log, so the
            // missing audit event stays observable even when audit_log cannot be
            // written. Only the exception class is logged: driver/DB messages may
            // embed values.
            context.logger().error("collection run audit recording failed; audit pending; runId=" + runId
                    + "; status=" + status + "; errorType=" + exception.getClass().getSimpleName());
            return false;
        }
    }

    private static String withAuditPending(String message) {
        if (message == null || message.isBlank()) {
            return AUDIT_PENDING_MESSAGE;
        }
        return truncate(message + " | " + AUDIT_PENDING_MESSAGE, MAX_ERROR_LENGTH);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private record TargetColumn(
            String name,
            String normalizedType,
            boolean nullable,
            String defaultValue,
            boolean autoIncrement) {
    }

    private record TargetTable(
            Map<String, TargetColumn> columns, String schemaName, String tableName) {

        TargetColumn byName(String targetType, String name) {
            for (Map.Entry<String, TargetColumn> entry : columns.entrySet()) {
                if (JdbcIdentifierRules.columnEquals(targetType, entry.getKey(), name)) {
                    return entry.getValue();
                }
            }
            return null;
        }
    }

    private static final class CopyState {

        private long rowsRead;

        private long rowsWritten;
    }

    private static final class CollectionExecutionException extends RuntimeException {

        private CollectionExecutionException(String message) {
            super(message);
        }
    }

    private static final class CopyStoppedException extends RuntimeException {

        private final boolean timedOut;

        private CopyStoppedException(boolean timedOut) {
            super(timedOut ? "collection run timed out" : "collection run cancelled");
            this.timedOut = timedOut;
        }

        private boolean timedOut() {
            return timedOut;
        }
    }
}
