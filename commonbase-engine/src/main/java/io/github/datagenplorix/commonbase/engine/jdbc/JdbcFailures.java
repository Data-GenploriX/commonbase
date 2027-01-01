package io.github.datagenplorix.commonbase.engine.jdbc;

import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.Locale;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;

/**
 * Maps JDBC failures to engine error codes and generalized error messages.
 *
 * <p>Driver messages are never copied into the top-level exception message:
 * even after removing credentials and bound parameters, a database error can
 * echo stored data (for example a type-conversion error quoting a value of a
 * MASKed column), SQL text or other sensitive content. The top-level message
 * therefore only contains the generalized failure category plus the SQLState
 * and the driver exception class name. The raw driver exception is attached as
 * a {@link QueryException} cause, whose cause chain is sanitized to the
 * exception type name by {@link QueryException}; the original message is
 * still inspected locally to classify timeouts and missing drivers, but it is
 * never exposed or logged.</p>
 */
final class JdbcFailures {

    private JdbcFailures() {
    }

    static QueryException map(
            String queryId,
            Throwable failure,
            boolean cancelRequested,
            boolean timeoutRequested) {
        if (failure instanceof QueryException queryException) {
            return queryException;
        }
        String rawMessage = failure == null ? null : failure.getMessage();
        String state = sqlState(failure);
        if (failure instanceof SQLTimeoutException) {
            return new QueryException(
                    QueryError.TIMEOUT, summary("query timed out", state, failure), state, queryId, failure);
        }
        if (failure instanceof SQLException sqlException) {
            if (cancelRequested) {
                // A watchdog timeout and an explicit cancel both cancel the
                // statement; only the former is reported as a timeout.
                if (timeoutRequested) {
                    return new QueryException(
                            QueryError.TIMEOUT, summary("query timed out", state, failure),
                            state, queryId, failure);
                }
                return new QueryException(
                        QueryError.CANCELLED, summary("query cancelled", state, failure),
                        state, queryId, failure);
            }
            if ("57014".equals(state)
                    || (!isConnectionFailure(sqlException, state) && looksLikeTimeout(rawMessage))) {
                return new QueryException(
                        QueryError.TIMEOUT, summary("query timed out", state, failure),
                        state, queryId, failure);
            }
            if (looksLikeMissingDriver(rawMessage)) {
                return new QueryException(
                        QueryError.DRIVER_UNAVAILABLE,
                        summary("JDBC driver for target engine is not available", state, failure),
                        state, queryId, failure);
            }
            if (isConnectionFailure(sqlException, state)) {
                return new QueryException(
                        QueryError.CONNECTION_FAILED,
                        summary("could not connect to data source", state, failure),
                        state, queryId, failure);
            }
            return new QueryException(
                    QueryError.EXECUTION_FAILED, summary("query execution failed", state, failure),
                    state, queryId, failure);
        }
        return new QueryException(
                QueryError.EXECUTION_FAILED, summary("query execution failed", state, failure),
                state, queryId, failure);
    }

    /**
     * Builds a diagnostic message without the driver-supplied text: only the
     * generalized category, the SQLState and the exception class name are kept.
     */
    private static String summary(String category, String sqlState, Throwable failure) {
        String exceptionType = failure == null ? "unknown" : failure.getClass().getName();
        StringBuilder message = new StringBuilder(category)
                .append(" [exception=")
                .append(exceptionType);
        if (sqlState != null && !sqlState.isBlank()) {
            message.append(", sqlState=").append(sqlState);
        }
        return message.append(']').toString();
    }

    private static String sqlState(Throwable failure) {
        return failure instanceof SQLException sqlException ? sqlException.getSQLState() : null;
    }

    private static boolean isConnectionFailure(SQLException exception, String state) {
        if (exception instanceof SQLTransientConnectionException
                || exception instanceof SQLNonTransientConnectionException) {
            return true;
        }
        return state != null && state.startsWith("08");
    }

    private static boolean looksLikeTimeout(String message) {
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("timeout")
                || lower.contains("timed out")
                || lower.contains("canceling statement due to statement timeout")
                || lower.contains("query execution was interrupted")
                || lower.contains("max_execution_time");
    }

    private static boolean looksLikeMissingDriver(String message) {
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("no suitable driver");
    }
}
