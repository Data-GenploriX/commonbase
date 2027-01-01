package io.github.datagenplorix.commonbase.engine.mask;

import java.util.Map;

import io.github.datagenplorix.commonbase.engine.RowStream;

/**
 * Applies masking strategies to selected columns of a row stream. Column
 * indexes are zero-based positions in the result row array.
 */
public final class MaskingRowStream implements RowStream {

    private final RowStream delegate;
    private final Map<Integer, MaskingStrategy> strategiesByColumn;
    private volatile boolean closed;

    public MaskingRowStream(RowStream delegate, Map<Integer, MaskingStrategy> strategiesByColumn) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate must not be null");
        }
        this.delegate = delegate;
        this.strategiesByColumn = strategiesByColumn == null ? Map.of() : Map.copyOf(strategiesByColumn);
    }

    @Override
    public Object[] next() {
        Object[] row = delegate.next();
        if (row == null) {
            return null;
        }
        for (Map.Entry<Integer, MaskingStrategy> entry : strategiesByColumn.entrySet()) {
            int columnIndex = entry.getKey();
            if (columnIndex >= 0 && columnIndex < row.length) {
                row[columnIndex] = entry.getValue().mask(row[columnIndex]);
            }
        }
        return row;
    }

    @Override
    public boolean isClosed() {
        return closed || delegate.isClosed();
    }

    @Override
    public boolean truncated() {
        return delegate.truncated();
    }

    @Override
    public void close() {
        closed = true;
        delegate.close();
    }
}
