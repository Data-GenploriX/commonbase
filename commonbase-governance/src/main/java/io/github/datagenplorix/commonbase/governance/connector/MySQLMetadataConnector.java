package io.github.datagenplorix.commonbase.governance.connector;

import org.springframework.stereotype.Component;

/**
 * MySQL metadata connector backed by {@link MySQLDialect}.
 */
@Component
public class MySQLMetadataConnector extends AbstractJdbcMetadataConnector {

    private final MySQLDialect dialect = new MySQLDialect();

    @Override
    protected JdbcDialect dialect() {
        return dialect;
    }
}
