package io.github.datagenplorix.commonbase.engine.jdbc;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.engine.QueryHandle;
import io.github.datagenplorix.commonbase.engine.QueryResult;
import io.github.datagenplorix.commonbase.engine.ResultColumn;
import io.github.datagenplorix.commonbase.engine.spi.QueryExecutionRequest;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;

/**
 * One JDBC query execution. The statement runs on a virtual thread so that
 * {@link #cancel()} and {@link #close()} can interrupt long running statements
 * while the caller waits in {@link #awaitResult()}.
 *
 * <p>All JDBC resources (connection, statement, result set) are owned by this
 * handle and released exactly once by the row stream, the failure path or
 * {@link #close()}. Cancelling first calls {@code Statement.cancel()} and then
 * releases the resources.</p>
 *
 * <p>A watchdog virtual thread enforces {@code timeoutSeconds} independently of
 * the driver: when the timeout elapses and the query has not completed (or its
 * row stream is still open), the handle marks the timeout, cancels the
 * statement and fails the result with {@link QueryError#TIMEOUT}. This backs
 * the timeout capability even when {@code Statement.setQueryTimeout} is not
 * supported by the driver.</p>
 */
final class JdbcQueryHandle implements QueryHandle {

    private static final long WATCHDOG_POLL_MILLIS = 20L;

    private final String queryId;
    private final Object lock = new Object();
    private final CompletableFuture<QueryResult> resultFuture = new CompletableFuture<>();
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private final AtomicBoolean timeoutRequested = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile JdbcQueryEngine engine;
    private volatile QueryExecutionRequest request;
    private volatile Connection connection;
    private volatile PreparedStatement statement;
    private volatile JdbcRowStream rowStream;

    JdbcQueryHandle(String queryId) {
        this.queryId = Objects.requireNonNull(queryId, "queryId must not be null");
    }

    void start(JdbcQueryEngine engine, QueryExecutionRequest request) {
        this.engine = engine;
        this.request = request;
        Thread.ofVirtual()
                .name("commonbase-query-" + queryId)
                .start(this::run);
        Thread.ofVirtual()
                .name("commonbase-query-watchdog-" + queryId)
                .start(() -> watch(request.timeoutSeconds()));
    }

    @Override
    public String queryId() {
        return queryId;
    }

    private void watch(int timeoutSeconds) {
        long deadlineNanos = System.nanoTime() + timeoutSeconds * 1_000_000_000L;
        try {
            while (true) {
                if (closed.get() || resultFuture.isCompletedExceptionally()) {
                    return;
                }
                JdbcRowStream stream = rowStream;
                if (resultFuture.isDone() && (stream == null || stream.isClosed())) {
                    return;
                }
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    break;
                }
                long sleepMillis = Math.max(1L, Math.min(WATCHDOG_POLL_MILLIS, remainingNanos / 1_000_000L));
                Thread.sleep(sleepMillis);
            }
            synchronized (lock) {
                if (closed.get() || resultFuture.isCompletedExceptionally()) {
                    return;
                }
                JdbcRowStream stream = rowStream;
                if (resultFuture.isDone() && (stream == null || stream.isClosed())) {
                    return;
                }
                timeoutRequested.set(true);
            }
            cancelInternal(true);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private void run() {
        QueryExecutionRequest currentRequest = this.request;
        JdbcQueryEngine currentEngine = this.engine;
        DataSourceConnection sourceConnection = currentRequest.connection();
        String password = sourceConnection.password();
        List<Object> parameters = currentRequest.parameters();
        try {
            if (cancelRequested.get() || closed.get()) {
                throw cancelled();
            }
            String jdbcUrl = currentEngine.adjustJdbcUrl(sourceConnection.jdbcUrl());
            // The login timeout is intentionally not changed through
            // DriverManager: it is a process-wide JVM setting and a query must
            // never leak its timeout (or restore an older value over a newer
            // one) into unrelated connections. PostgreSQL and MySQL carry the
            // connect timeout in the JDBC URL (adjustJdbcUrl); big-data
            // drivers rely on their own URL/profile settings and the query
            // watchdog.
            Connection opened = DriverManager.getConnection(
                    jdbcUrl, sourceConnection.username(), password);
            synchronized (lock) {
                if (cancelRequested.get() || closed.get()) {
                    JdbcRowStream.closeQuietly(opened);
                    throw cancelled();
                }
                this.connection = opened;
            }
            currentEngine.configureConnection(opened);
            PreparedStatement prepared = opened.prepareStatement(
                    currentRequest.sql(), ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
            synchronized (lock) {
                if (cancelRequested.get() || closed.get()) {
                    JdbcRowStream.closeQuietly(prepared);
                    JdbcRowStream.closeQuietly(opened);
                    throw cancelled();
                }
                this.statement = prepared;
            }
            currentEngine.configureStatement(prepared, currentRequest);
            for (int index = 0; index < parameters.size(); index++) {
                prepared.setObject(index + 1, parameters.get(index));
            }
            ResultSet resultSet = prepared.executeQuery();
            List<ResultColumn> columns = readColumns(resultSet);
            JdbcRowStream stream = new JdbcRowStream(
                    resultSet,
                    prepared,
                    opened,
                    currentRequest.maxRows(),
                    columns.size(),
                    cancelRequested,
                    timeoutRequested,
                    queryId);
            synchronized (lock) {
                if (cancelRequested.get() || closed.get()) {
                    stream.close();
                    throw cancelled();
                }
                this.rowStream = stream;
            }
            if (!resultFuture.complete(new QueryResult(columns, stream))) {
                // cancel()/close()/watchdog already completed the future; free the stream.
                stream.close();
            }
        } catch (Throwable failure) {
            QueryException mapped = JdbcFailures.map(
                    queryId,
                    failure,
                    cancelRequested.get() || closed.get(),
                    timeoutRequested.get());
            closeResourcesQuietly();
            resultFuture.completeExceptionally(mapped);
        }
    }

    private static List<ResultColumn> readColumns(ResultSet resultSet) throws SQLException {
        ResultSetMetaData metaData = resultSet.getMetaData();
        int columnCount = metaData.getColumnCount();
        List<ResultColumn> columns = new ArrayList<>(columnCount);
        for (int index = 1; index <= columnCount; index++) {
            String label = metaData.getColumnLabel(index);
            if (label == null || label.isBlank()) {
                label = metaData.getColumnName(index);
            }
            columns.add(new ResultColumn(
                    label,
                    metaData.getColumnTypeName(index),
                    metaData.getColumnType(index),
                    false));
        }
        return columns;
    }

    @Override
    public QueryResult awaitResult() {
        try {
            return resultFuture.get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            cancel();
            throw cancelled();
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof QueryException queryException) {
                throw queryException;
            }
            throw JdbcFailures.map(queryId, cause, cancelRequested.get(), timeoutRequested.get());
        } catch (java.util.concurrent.CancellationException exception) {
            throw cancelled();
        }
    }

    @Override
    public QueryResult result() {
        return awaitResult();
    }

    @Override
    public boolean isDone() {
        return resultFuture.isDone();
    }

    @Override
    public void cancel() {
        cancelInternal(false);
    }

    private void cancelInternal(boolean timeout) {
        cancelRequested.set(true);
        PreparedStatement prepared;
        JdbcRowStream stream;
        synchronized (lock) {
            prepared = this.statement;
            stream = this.rowStream;
        }
        if (prepared != null) {
            try {
                prepared.cancel();
            } catch (SQLException ignored) {
                // The statement may already be closed or the driver may not
                // support cancellation; the failure is reported through the
                // result future below.
            }
        }
        if (stream != null) {
            stream.close();
        }
        if (!resultFuture.isDone()) {
            resultFuture.completeExceptionally(timeout ? timedOut() : cancelled());
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        cancelRequested.set(true);
        PreparedStatement prepared;
        JdbcRowStream stream;
        synchronized (lock) {
            prepared = this.statement;
            stream = this.rowStream;
        }
        if (prepared != null) {
            try {
                prepared.cancel();
            } catch (SQLException ignored) {
                // Closing must not throw.
            }
        }
        if (stream != null) {
            stream.close();
        }
        closeResourcesQuietly();
        if (!resultFuture.isDone()) {
            resultFuture.completeExceptionally(cancelled());
        }
    }

    private void closeResourcesQuietly() {
        JdbcRowStream stream;
        PreparedStatement prepared;
        Connection currentConnection;
        synchronized (lock) {
            stream = this.rowStream;
            prepared = this.statement;
            currentConnection = this.connection;
            this.statement = null;
            this.connection = null;
        }
        if (stream != null) {
            stream.close();
        } else {
            JdbcRowStream.closeQuietly(prepared);
            JdbcRowStream.closeQuietly(currentConnection);
        }
    }

    private QueryException cancelled() {
        return new QueryException(QueryError.CANCELLED, "query cancelled", null, queryId, null);
    }

    private QueryException timedOut() {
        return new QueryException(QueryError.TIMEOUT, "query timed out", null, queryId, null);
    }
}
