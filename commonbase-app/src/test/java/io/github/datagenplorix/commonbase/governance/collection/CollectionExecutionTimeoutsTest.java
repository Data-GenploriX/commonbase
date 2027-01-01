package io.github.datagenplorix.commonbase.governance.collection;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;

/**
 * Unit coverage for the collection connection/login timeout fallback and the
 * statement query timeout rule. The default query timeout is 300s; the task
 * timeout caps both query and login timeouts. The real short-timeout behavior
 * is covered by {@link CollectionExecutionIntegrationTest}.
 */
class CollectionExecutionTimeoutsTest {

    @Test
    void queryTimeoutDefaultsTo300SecondsAndIsCappedByTaskTimeout() {
        assertThat(CollectionExecutionService.queryTimeoutSeconds(null)).isEqualTo(300);
        assertThat(CollectionExecutionService.queryTimeoutSeconds(0)).isEqualTo(300);
        assertThat(CollectionExecutionService.queryTimeoutSeconds(-5)).isEqualTo(300);
        assertThat(CollectionExecutionService.queryTimeoutSeconds(1)).isEqualTo(1);
        assertThat(CollectionExecutionService.queryTimeoutSeconds(45)).isEqualTo(45);
        assertThat(CollectionExecutionService.queryTimeoutSeconds(300)).isEqualTo(300);
        assertThat(CollectionExecutionService.queryTimeoutSeconds(301)).isEqualTo(300);
        assertThat(CollectionExecutionService.queryTimeoutSeconds(3600)).isEqualTo(300);
    }

    @Test
    void loginTimeoutDefaultsTo10SecondsAndIsCappedByTaskTimeout() {
        assertThat(CollectionExecutionService.loginTimeoutSeconds(null)).isEqualTo(10);
        assertThat(CollectionExecutionService.loginTimeoutSeconds(0)).isEqualTo(10);
        assertThat(CollectionExecutionService.loginTimeoutSeconds(1)).isEqualTo(1);
        assertThat(CollectionExecutionService.loginTimeoutSeconds(3)).isEqualTo(3);
        assertThat(CollectionExecutionService.loginTimeoutSeconds(10)).isEqualTo(10);
        assertThat(CollectionExecutionService.loginTimeoutSeconds(60)).isEqualTo(10);
    }

    @Test
    void connectionPropertiesCarryCredentialsAndDriverConnectTimeout() {
        DataSourceConnection postgres = new DataSourceConnection(
                1L,
                "pg",
                "POSTGRESQL",
                "jdbc:postgresql://db:5432/commonbase",
                "pg-user",
                "pg-secret");
        Properties pgProperties = CollectionExecutionService.connectionProperties(postgres, 7);
        assertThat(pgProperties.getProperty("user")).isEqualTo("pg-user");
        assertThat(pgProperties.getProperty("password")).isEqualTo("pg-secret");
        // pgjdbc connectTimeout is in seconds.
        assertThat(pgProperties.getProperty("connectTimeout")).isEqualTo("7");

        DataSourceConnection mysql = new DataSourceConnection(
                2L,
                "my",
                "MYSQL",
                "jdbc:mysql://db:3306/commonbase",
                "my-user",
                "my-secret");
        Properties mysqlProperties = CollectionExecutionService.connectionProperties(mysql, 7);
        assertThat(mysqlProperties.getProperty("user")).isEqualTo("my-user");
        assertThat(mysqlProperties.getProperty("password")).isEqualTo("my-secret");
        // MySQL Connector/J connectTimeout is in milliseconds.
        assertThat(mysqlProperties.getProperty("connectTimeout")).isEqualTo("7000");
        // Connector/J type-fidelity flags: TINYINT(1) stays numeric (not BIT/Boolean)
        // and YEAR stays numeric (not a SQL date) for M10 conversions.
        assertThat(mysqlProperties.getProperty("tinyInt1isBit")).isEqualTo("false");
        assertThat(mysqlProperties.getProperty("yearIsDateType")).isEqualTo("false");
        assertThat(pgProperties.getProperty("tinyInt1isBit")).isNull();
        assertThat(pgProperties.getProperty("yearIsDateType")).isNull();

        Properties fallback = CollectionExecutionService.connectionProperties(postgres, 0);
        assertThat(fallback.getProperty("connectTimeout")).isEqualTo("10");
    }
}
