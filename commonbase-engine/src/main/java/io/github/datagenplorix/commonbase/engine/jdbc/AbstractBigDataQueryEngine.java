package io.github.datagenplorix.commonbase.engine.jdbc;

import java.sql.Connection;
import java.sql.SQLException;

import io.github.datagenplorix.commonbase.engine.QueryProperties;

/**
 * Shared behaviour of the Hive, Spark Thrift and Impala query adapters.
 *
 * <p>These adapters work through {@link java.sql.DriverManager} with the JDBC
 * driver supplied by the deployment environment. The drivers differ widely in
 * which optional JDBC features they implement, so the adapters are
 * deliberately conservative:</p>
 * <ul>
 *   <li>read-only mode is requested but a driver that reports "feature not
 *       supported" is tolerated; the SQL guard remains the authoritative
 *       protection because these engines have no portable read-only session
 *       switch. Any other connection error still fails the query;</li>
 *   <li>{@code streaming} and {@code cancellation} are declared {@code false}
 *       in the capabilities because a driver may buffer the whole result and
 *       may ignore {@code Statement.cancel()}; the engine still sets the fetch
 *       size and attempts cancellation best effort, and enforces the row limit
 *       and the timeout itself.</li>
 * </ul>
 */
abstract class AbstractBigDataQueryEngine extends JdbcQueryEngine {

    protected AbstractBigDataQueryEngine(QueryProperties properties) {
        super(properties);
    }

    @Override
    protected void configureConnection(Connection connection) throws SQLException {
        try {
            connection.setReadOnly(true);
        } catch (SQLException exception) {
            if (!isOptionalFeatureUnsupported(exception)) {
                throw exception;
            }
            // Driver has no read-only mode; the SQL guard is authoritative.
        }
    }
}
