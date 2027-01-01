package io.github.datagenplorix.commonbase.engine;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Engine defaults and hard limits, bound from {@code commonbase.engine.*}.
 * Every value is optional and has a safe default, so the application works
 * without explicit configuration.
 */
@ConfigurationProperties(prefix = "commonbase.engine")
public class QueryProperties {

    /** JDBC connect timeout in seconds appended to PostgreSQL/MySQL URLs. */
    private int connectTimeoutSeconds = 10;

    /** Query timeout used when a request does not specify one. */
    private int queryTimeoutSeconds = 30;

    /** Hard cap for any requested query timeout, in seconds. */
    private int maxQueryTimeoutSeconds = 300;

    /** Default and maximum number of rows a query may return. */
    private int maxRows = 1000;

    /** JDBC fetch size used for streaming result sets. */
    private int fetchSize = 500;

    /** Maximum SQL text length accepted by the validator. */
    private int maxSqlLength = 65536;

    public int getConnectTimeoutSeconds() {
        return connectTimeoutSeconds;
    }

    public void setConnectTimeoutSeconds(int connectTimeoutSeconds) {
        this.connectTimeoutSeconds = connectTimeoutSeconds;
    }

    public int getQueryTimeoutSeconds() {
        return queryTimeoutSeconds;
    }

    public void setQueryTimeoutSeconds(int queryTimeoutSeconds) {
        this.queryTimeoutSeconds = queryTimeoutSeconds;
    }

    public int getMaxQueryTimeoutSeconds() {
        return maxQueryTimeoutSeconds;
    }

    public void setMaxQueryTimeoutSeconds(int maxQueryTimeoutSeconds) {
        this.maxQueryTimeoutSeconds = maxQueryTimeoutSeconds;
    }

    public int getMaxRows() {
        return maxRows;
    }

    public void setMaxRows(int maxRows) {
        this.maxRows = maxRows;
    }

    public int getFetchSize() {
        return fetchSize;
    }

    public void setFetchSize(int fetchSize) {
        this.fetchSize = fetchSize;
    }

    public int getMaxSqlLength() {
        return maxSqlLength;
    }

    public void setMaxSqlLength(int maxSqlLength) {
        this.maxSqlLength = maxSqlLength;
    }

    /**
     * Validates the configured values.
     *
     * @throws IllegalStateException when a value is not positive or the default
     *                               timeout exceeds the maximum
     */
    public void validate() {
        requirePositive(connectTimeoutSeconds, "connectTimeoutSeconds");
        requirePositive(queryTimeoutSeconds, "queryTimeoutSeconds");
        requirePositive(maxQueryTimeoutSeconds, "maxQueryTimeoutSeconds");
        requirePositive(maxRows, "maxRows");
        requirePositive(fetchSize, "fetchSize");
        requirePositive(maxSqlLength, "maxSqlLength");
        if (queryTimeoutSeconds > maxQueryTimeoutSeconds) {
            throw new IllegalStateException(
                    "commonbase.engine.query-timeout-seconds must not exceed max-query-timeout-seconds");
        }
    }

    private static void requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalStateException("commonbase.engine." + name + " must be positive");
        }
    }
}
