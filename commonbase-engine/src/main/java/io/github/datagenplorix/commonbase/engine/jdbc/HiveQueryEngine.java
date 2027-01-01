package io.github.datagenplorix.commonbase.engine.jdbc;

import java.util.EnumSet;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.spi.EngineCapabilities;
import io.github.datagenplorix.commonbase.engine.sql.SqlDialect;
import io.github.datagenplorix.commonbase.engine.sql.SqlStatementKind;

/**
 * Hive (HiveServer2) query adapter. The Hive JDBC driver ({@code jdbc:hive2://})
 * is supplied by the deployment environment and is not bundled with the
 * application; this adapter works through {@link java.sql.DriverManager} as
 * soon as the driver is on the runtime classpath.
 */
@Component
public class HiveQueryEngine extends AbstractBigDataQueryEngine {

    public static final String SOURCE_TYPE = "HIVE";
    public static final String JDBC_URL_PREFIX = "jdbc:hive2://";

    private static final EngineCapabilities CAPABILITIES = new EngineCapabilities(
            SqlDialect.HIVE,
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

    public HiveQueryEngine(QueryProperties properties) {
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
