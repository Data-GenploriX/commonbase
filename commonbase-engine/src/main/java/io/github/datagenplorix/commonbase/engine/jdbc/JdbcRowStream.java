package io.github.datagenplorix.commonbase.engine.jdbc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.engine.RowStream;

/**
 * Lazy row stream over a JDBC {@link ResultSet}. It enforces the row limit
 * (and records whether the result was truncated), maps driver failures to
 * engine errors and owns closing the result set, statement and connection.
 * Exhaustion, failure, cancellation and an explicit {@link #close()} all
 * release the resources.
 */
final class JdbcRowStream implements RowStream {

    private final ResultSet resultSet;
    private final PreparedStatement statement;
    private final Connection connection;
    private final int maxRows;
    private final int columnCount;
    private final AtomicBoolean cancelRequested;
    private final AtomicBoolean timeoutRequested;
    private final String queryId;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private long rowsRead;
    private volatile boolean truncated;

    JdbcRowStream(
            ResultSet resultSet,
            PreparedStatement statement,
            Connection connection,
            int maxRows,
            int columnCount,
            AtomicBoolean cancelRequested,
            AtomicBoolean timeoutRequested,
            String queryId) {
        this.resultSet = resultSet;
        this.statement = statement;
        this.connection = connection;
        this.maxRows = maxRows;
        this.columnCount = columnCount;
        this.cancelRequested = cancelRequested;
        this.timeoutRequested = timeoutRequested;
        this.queryId = queryId;
    }

    @Override
    public Object[] next() {
        if (cancelRequested.get()) {
            close();
            throw cancellationFailure();
        }
        if (closed.get()) {
            return null;
        }
        try {
            if (rowsRead >= maxRows) {
                // Probe one more row so an exact fit (maxRows rows returned and
                // nothing left) is not reported as truncated.
                if (resultSet.next()) {
                    truncated = true;
                }
                close();
                return null;
            }
            if (!resultSet.next()) {
                close();
                return null;
            }
            Object[] row = new Object[columnCount];
            for (int index = 0; index < columnCount; index++) {
                row[index] = resultSet.getObject(index + 1);
            }
            rowsRead++;
            return row;
        } catch (SQLException exception) {
            close();
            throw JdbcFailures.map(
                    queryId,
                    exception,
                    cancelRequested.get(),
                    timeoutRequested.get());
        } catch (RuntimeException exception) {
            close();
            throw JdbcFailures.map(
                    queryId,
                    exception,
                    cancelRequested.get(),
                    timeoutRequested.get());
        }
    }

    private QueryException cancellationFailure() {
        if (timeoutRequested.get()) {
            return new QueryException(QueryError.TIMEOUT, "query timed out", null, queryId, null);
        }
        return new QueryException(QueryError.CANCELLED, "query cancelled", null, queryId, null);
    }

    @Override
    public boolean isClosed() {
        return closed.get();
    }

    @Override
    public boolean truncated() {
        return truncated;
    }

    long rowsRead() {
        return rowsRead;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            closeQuietly(resultSet);
            closeQuietly(statement);
            closeQuietly(connection);
        }
    }

    static void closeQuietly(AutoCloseable resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception ignored) {
            // Closing must never mask the original failure.
        }
    }
}
