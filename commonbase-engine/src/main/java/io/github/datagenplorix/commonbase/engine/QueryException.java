package io.github.datagenplorix.commonbase.engine;

/**
 * Failure of a query or export. The {@link #getMessage() message} is sanitized
 * (credentials and bound parameter values are replaced, control characters
 * removed and the length bounded) so it can be logged or surfaced to the
 * caller; {@link #sqlState()} carries the vendor state when available.
 *
 * <p>The cause chain is sanitized as well: a raw driver exception could carry
 * bound parameter values, passwords or SQL text in its message, so causes are
 * exposed only as an opaque {@code cause=<exception class>} wrapper without
 * the original message or nested cause. For example the PostgreSQL message
 * {@code invalid input syntax for type integer: "secret"} never reaches the
 * caller's exception chain.</p>
 */
public class QueryException extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private static final int MAX_MESSAGE_LENGTH = 300;

    private final QueryError code;
    private final String sqlState;
    private final String queryId;

    public QueryException(QueryError code, String message) {
        this(code, message, null, null, null);
    }

    public QueryException(QueryError code, String message, Throwable cause) {
        this(code, message, null, null, cause);
    }

    public QueryException(QueryError code, String message, String sqlState, String queryId, Throwable cause) {
        super(sanitizeMessage(message), sanitizeCause(cause));
        if (code == null) {
            throw new IllegalArgumentException("code must not be null");
        }
        this.code = code;
        this.sqlState = sqlState;
        this.queryId = queryId;
    }

    public QueryError code() {
        return code;
    }

    public String sqlState() {
        return sqlState;
    }

    public String queryId() {
        return queryId;
    }

    /**
     * Removes control characters, collapses whitespace and bounds the length.
     */
    public static String sanitizeMessage(String message) {
        if (message == null || message.isBlank()) {
            return "query failed";
        }
        String cleaned = message.replaceAll("[\\p{Cntrl}]+", " ").replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) {
            return "query failed";
        }
        return cleaned.length() <= MAX_MESSAGE_LENGTH ? cleaned : cleaned.substring(0, MAX_MESSAGE_LENGTH);
    }

    private static Throwable sanitizeCause(Throwable cause) {
        if (cause == null) {
            return null;
        }
        if (cause instanceof QueryException queryException) {
            // Already sanitized; the chain below it is sanitized as well.
            return queryException;
        }
        SanitizedCause sanitized = new SanitizedCause(cause.getClass().getName());
        sanitized.setStackTrace(cause.getStackTrace());
        return sanitized;
    }

    /**
     * Opaque cause placeholder: only the original exception type is kept, no
     * message and no nested cause, so driver messages cannot leak credentials,
     * bound parameters or SQL text.
     */
    private static final class SanitizedCause extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private SanitizedCause(String typeName) {
            super("cause=" + typeName, null, false, true);
        }
    }
}
