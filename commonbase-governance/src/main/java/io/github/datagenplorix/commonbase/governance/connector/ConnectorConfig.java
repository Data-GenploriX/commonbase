package io.github.datagenplorix.commonbase.governance.connector;

/**
 * Resolved JDBC connection settings for a governance data source. The
 * password is only ever held in memory and is never logged or stored in
 * plaintext.
 */
public record ConnectorConfig(String jdbcUrl, String username, String password) {

    @Override
    public String toString() {
        return "ConnectorConfig[jdbcUrl=" + jdbcUrl + ", username=" + username + ", password=***]";
    }
}
