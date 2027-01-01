package io.github.datagenplorix.commonbase.engine.jdbc;

import java.util.EnumSet;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.spi.EngineCapabilities;
import io.github.datagenplorix.commonbase.engine.sql.SqlDialect;
import io.github.datagenplorix.commonbase.engine.sql.SqlStatementKind;

/**
 * Impala query adapter ({@code jdbc:impala://}). The Impala JDBC driver is
 * supplied by the deployment environment and is not bundled.
 */
@Component
public class ImpalaQueryEngine extends AbstractBigDataQueryEngine {

    public static final String SOURCE_TYPE = "IMPALA";
    public static final String JDBC_URL_PREFIX = "jdbc:impala://";

    private static final EngineCapabilities CAPABILITIES = new EngineCapabilities(
            SqlDialect.IMPALA,
            JDBC_URL_PREFIX,
            EnumSet.of(
                    SqlStatementKind.SELECT,
                    SqlStatementKind.WITH,
                    SqlStatementKind.SHOW,
                    SqlStatementKind.DESCRIBE,
                    SqlStatementKind.EXPLAIN),
            true,
            false, // streaming: the deployment driver may buffer the result
            false, // cancellation: Statement.cancel() is best effort only
            true);

    public ImpalaQueryEngine(QueryProperties properties) {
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
}
