package io.github.datagenplorix.commonbase.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable request to execute one read-only SQL statement against a governance
 * data source.
 *
 * @param dataSourceId   governance data source id
 * @param sql            SQL text with {@code ?} placeholders
 * @param parameters     positional JDBC parameters bound through
 *                       {@link java.sql.PreparedStatement}; never concatenated;
 *                       the list may contain {@code null} for SQL NULL
 * @param timeoutSeconds query timeout; {@code null} uses the configured default
 * @param maxRows        maximum rows returned; {@code null} uses the configured
 *                       default (and the configured maximum always caps it)
 * @param columnBindings governed columns referenced by the query; evaluated
 *                       against data permission policies before execution
 */
public record QueryRequest(
        long dataSourceId,
        String sql,
        List<Object> parameters,
        Integer timeoutSeconds,
        Integer maxRows,
        List<QueryColumnBinding> columnBindings) {

    public QueryRequest {
        if (dataSourceId <= 0) {
            throw new IllegalArgumentException("dataSourceId must be positive");
        }
        if (sql == null) {
            throw new IllegalArgumentException("sql must not be null");
        }
        // Elements may be null: a null positional parameter binds as SQL NULL.
        parameters = parameters == null
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(parameters));
        columnBindings = columnBindings == null ? List.of() : List.copyOf(columnBindings);
        for (QueryColumnBinding binding : columnBindings) {
            if (binding == null) {
                throw new IllegalArgumentException("columnBindings must not contain null");
            }
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Mutable builder for callers that assemble requests from analytics code. */
    public static final class Builder {

        private long dataSourceId;
        private String sql;
        private final List<Object> parameters = new ArrayList<>();
        private Integer timeoutSeconds;
        private Integer maxRows;
        private final List<QueryColumnBinding> columnBindings = new ArrayList<>();

        private Builder() {
        }

        public Builder dataSourceId(long dataSourceId) {
            this.dataSourceId = dataSourceId;
            return this;
        }

        public Builder sql(String sql) {
            this.sql = sql;
            return this;
        }

        public Builder parameter(Object parameter) {
            this.parameters.add(parameter);
            return this;
        }

        public Builder parameters(List<?> values) {
            if (values != null) {
                this.parameters.addAll(values);
            }
            return this;
        }

        public Builder timeoutSeconds(Integer timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
            return this;
        }

        public Builder maxRows(Integer maxRows) {
            this.maxRows = maxRows;
            return this;
        }

        public Builder columnBinding(QueryColumnBinding binding) {
            this.columnBindings.add(binding);
            return this;
        }

        public Builder columnBindings(List<QueryColumnBinding> bindings) {
            if (bindings != null) {
                this.columnBindings.addAll(bindings);
            }
            return this;
        }

        public QueryRequest build() {
            return new QueryRequest(
                    dataSourceId, sql, parameters, timeoutSeconds, maxRows, columnBindings);
        }
    }
}
