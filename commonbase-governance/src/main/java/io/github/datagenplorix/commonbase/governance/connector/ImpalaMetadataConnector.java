package io.github.datagenplorix.commonbase.governance.connector;

import org.springframework.stereotype.Component;

/**
 * Impala metadata connector backed by {@link ImpalaDialect}. The Impala JDBC
 * driver is provided by the deployment environment and is intentionally not a
 * build dependency of the governance module.
 */
@Component
public class ImpalaMetadataConnector extends AbstractJdbcMetadataConnector {

    private final ImpalaDialect dialect = new ImpalaDialect();

    @Override
    protected JdbcDialect dialect() {
        return dialect;
    }
}
