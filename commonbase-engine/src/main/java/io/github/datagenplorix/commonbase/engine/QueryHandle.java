package io.github.datagenplorix.commonbase.engine;

/**
 * Handle of an executing or executed query. Execution starts in the background
 * when the handle is created; {@link #awaitResult()} blocks until column
 * metadata is available and rows can be streamed. The handle owns the JDBC
 * connection, statement and result set and must be closed.
 */
public interface QueryHandle extends AutoCloseable {

    /**
     * @return unique id of this execution, also recorded in audit detail
     */
    String queryId();

    /**
     * Waits for the statement to execute and returns the (possibly masked)
     * result. May be called more than once, including concurrently; the same
     * result wrapper is returned. The returned row stream is single-consumer
     * and is owned by the published wrapper, so a caller that only observes an
     * already published result must not close it.
     *
     * @throws QueryException when the query failed, timed out or was cancelled
     */
    QueryResult awaitResult();

    /**
     * Alias of {@link #awaitResult()} for callers that already waited or use a
     * non-blocking style; it also blocks until the result is available.
     */
    QueryResult result();

    /**
     * @return whether the result is available (successfully or exceptionally)
     */
    boolean isDone();

    /**
     * Cancels the underlying statement, releases its resources and fails the
     * result with {@link QueryError#CANCELLED} when it has not completed yet.
     */
    void cancel();

    /**
     * Cancels a still running query and releases the connection, statement,
     * result set and stream. Idempotent; never throws.
     */
    @Override
    void close();
}
