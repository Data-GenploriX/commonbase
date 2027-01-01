package io.github.datagenplorix.commonbase.engine;

/**
 * Forward-only stream over query result rows. Rows are read lazily from the
 * underlying JDBC result set; callers must close the stream (or the
 * {@link QueryHandle}) to release the statement and connection.
 */
public interface RowStream extends AutoCloseable {

    /**
     * @return the next row, or {@code null} when the result is exhausted, the
     *         configured row limit was reached, or the stream was closed
     * @throws QueryException when reading fails, the query times out or it was
     *                        cancelled
     */
    Object[] next();

    boolean isClosed();

    /**
     * @return whether {@link #next()} stopped because the configured row limit
     *         was reached while the result still had more rows. Only meaningful
     *         once the stream is exhausted or closed; {@code false} when the
     *         result was consumed completely.
     */
    default boolean truncated() {
        return false;
    }

    /**
     * Releases the result set, statement and connection. Idempotent; never
     * throws.
     */
    @Override
    void close();
}
