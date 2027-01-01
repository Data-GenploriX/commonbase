package io.github.datagenplorix.commonbase.engine.spi;

import io.github.datagenplorix.commonbase.engine.QueryHandle;

/**
 * Internal SPI implemented by query engine adapters (PostgreSQL, MySQL, Hive,
 * Spark Thrift, Impala). An adapter executes exactly one read-only SQL
 * statement with bound parameters and returns a streaming result handle; it
 * never executes DDL or DML and never validates column permissions (the
 * service does that).
 *
 * <p>Authentication, connection resolution and policy checks are handled by
 * the service before {@link #execute(QueryExecutionRequest)} is called. The
 * adapter owns opening and closing the JDBC resources and must not leak them
 * on failure, timeout or cancellation.</p>
 */
public interface QueryEngine {

    /**
     * @return stable source type code, for example {@code POSTGRESQL}
     */
    String sourceType();

    EngineCapabilities capabilities();

    /**
     * Starts executing the statement and returns a handle whose
     * {@code awaitResult()} resolves to the column metadata and lazy row
     * stream.
     *
     * @throws io.github.datagenplorix.commonbase.engine.QueryException when
     *         the SQL is rejected or the request is invalid
     */
    QueryHandle execute(QueryExecutionRequest request);
}
