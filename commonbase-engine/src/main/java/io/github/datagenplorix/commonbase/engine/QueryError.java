package io.github.datagenplorix.commonbase.engine;

/**
 * Stable error codes for the internal query engine. Business modules map
 * these codes to their own API errors; the engine never exposes HTTP directly.
 */
public enum QueryError {

    /** The request, its bindings or its limits are invalid. */
    INVALID_REQUEST,

    /** The SQL is empty, not a read-only statement, forbidden or multi-statement. */
    INVALID_SQL,

    /** No query engine is registered for the data source type. */
    UNSUPPORTED_ENGINE,

    /** The JDBC driver needed by the data source type is not on the classpath. */
    DRIVER_UNAVAILABLE,

    /** The data source is missing, disabled or cannot be decrypted. */
    DATA_SOURCE_UNAVAILABLE,

    /** A column binding was denied by a data permission policy. */
    PERMISSION_DENIED,

    /** A masking policy could not be applied (unsupported mask type or column). */
    MASKING_FAILED,

    /** The query exceeded its timeout or the statement was cancelled by the server. */
    TIMEOUT,

    /** The query was explicitly cancelled. */
    CANCELLED,

    /** The connection could not be established. */
    CONNECTION_FAILED,

    /** The query failed while executing or reading rows. */
    EXECUTION_FAILED,

    /** Writing the CSV export failed. */
    EXPORT_FAILED
}
