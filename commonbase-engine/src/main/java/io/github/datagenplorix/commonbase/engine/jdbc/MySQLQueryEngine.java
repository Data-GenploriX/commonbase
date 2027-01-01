package io.github.datagenplorix.commonbase.engine.jdbc;

import java.util.EnumSet;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.spi.EngineCapabilities;
import io.github.datagenplorix.commonbase.engine.sql.SqlDialect;
import io.github.datagenplorix.commonbase.engine.sql.SqlStatementKind;

/**
 * MySQL query adapter. MySQL Connector/J streams rows through a server-side
 * cursor when {@code useCursorFetch=true} and a positive fetch size are used;
 * both are appended to the JDBC URL as defaults (an explicit value in the URL
 * wins). Timeout defaults are expressed in milliseconds.
 *
 * <p>The connection is put into read-only mode through
 * {@code Connection.setReadOnly(true)}; a failure is not swallowed (a driver
 * or account that cannot enter read-only mode makes the query fail).</p>
 */
@Component
public class MySQLQueryEngine extends JdbcQueryEngine {

    public static final String SOURCE_TYPE = "MYSQL";
    public static final String JDBC_URL_PREFIX = "jdbc:mysql://";

    private static final EngineCapabilities CAPABILITIES = new EngineCapabilities(
            SqlDialect.MYSQL,
            JDBC_URL_PREFIX,
            EnumSet.of(
                    SqlStatementKind.SELECT,
                    SqlStatementKind.WITH,
                    SqlStatementKind.SHOW,
                    SqlStatementKind.DESCRIBE,
                    SqlStatementKind.EXPLAIN),
            true,
            true,
            true,
            true);

    public MySQLQueryEngine(QueryProperties properties) {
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
                "connectTimeout", String.valueOf(loginTimeoutSeconds() * 1000L),
                "socketTimeout", String.valueOf(socketTimeoutSeconds() * 1000L),
                "useCursorFetch", "true",
                "useServerPrepStmts", "true");
    }
}
