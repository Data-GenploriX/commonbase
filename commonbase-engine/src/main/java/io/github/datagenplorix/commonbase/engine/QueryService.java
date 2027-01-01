package io.github.datagenplorix.commonbase.engine;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.engine.export.CsvFormat;
import io.github.datagenplorix.commonbase.engine.mask.MaskPlan;
import io.github.datagenplorix.commonbase.engine.mask.MaskingRowStream;
import io.github.datagenplorix.commonbase.engine.mask.MaskingStrategies;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngine;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngineRegistry;
import io.github.datagenplorix.commonbase.engine.spi.QueryExecutionRequest;
import io.github.datagenplorix.commonbase.engine.sql.SqlStatementValidator;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnectionResolver;
import io.github.datagenplorix.commonbase.governance.source.DataSourceUnavailableException;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.policy.MaskType;
import io.github.datagenplorix.commonbase.system.policy.PermissionDecision;
import io.github.datagenplorix.commonbase.system.policy.PermissionEvaluator;
import io.github.datagenplorix.commonbase.system.policy.PolicyEffect;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * Entry point used by business modules (Phase 6 analytics) to execute
 * read-only queries and stream CSV exports.
 *
 * <p>Responsibilities: resolving the governance data source connection, SQL
 * validation, column-level policy evaluation and masking, engine dispatch,
 * resource ownership and auditing. The engine never exposes arbitrary SQL over
 * REST and never returns connection credentials.</p>
 *
 * <p>Audit detail contains only summaries (source id/type, column counts, row
 * counts, masked column counts, error code); it never contains SQL text, bound
 * parameter values, passwords or result values.</p>
 */
@Service
public class QueryService {

    private static final String AUDIT_RESOURCE_TYPE = "data_source";
    private static final Logger LOGGER = LoggerFactory.getLogger(QueryService.class);

    private final DataSourceConnectionResolver connectionResolver;
    private final QueryEngineRegistry engineRegistry;
    private final PermissionEvaluator permissionEvaluator;
    private final MaskingStrategies maskingStrategies;
    private final AuditService auditService;
    private final QueryProperties properties;

    public QueryService(
            DataSourceConnectionResolver connectionResolver,
            QueryEngineRegistry engineRegistry,
            PermissionEvaluator permissionEvaluator,
            MaskingStrategies maskingStrategies,
            AuditService auditService,
            QueryProperties properties) {
        this.connectionResolver = connectionResolver;
        this.engineRegistry = engineRegistry;
        this.permissionEvaluator = permissionEvaluator;
        this.maskingStrategies = maskingStrategies;
        this.auditService = auditService;
        if (properties == null) {
            throw new IllegalArgumentException("properties must not be null");
        }
        properties.validate();
        this.properties = properties;
    }

    /**
     * Starts a read-only query. Column permissions are evaluated against
     * {@link QuerySecurityContext#action()}; denied columns fail with
     * {@link QueryError#PERMISSION_DENIED} before any connection is opened, and
     * masked columns are masked in the returned row stream.
     *
     * @throws QueryException when the request, SQL, data source, policy or
     *                        engine rejects the query
     */
    public QueryHandle execute(
            QueryRequest request, QuerySecurityContext security, AuditContext auditContext) {
        if (request == null) {
            throw new QueryException(QueryError.INVALID_REQUEST, "query request must not be null");
        }
        if (security == null) {
            throw new QueryException(QueryError.INVALID_REQUEST, "query security context must not be null");
        }
        AuditContext audit = effectiveAudit(auditContext, security.username());
        QueryAction action = security.action() == null ? QueryAction.QUERY : security.action();
        PreparedQuery prepared = prepare(request, security, audit, action);
        return new AuditedQueryHandle(prepared, audit);
    }

    /**
     * Streams the query result as UTF-8 CSV with a header record. The export is
     * always evaluated with {@link QueryAction#EXPORT} regardless of the action
     * carried by the security context, so a query permission can never be
     * reused to bypass an export policy. Values are masked exactly like in the
     * query stream and no temporary file is created.
     *
     * @throws QueryException when the query, policy or CSV write fails
     */
    public void exportCsv(
            QueryRequest request,
            QuerySecurityContext security,
            AuditContext auditContext,
            OutputStream output) {
        if (request == null) {
            throw new QueryException(QueryError.INVALID_REQUEST, "query request must not be null");
        }
        if (security == null) {
            throw new QueryException(QueryError.INVALID_REQUEST, "query security context must not be null");
        }
        if (output == null) {
            throw new QueryException(QueryError.INVALID_REQUEST, "output stream must not be null");
        }
        AuditContext audit = effectiveAudit(auditContext, security.username());
        PreparedQuery prepared = prepare(request, security, audit, QueryAction.EXPORT);
        long rows = 0;
        int columns = 0;
        int maskedColumns = 0;
        boolean truncated = false;
        try {
            QueryResult raw = prepared.handle.awaitResult();
            MaskPlan plan;
            try {
                plan = MaskPlan.resolve(raw.columns(), prepared.masksByOutputName, maskingStrategies);
            } catch (RuntimeException exception) {
                raw.close();
                throw exception;
            }
            columns = plan.columns().size();
            maskedColumns = plan.maskedColumnCount();
            try (RowStream stream = new MaskingRowStream(raw.rows(), plan.strategiesByColumn())) {
                Writer writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
                CsvFormat.writeHeader(writer, plan.columns().stream().map(ResultColumn::name).toList());
                Object[] row;
                while ((row = stream.next()) != null) {
                    CsvFormat.writeRow(writer, row);
                    rows++;
                }
                truncated = stream.truncated();
                writer.flush();
            }
        } catch (QueryException exception) {
            prepared.handle.close();
            auditFailure(audit, QueryAction.EXPORT, prepared.sourceId, prepared.sourceType,
                    prepared.queryId, exception.code(), exception.sqlState(), rows);
            throw exception;
        } catch (IOException exception) {
            prepared.handle.close();
            QueryException failure = new QueryException(
                    QueryError.EXPORT_FAILED, "failed to write CSV export", null, prepared.queryId, exception);
            auditFailure(audit, QueryAction.EXPORT, prepared.sourceId, prepared.sourceType,
                    prepared.queryId, failure.code(), null, rows);
            throw failure;
        } catch (RuntimeException exception) {
            prepared.handle.close();
            QueryException failure = exception instanceof QueryException queryException
                    ? queryException
                    : new QueryException(QueryError.EXECUTION_FAILED, "CSV export failed",
                            null, prepared.queryId, exception);
            auditFailure(audit, QueryAction.EXPORT, prepared.sourceId, prepared.sourceType,
                    prepared.queryId, failure.code(), failure.sqlState(), rows);
            throw failure;
        }
        prepared.handle.close();
        auditService.record(auditEvent(
                audit,
                "EXPORT",
                prepared.sourceId,
                AuditResult.SUCCESS,
                "queryId=" + prepared.queryId
                        + "; sourceId=" + prepared.sourceId
                        + "; sourceType=" + prepared.sourceType
                        + "; columns=" + columns
                        + "; maskedColumns=" + maskedColumns
                        + "; rows=" + rows
                        + "; truncated=" + truncated));
    }

    /**
     * Shared preparation: resolve the connection, validate the SQL, evaluate
     * column permissions, apply limits and start the engine. Any failure is
     * audited once with the operation action.
     */
    private PreparedQuery prepare(
            QueryRequest request,
            QuerySecurityContext security,
            AuditContext audit,
            QueryAction action) {
        String queryId = UUID.randomUUID().toString();
        long sourceId = request.dataSourceId();
        String sourceType = "UNKNOWN";
        try {
            DataSourceConnection connection;
            try {
                connection = connectionResolver.resolve(sourceId);
            } catch (NotFoundException exception) {
                throw new QueryException(
                        QueryError.DATA_SOURCE_UNAVAILABLE, "data source not found: " + sourceId, exception);
            } catch (DataSourceUnavailableException exception) {
                throw new QueryException(
                        QueryError.DATA_SOURCE_UNAVAILABLE,
                        QueryException.sanitizeMessage(exception.getMessage()),
                        exception);
            }
            sourceType = connection.sourceType();
            QueryEngine engine = engineRegistry.require(sourceType);
            SqlStatementValidator.validate(
                    request.sql(),
                    engine.capabilities().dialect(),
                    engine.capabilities().allowedStatements(),
                    properties.getMaxSqlLength());
            int timeoutSeconds = resolveTimeout(request.timeoutSeconds());
            int maxRows = resolveMaxRows(request.maxRows());
            Map<String, MaskType> masksByOutputName = evaluatePolicy(
                    request.columnBindings(), security.username(), action, audit,
                    sourceId, sourceType, queryId);
            QueryExecutionRequest executionRequest = new QueryExecutionRequest(
                    queryId,
                    connection,
                    request.sql(),
                    request.parameters(),
                    timeoutSeconds,
                    maxRows,
                    properties.getFetchSize());
            QueryHandle handle = engine.execute(executionRequest);
            return new PreparedQuery(
                    queryId, sourceId, sourceType, handle, masksByOutputName, action);
        } catch (QueryException exception) {
            auditFailure(audit, action, sourceId, sourceType, queryId,
                    exception.code(), exception.sqlState(), 0);
            throw exception;
        } catch (RuntimeException exception) {
            QueryException failure = new QueryException(
                    QueryError.EXECUTION_FAILED, "query preparation failed", null, queryId, exception);
            auditFailure(audit, action, sourceId, sourceType, queryId,
                    failure.code(), null, 0);
            throw failure;
        }
    }

    /**
     * Evaluates every binding against the column-level policy evaluator. Any
     * {@code DENY} rejects the whole query (before execution and before any
     * masking is applied); {@code MASK} decisions are collected per output
     * name, with {@code NULL} stronger than {@code PARTIAL}.
     *
     * <p>A {@code MASK} binding whose {@code outputName} is {@code null} refers
     * to a column that is only used in the SQL (filter, join) and is not part
     * of the result; there is no value to mask, the decision is still audited
     * ({@code maskedBindings} counts it, {@code maskedColumns} does not).</p>
     */
    private Map<String, MaskType> evaluatePolicy(
            List<QueryColumnBinding> bindings,
            String username,
            QueryAction action,
            AuditContext audit,
            long sourceId,
            String sourceType,
            String queryId) {
        Map<String, MaskType> masksByOutputName = new LinkedHashMap<>();
        List<String> deniedColumnIds = new ArrayList<>();
        Set<MaskType> maskTypes = new LinkedHashSet<>();
        int maskedBindings = 0;
        for (QueryColumnBinding binding : bindings) {
            PermissionDecision decision;
            try {
                decision = permissionEvaluator.evaluate(username, action.name(), binding.resourcePath());
            } catch (QueryException exception) {
                throw exception;
            } catch (RuntimeException exception) {
                throw new QueryException(
                        QueryError.EXECUTION_FAILED, "column permission evaluation failed",
                        null, queryId, exception);
            }
            if (decision.effect() == PolicyEffect.DENY) {
                deniedColumnIds.add(binding.columnId());
                continue;
            }
            if (decision.effect() == PolicyEffect.MASK) {
                MaskType maskType = decision.maskType();
                if (maskType == null) {
                    throw new QueryException(
                            QueryError.MASKING_FAILED,
                            "mask policy for column " + binding.columnId() + " has no mask type",
                            null, queryId, null);
                }
                // Fail explicitly (never silently allow) when no strategy is
                // registered for the mask type.
                maskingStrategies.require(maskType);
                maskTypes.add(maskType);
                maskedBindings++;
                if (binding.outputName() != null) {
                    masksByOutputName.merge(binding.outputName(), maskType, MaskingStrategies::stronger);
                }
            }
        }
        if (!deniedColumnIds.isEmpty()) {
            String columnIds = String.join(",", deniedColumnIds);
            if (columnIds.length() > 512) {
                columnIds = columnIds.substring(0, 512);
            }
            auditService.record(auditEvent(
                    audit,
                    "POLICY_DENY",
                    sourceId,
                    AuditResult.DENIED,
                    "queryId=" + queryId
                            + "; sourceId=" + sourceId
                            + "; sourceType=" + sourceType
                            + "; action=" + action.name()
                            + "; deniedColumns=" + deniedColumnIds.size()
                            + "; columnIds=" + columnIds));
            throw new QueryException(
                    QueryError.PERMISSION_DENIED,
                    "column access denied: " + columnIds,
                    null, queryId, null);
        }
        if (maskedBindings > 0) {
            auditService.record(auditEvent(
                    audit,
                    "POLICY_MASK",
                    sourceId,
                    AuditResult.SUCCESS,
                    "queryId=" + queryId
                            + "; sourceId=" + sourceId
                            + "; sourceType=" + sourceType
                            + "; action=" + action.name()
                            + "; maskedBindings=" + maskedBindings
                            + "; maskedColumns=" + masksByOutputName.size()
                            + "; maskTypes=" + String.join(",", maskTypes.stream().map(Enum::name).toList())));
        }
        return masksByOutputName;
    }

    private int resolveTimeout(Integer requested) {
        int value = requested == null ? properties.getQueryTimeoutSeconds() : requested;
        if (value <= 0) {
            throw new QueryException(QueryError.INVALID_REQUEST, "timeoutSeconds must be positive");
        }
        return Math.min(value, properties.getMaxQueryTimeoutSeconds());
    }

    private int resolveMaxRows(Integer requested) {
        int value = requested == null ? properties.getMaxRows() : requested;
        if (value <= 0) {
            throw new QueryException(QueryError.INVALID_REQUEST, "maxRows must be positive");
        }
        return Math.min(value, properties.getMaxRows());
    }

    /**
     * Builds the audit context for a query. The audit actor is always the
     * authenticated {@code security.username()} (the same principal used for
     * column permission evaluation); a mismatching {@code AuditContext.actor}
     * is ignored so audit records can never be attributed to another user.
     * IP, request id and the admin flag are preserved.
     */
    private static AuditContext effectiveAudit(AuditContext auditContext, String username) {
        if (auditContext == null) {
            return AuditContext.system(username);
        }
        if (username.equals(auditContext.actor())) {
            return auditContext;
        }
        return new AuditContext(username, auditContext.ip(), auditContext.requestId(), auditContext.admin());
    }

    private AuditEvent auditEvent(
            AuditContext audit, String action, long sourceId, AuditResult result, String detail) {
        return new AuditEvent(
                audit.actor(),
                action,
                AUDIT_RESOURCE_TYPE,
                String.valueOf(sourceId),
                result,
                audit.requestId(),
                audit.ip(),
                detail);
    }

    private void auditFailure(
            AuditContext audit,
            QueryAction action,
            long sourceId,
            String sourceType,
            String queryId,
            QueryError error,
            String sqlState,
            long rows) {
        auditService.record(auditFailureEvent(
                audit, action, sourceId, sourceType, queryId, error, sqlState, rows));
    }

    private AuditEvent auditFailureEvent(
            AuditContext audit,
            QueryAction action,
            long sourceId,
            String sourceType,
            String queryId,
            QueryError error,
            String sqlState,
            long rows) {
        return auditEvent(
                audit,
                action.name(),
                sourceId,
                AuditResult.FAILED,
                "queryId=" + queryId
                        + "; sourceId=" + sourceId
                        + "; sourceType=" + sourceType
                        + "; error=" + error.name()
                        + (sqlState == null || sqlState.isBlank() ? "" : "; sqlState=" + sqlState)
                        + "; rows=" + rows);
    }

    private record PreparedQuery(
            String queryId,
            long sourceId,
            String sourceType,
            QueryHandle handle,
            Map<String, MaskType> masksByOutputName,
            QueryAction action) {
    }

    /**
     * Handle returned from {@link #execute}: wraps the engine handle, applies
     * masking to the stream and records the final QUERY audit when the result
     * is consumed, fails, is cancelled or is closed.
     */
    private final class AuditedQueryHandle implements QueryHandle {

        private final PreparedQuery prepared;
        private final AuditContext audit;
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile QueryResult result;
        private volatile long rowsRead;
        private volatile int columnCount;
        private volatile int maskedColumnCount;
        private volatile boolean truncated;

        private AuditedQueryHandle(PreparedQuery prepared, AuditContext audit) {
            this.prepared = prepared;
            this.audit = audit;
        }

        @Override
        public String queryId() {
            return prepared.queryId;
        }

        @Override
        public QueryResult awaitResult() {
            QueryResult current = result;
            if (current != null) {
                return current;
            }
            try {
                QueryResult raw = prepared.handle.awaitResult();
                // Only one wrapper may exist for the shared underlying stream.
                // Build and publish it inside the lock; a concurrent caller that
                // loses the race reuses the published wrapper and must never
                // close its own wrapper (closing it would close the shared raw
                // stream while the winner is reading it).
                synchronized (this) {
                    if (result != null) {
                        return result;
                    }
                    MaskPlan plan = MaskPlan.resolve(
                            raw.columns(), prepared.masksByOutputName, maskingStrategies);
                    columnCount = plan.columns().size();
                    maskedColumnCount = plan.maskedColumnCount();
                    RowStream masking = new MaskingRowStream(raw.rows(), plan.strategiesByColumn());
                    RowStream auditing = new AuditingRowStream(masking, columnCount);
                    QueryResult wrapped = new QueryResult(plan.columns(), auditing);
                    result = wrapped;
                    return wrapped;
                }
            } catch (QueryException exception) {
                if (result == null) {
                    finishFailure(exception.code(), exception.sqlState());
                }
                throw exception;
            } catch (RuntimeException exception) {
                QueryException failure = exception instanceof QueryException queryException
                        ? queryException
                        : new QueryException(
                                QueryError.EXECUTION_FAILED, "query execution failed",
                                null, prepared.queryId, exception);
                if (result == null) {
                    // A concurrent caller may already have published the result
                    // and own the shared stream; this caller must not close or
                    // fail it in that case.
                    finishFailure(failure.code(), failure.sqlState());
                }
                throw failure;
            }
        }

        @Override
        public QueryResult result() {
            return awaitResult();
        }

        @Override
        public boolean isDone() {
            return prepared.handle.isDone();
        }

        @Override
        public void cancel() {
            cancelled.set(true);
            prepared.handle.cancel();
            finishFailure(QueryError.CANCELLED, null);
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                QueryResult current = result;
                if (current != null) {
                    current.close();
                    return;
                }
                prepared.handle.close();
                finishFailure(QueryError.CANCELLED, null);
            } catch (RuntimeException exception) {
                // close() must never throw, including when the audit store fails.
                LOGGER.warn("query {} close failed: {}", prepared.queryId, exception.getClass().getSimpleName());
            }
        }

        private void finishSuccess(boolean completed) {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            safeRecord(new AuditEvent(
                    audit.actor(),
                    prepared.action.name(),
                    AUDIT_RESOURCE_TYPE,
                    String.valueOf(prepared.sourceId),
                    AuditResult.SUCCESS,
                    audit.requestId(),
                    audit.ip(),
                    "queryId=" + prepared.queryId
                            + "; sourceId=" + prepared.sourceId
                            + "; sourceType=" + prepared.sourceType
                            + "; columns=" + columnCount
                            + "; maskedColumns=" + maskedColumnCount
                            + "; rows=" + rowsRead
                            + "; completed=" + completed
                            + "; truncated=" + truncated));
            prepared.handle.close();
        }

        private void finishFailure(QueryError error, String sqlState) {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            safeRecord(auditFailureEvent(
                    audit, prepared.action, prepared.sourceId, prepared.sourceType,
                    prepared.queryId, error, sqlState, rowsRead));
            prepared.handle.close();
        }

        /**
         * Finalization audits are best effort: a failing audit store must not
         * turn a successful query (or a clean close) into an exception. Only
         * the action, query id and exception type are logged.
         */
        private void safeRecord(AuditEvent event) {
            try {
                auditService.record(event);
            } catch (RuntimeException exception) {
                LOGGER.warn("failed to record {} audit for query {}: {}",
                        event.action(), prepared.queryId, exception.getClass().getSimpleName());
            }
        }

        private final class AuditingRowStream implements RowStream {

            private final RowStream delegate;
            private volatile boolean streamClosed;
            private long rows;

            private AuditingRowStream(RowStream delegate, int columnCount) {
                this.delegate = delegate;
            }

            @Override
            public Object[] next() {
                if (streamClosed) {
                    return null;
                }
                try {
                    Object[] row = delegate.next();
                    if (row == null) {
                        rowsRead = rows;
                        truncated = delegate.truncated();
                        finishSuccess(true);
                        closeDelegate();
                        return null;
                    }
                    rows++;
                    rowsRead = rows;
                    return row;
                } catch (QueryException exception) {
                    rowsRead = rows;
                    finishFailure(exception.code(), exception.sqlState());
                    closeDelegate();
                    throw exception;
                } catch (RuntimeException exception) {
                    rowsRead = rows;
                    QueryException failure = exception instanceof QueryException queryException
                            ? queryException
                            : new QueryException(
                                    QueryError.EXECUTION_FAILED, "failed to read query result",
                                    null, prepared.queryId, exception);
                    finishFailure(failure.code(), failure.sqlState());
                    closeDelegate();
                    throw failure;
                }
            }

            @Override
            public boolean isClosed() {
                return streamClosed || delegate.isClosed();
            }

            @Override
            public boolean truncated() {
                return delegate.truncated();
            }

            @Override
            public void close() {
                if (streamClosed) {
                    return;
                }
                streamClosed = true;
                rowsRead = rows;
                truncated = delegate.truncated();
                if (!finished.get()) {
                    if (cancelled.get()) {
                        finishFailure(QueryError.CANCELLED, null);
                    } else {
                        finishSuccess(false);
                    }
                }
                closeDelegate();
            }

            private void closeDelegate() {
                streamClosed = true;
                delegate.close();
            }
        }
    }
}
