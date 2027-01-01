package io.github.datagenplorix.commonbase.engine.spi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;

/**
 * Internal request handed from the service to a {@link QueryEngine} adapter.
 * It carries the already resolved connection (with the decrypted password) and
 * the effective limits; the adapter must not persist, log or expose it.
 *
 * @param queryId        unique execution id used in error messages and logs
 * @param connection     resolved governance data source connection
 * @param sql            single read-only SQL statement with {@code ?} placeholders
 * @param parameters     positional parameters bound through
 *                       {@link java.sql.PreparedStatement}; the list may
 *                       contain {@code null} for SQL NULL
 * @param timeoutSeconds positive query timeout in seconds
 * @param maxRows        positive maximum number of rows to return
 * @param fetchSize      positive JDBC fetch size
 */
public record QueryExecutionRequest(
        String queryId,
        DataSourceConnection connection,
        String sql,
        List<Object> parameters,
        int timeoutSeconds,
        int maxRows,
        int fetchSize) {

    public QueryExecutionRequest {
        if (queryId == null || queryId.isBlank()) {
            throw new IllegalArgumentException("queryId must not be blank");
        }
        if (connection == null) {
            throw new IllegalArgumentException("connection must not be null");
        }
        if (sql == null) {
            throw new IllegalArgumentException("sql must not be null");
        }
        // Elements may be null: a null positional parameter binds as SQL NULL.
        parameters = parameters == null
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(parameters));
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("timeoutSeconds must be positive");
        }
        if (maxRows <= 0) {
            throw new IllegalArgumentException("maxRows must be positive");
        }
        if (fetchSize <= 0) {
            throw new IllegalArgumentException("fetchSize must be positive");
        }
    }

    @Override
    public String toString() {
        return "QueryExecutionRequest[queryId=" + queryId
                + ", connection=" + connection
                + ", sqlLength=" + sql.length()
                + ", parameterCount=" + parameters.size()
                + ", timeoutSeconds=" + timeoutSeconds
                + ", maxRows=" + maxRows
                + ", fetchSize=" + fetchSize + "]";
    }
}
