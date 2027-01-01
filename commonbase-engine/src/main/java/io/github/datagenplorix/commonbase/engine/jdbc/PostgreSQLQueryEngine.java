package io.github.datagenplorix.commonbase.engine.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.EnumSet;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.spi.EngineCapabilities;
import io.github.datagenplorix.commonbase.engine.sql.SqlDialect;
import io.github.datagenplorix.commonbase.engine.sql.SqlStatementKind;

/**
 * PostgreSQL query adapter. Uses the PostgreSQL JDBC driver from the
 * deployment environment through {@link java.sql.DriverManager}.
 *
 * <p>Streaming needs a cursor: the connection is switched to manual commit and
 * a positive fetch size is set, so rows are fetched in batches instead of all
 * at once. Timeouts are appended to the JDBC URL when not already present.</p>
 *
 * <p>The database-level read-only fallback is mandatory: failures of
 * {@code setReadOnly} or of the explicit {@code SET TRANSACTION READ ONLY}
 * statement fail the query instead of being swallowed. Together with the SQL
 * guard this ensures a write can never execute even if the validator is
 * bypassed.</p>
 */
@Component
public class PostgreSQLQueryEngine extends JdbcQueryEngine {

    public static final String SOURCE_TYPE = "POSTGRESQL";
    public static final String JDBC_URL_PREFIX = "jdbc:postgresql://";

    private static final EngineCapabilities CAPABILITIES = new EngineCapabilities(
            SqlDialect.POSTGRESQL,
            JDBC_URL_PREFIX,
            EnumSet.of(
                    SqlStatementKind.SELECT,
                    SqlStatementKind.WITH,
                    SqlStatementKind.SHOW,
                    SqlStatementKind.EXPLAIN),
            true,
            true,
            true,
            true);

    public PostgreSQLQueryEngine(QueryProperties properties) {
        super(properties);
    }

    @Override
    public String sourceType() {
        return SOURCE_TYPE;
    }

    @Override
    public EngineCapabilities capabilities() {
        return CAPABILITIES;
    }

    @Override
    protected String adjustJdbcUrl(String jdbcUrl) {
        return JdbcUrlSupport.appendDefaults(
                jdbcUrl,
                "connectTimeout", String.valueOf(loginTimeoutSeconds()),
                "socketTimeout", String.valueOf(socketTimeoutSeconds()));
    }

    @Override
    protected void configureConnection(Connection connection) throws SQLException {
        // No swallowing: without read-only mode the query must not run.
        connection.setReadOnly(true);
        // The PostgreSQL driver only streams result sets with a positive fetch
        // size when auto-commit is disabled.
        connection.setAutoCommit(false);
        // Explicitly start the transaction in read-only mode as well, so the
        // server rejects any write even if the driver's setReadOnly is a no-op.
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET TRANSACTION READ ONLY");
        }
    }
}
