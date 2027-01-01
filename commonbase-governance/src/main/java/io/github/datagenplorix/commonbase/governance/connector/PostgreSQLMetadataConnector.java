package io.github.datagenplorix.commonbase.governance.connector;

import org.springframework.stereotype.Component;

/**
 * PostgreSQL metadata connector backed by {@link PostgreSQLDialect}.
 */
@Component
public class PostgreSQLMetadataConnector extends AbstractJdbcMetadataConnector {

    private final PostgreSQLDialect dialect = new PostgreSQLDialect();

    @Override
    protected JdbcDialect dialect() {
        return dialect;
    }
}
