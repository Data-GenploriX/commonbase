package io.github.datagenplorix.commonbase.governance.connector;

import org.springframework.stereotype.Component;

/**
 * Hive metadata connector backed by {@link HiveDialect}. The Hive JDBC driver
 * is provided by the deployment environment and is intentionally not a build
 * dependency of the governance module.
 */
@Component
public class HiveMetadataConnector extends AbstractJdbcMetadataConnector {

    private final HiveDialect dialect = new HiveDialect();

    @Override
    protected JdbcDialect dialect() {
        return dialect;
    }
}
