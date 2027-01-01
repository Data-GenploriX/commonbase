package io.github.datagenplorix.commonbase.governance.wide;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;

import org.junit.jupiter.api.Test;

/**
 * Unit coverage for the wide-table target connection/statement timeouts added
 * in M9: PostgreSQL timeouts are seconds, MySQL Connector/J expects
 * milliseconds; defaults are 10s connect / 30s socket / 30s catalog probes and
 * a configured task timeout caps connect/probe and bounds the socket. Only
 * connection properties are used - global DriverManager login timeout is never
 * modified.
 */
class WideTableMaterializerTimeoutsTest {

    @Test
    void connectTimeoutDefaultsTo10SecondsAndIsCappedByTaskTimeout() {
        assertThat(WideTableMaterializer.connectTimeoutSeconds(null)).isEqualTo(10);
        assertThat(WideTableMaterializer.connectTimeoutSeconds(0)).isEqualTo(10);
        assertThat(WideTableMaterializer.connectTimeoutSeconds(-5)).isEqualTo(10);
        assertThat(WideTableMaterializer.connectTimeoutSeconds(1)).isEqualTo(1);
        assertThat(WideTableMaterializer.connectTimeoutSeconds(7)).isEqualTo(7);
        assertThat(WideTableMaterializer.connectTimeoutSeconds(10)).isEqualTo(10);
        assertThat(WideTableMaterializer.connectTimeoutSeconds(60)).isEqualTo(10);
        assertThat(WideTableMaterializer.connectTimeoutSeconds(3600)).isEqualTo(10);
    }

    @Test
    void socketTimeoutFollowsTaskBudgetWith30SecondDefault() {
        assertThat(WideTableMaterializer.socketTimeoutSeconds(null)).isEqualTo(30);
        assertThat(WideTableMaterializer.socketTimeoutSeconds(0)).isEqualTo(30);
        assertThat(WideTableMaterializer.socketTimeoutSeconds(-5)).isEqualTo(30);
        assertThat(WideTableMaterializer.socketTimeoutSeconds(1)).isEqualTo(1);
        assertThat(WideTableMaterializer.socketTimeoutSeconds(7)).isEqualTo(7);
        assertThat(WideTableMaterializer.socketTimeoutSeconds(30)).isEqualTo(30);
        assertThat(WideTableMaterializer.socketTimeoutSeconds(45)).isEqualTo(45);
        assertThat(WideTableMaterializer.socketTimeoutSeconds(3600)).isEqualTo(3600);
    }

    @Test
    void catalogProbeTimeoutIsBoundedTo30Seconds() {
        assertThat(WideTableMaterializer.probeTimeoutSeconds(null)).isEqualTo(30);
        assertThat(WideTableMaterializer.probeTimeoutSeconds(0)).isEqualTo(30);
        assertThat(WideTableMaterializer.probeTimeoutSeconds(-5)).isEqualTo(30);
        assertThat(WideTableMaterializer.probeTimeoutSeconds(1)).isEqualTo(1);
        assertThat(WideTableMaterializer.probeTimeoutSeconds(7)).isEqualTo(7);
        assertThat(WideTableMaterializer.probeTimeoutSeconds(45)).isEqualTo(30);
        assertThat(WideTableMaterializer.probeTimeoutSeconds(3600)).isEqualTo(30);
    }

    @Test
    void postgresConnectionPropertiesUseSeconds() {
        Properties defaults = WideTableMaterializer.connectionProperties(
                "POSTGRESQL", "pg-user", "pg-secret", null);
        assertThat(defaults.getProperty("user")).isEqualTo("pg-user");
        assertThat(defaults.getProperty("password")).isEqualTo("pg-secret");
        assertThat(defaults.getProperty("connectTimeout")).isEqualTo("10");
        assertThat(defaults.getProperty("socketTimeout")).isEqualTo("30");

        Properties shortTask = WideTableMaterializer.connectionProperties(
                "POSTGRESQL", "pg-user", "pg-secret", 7);
        assertThat(shortTask.getProperty("connectTimeout")).isEqualTo("7");
        assertThat(shortTask.getProperty("socketTimeout")).isEqualTo("7");

        Properties longTask = WideTableMaterializer.connectionProperties(
                "POSTGRESQL", "pg-user", "pg-secret", 60);
        assertThat(longTask.getProperty("connectTimeout")).isEqualTo("10");
        assertThat(longTask.getProperty("socketTimeout")).isEqualTo("60");
    }

    @Test
    void mysqlConnectionPropertiesUseMilliseconds() {
        Properties defaults = WideTableMaterializer.connectionProperties(
                "MYSQL", "my-user", "my-secret", null);
        assertThat(defaults.getProperty("user")).isEqualTo("my-user");
        assertThat(defaults.getProperty("password")).isEqualTo("my-secret");
        assertThat(defaults.getProperty("connectTimeout")).isEqualTo("10000");
        assertThat(defaults.getProperty("socketTimeout")).isEqualTo("30000");

        Properties shortTask = WideTableMaterializer.connectionProperties(
                "MYSQL", "my-user", "my-secret", 7);
        assertThat(shortTask.getProperty("connectTimeout")).isEqualTo("7000");
        assertThat(shortTask.getProperty("socketTimeout")).isEqualTo("7000");

        Properties longTask = WideTableMaterializer.connectionProperties(
                "MYSQL", "my-user", "my-secret", 60);
        assertThat(longTask.getProperty("connectTimeout")).isEqualTo("10000");
        assertThat(longTask.getProperty("socketTimeout")).isEqualTo("60000");
    }

    @Test
    void connectionPropertiesNeverLeakIntoOtherTargetTypes() {
        assertThat(WideTableMaterializer.connectionProperties(
                "postgresql", "u", "p", null).getProperty("socketTimeout")).isEqualTo("30");
        assertThat(WideTableMaterializer.connectionProperties(
                " MySQL ", "u", "p", null).getProperty("socketTimeout")).isEqualTo("30000");
    }
}
