package io.github.datagenplorix.commonbase.governance.source;

/**
 * Internal, fully resolved JDBC connection description of a governance data
 * source, including the decrypted password. Instances are only handed to
 * server-side components (the query engine); they must never be serialized,
 * returned through a REST endpoint, logged or put into audit detail.
 *
 * <p>{@link #toString()} intentionally masks the password so accidental
 * logging cannot leak it.</p>
 */
public record DataSourceConnection(
        long sourceId,
        String code,
        String sourceType,
        String jdbcUrl,
        String username,
        String password) {

    public DataSourceConnection {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("code must not be blank");
        }
        if (sourceType == null || sourceType.isBlank()) {
            throw new IllegalArgumentException("sourceType must not be blank");
        }
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw new IllegalArgumentException("jdbcUrl must not be blank");
        }
        if (username == null) {
            throw new IllegalArgumentException("username must not be null");
        }
        if (password == null) {
            throw new IllegalArgumentException("password must not be null");
        }
    }

    @Override
    public String toString() {
        return "DataSourceConnection[sourceId=" + sourceId
                + ", code=" + code
                + ", sourceType=" + sourceType
                + ", jdbcUrl=" + jdbcUrl
                + ", username=" + username
                + ", password=***]";
    }
}
