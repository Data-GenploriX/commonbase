package io.github.datagenplorix.commonbase.engine.jdbc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Locale;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.engine.QueryHandle;
import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngine;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngineRegistry;
import io.github.datagenplorix.commonbase.engine.spi.QueryExecutionRequest;
import io.github.datagenplorix.commonbase.engine.sql.SqlStatementValidator;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;

/**
 * Shared JDBC implementation of the {@link QueryEngine} SPI: connection
 * handling, prepared statement execution, timeout, row limit, fetch size,
 * cancellation and result streaming. Adapters only declare their capabilities
 * and the few dialect differences (URL defaults, connection configuration,
 * fetch size).
 *
 * <p>The adapter layers are thin wrappers over the drivers of the deployment
 * environment; Hive, Spark Thrift and Impala drivers are intentionally not
 * bundled, so those adapters work whenever the matching driver is on the
 * runtime classpath.</p>
 */
public abstract class JdbcQueryEngine implements QueryEngine {

    private final QueryProperties properties;

    protected JdbcQueryEngine(QueryProperties properties) {
        if (properties == null) {
            throw new IllegalArgumentException("properties must not be null");
        }
        properties.validate();
        this.properties = properties;
    }

    public final QueryProperties properties() {
        return properties;
    }

    @Override
    public final QueryHandle execute(QueryExecutionRequest request) {
        if (request == null) {
            throw new QueryException(QueryError.INVALID_REQUEST, "query execution request must not be null");
        }
        DataSourceConnection connection = request.connection();
        if (!QueryEngineRegistry.normalize(sourceType())
                .equals(QueryEngineRegistry.normalize(connection.sourceType()))) {
            throw new QueryException(
                    QueryError.INVALID_REQUEST,
                    "data source type " + connection.sourceType() + " cannot be executed by engine " + sourceType());
        }
        String prefix = capabilities().jdbcUrlPrefix();
        String jdbcUrl = connection.jdbcUrl() == null ? "" : connection.jdbcUrl().trim();
        if (!jdbcUrl.startsWith(prefix)) {
            throw new QueryException(
                    QueryError.INVALID_REQUEST,
                    "jdbcUrl must start with the lowercase prefix " + prefix);
        }
        SqlStatementValidator.validate(
                request.sql(),
                capabilities().dialect(),
                capabilities().allowedStatements(),
                properties.getMaxSqlLength());
        JdbcQueryHandle handle = new JdbcQueryHandle(request.queryId());
        handle.start(this, request);
        return handle;
    }

    /**
     * Applies adapter-specific URL defaults (timeouts, streaming options) that
     * are not already present in the URL.
     */
    protected String adjustJdbcUrl(String jdbcUrl) {
        return jdbcUrl;
    }

    /**
     * Configures a freshly opened connection before preparing the statement.
     * The default marks the connection read-only and deliberately does NOT
     * swallow a failure: if the driver cannot put the connection into read-only
     * mode the query must fail instead of silently running without the
     * database-level safety net. Adapters whose driver cannot support
     * read-only mode at all (Hive, Spark Thrift, Impala) override this method
     * and handle only the documented "feature not supported" case.
     */
    protected void configureConnection(Connection connection) throws SQLException {
        connection.setReadOnly(true);
    }

    /**
     * Applies statement settings: forward-only fetch, fetch size and query
     * timeout. Drivers that do not implement an optional feature are tolerated:
     * the row limit is always enforced row-by-row by the row stream, the
     * timeout is enforced by the query watchdog, and the fetch size is only
     * honoured when the driver supports it (adapters whose driver may buffer
     * declare {@code streaming=false}). A driver may report an unsupported
     * optional setting either with {@link SQLFeatureNotSupportedException}, with
     * SQLState {@code 0A000}, or with a "not supported" message; any other
     * failure is propagated so a broken statement is not executed silently.
     */
    protected void configureStatement(PreparedStatement statement, QueryExecutionRequest request)
            throws SQLException {
        try {
            statement.setFetchDirection(ResultSet.FETCH_FORWARD);
        } catch (SQLException ignored) {
            // Optional hint.
        }
        try {
            statement.setFetchSize(resolveFetchSize(request.fetchSize()));
        } catch (SQLException exception) {
            if (!isOptionalFeatureUnsupported(exception)) {
                throw exception;
            }
            // Driver does not support fetch size; the row stream still enforces
            // the configured row limit.
        }
        if (capabilities().queryTimeout()) {
            try {
                statement.setQueryTimeout(request.timeoutSeconds());
            } catch (SQLException exception) {
                if (!isOptionalFeatureUnsupported(exception)) {
                    throw exception;
                }
                // The query watchdog still cancels the handle after the timeout.
            }
        }
    }

    /**
     * @param exception failure raised while applying an optional statement
     *                  setting (fetch size, query timeout, read-only hint)
     * @return whether the driver reported that the optional feature is not
     *         supported: {@link SQLFeatureNotSupportedException}, SQLState
     *         {@code 0A000} or a message containing "not supported"
     *         (case-insensitive)
     */
    protected static boolean isOptionalFeatureUnsupported(SQLException exception) {
        if (exception instanceof SQLFeatureNotSupportedException) {
            return true;
        }
        if ("0A000".equals(exception.getSQLState())) {
            return true;
        }
        String message = exception.getMessage();
        return message != null && message.toLowerCase(Locale.ROOT).contains("not supported");
    }

    /**
     * @param configuredFetchSize fetch size from the engine configuration
     * @return fetch size passed to the driver
     */
    protected int resolveFetchSize(int configuredFetchSize) {
        return configuredFetchSize;
    }

    /**
     * @return connection timeout in seconds used to build adapter URL defaults;
     *         it is applied through connection URL/properties, never through
     *         the process-wide {@link java.sql.DriverManager} login timeout
     */
    protected int loginTimeoutSeconds() {
        return properties.getConnectTimeoutSeconds();
    }

    /**
     * @return socket timeout appended to URLs; larger than the maximum query
     *         timeout so the query timeout fires first
     */
    protected int socketTimeoutSeconds() {
        return properties.getMaxQueryTimeoutSeconds() + 10;
    }

    protected QueryProperties propertiesForAdapter() {
        return properties;
    }
}
