package io.github.datagenplorix.commonbase.engine;

import java.util.List;

/**
 * Result of a query: column metadata plus the lazy row stream. Closing the
 * result closes the stream (and therefore the underlying JDBC resources).
 */
public record QueryResult(List<ResultColumn> columns, RowStream rows) implements AutoCloseable {

    public QueryResult {
        if (columns == null) {
            throw new IllegalArgumentException("columns must not be null");
        }
        if (rows == null) {
            throw new IllegalArgumentException("rows must not be null");
        }
        columns = List.copyOf(columns);
    }

    public List<String> columnNames() {
        return columns.stream().map(ResultColumn::name).toList();
    }

    @Override
    public void close() {
        rows.close();
    }
}
