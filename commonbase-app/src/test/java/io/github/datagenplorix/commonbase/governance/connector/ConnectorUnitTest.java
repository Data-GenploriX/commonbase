package io.github.datagenplorix.commonbase.governance.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Unit coverage for the connector SPI pieces that do not need a live MySQL
 * server: registry dispatch, URL policy, dialect system-schema filtering and
 * type name normalization. PostgreSQL end-to-end metadata reads are covered by
 * the metadata sync integration test against the real test database.
 */
class ConnectorUnitTest {

    private final PostgreSQLDialect postgreSQLDialect = new PostgreSQLDialect();
    private final MySQLDialect mySQLDialect = new MySQLDialect();
    private final MetadataConnectorRegistry registry = new MetadataConnectorRegistry(List.of(
            new PostgreSQLMetadataConnector(), new MySQLMetadataConnector()));

    @Test
    void registryAdvertisesPostgreSqlAndMySqlWithCapabilities() {
        List<SourceTypeInfo> types = registry.sourceTypes();
        assertThat(types).extracting(SourceTypeInfo::sourceType)
                .containsExactlyInAnyOrder("POSTGRESQL", "MYSQL");
        assertThat(types).allSatisfy(type -> {
            assertThat(type.label()).isNotBlank();
            assertThat(type.capabilities()).contains(
                    MetadataCapabilities.SCHEMAS,
                    MetadataCapabilities.TABLES,
                    MetadataCapabilities.VIEWS,
                    MetadataCapabilities.COLUMNS,
                    MetadataCapabilities.COMMENTS,
                    MetadataCapabilities.PRIMARY_KEYS,
                    MetadataCapabilities.INDEXES);
        });
        assertThat(registry.require("postgresql")).isInstanceOf(PostgreSQLMetadataConnector.class);
        assertThat(registry.require("MYSQL")).isInstanceOf(MySQLMetadataConnector.class);
        assertThat(registry.supports("POSTGRESQL")).isTrue();
        assertThat(registry.supports("ORACLE")).isFalse();
        assertThatThrownBy(() -> registry.require("ORACLE"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("unsupported sourceType");
        assertThatThrownBy(() -> registry.require(" ")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void jdbcUrlValidationOnlyAllowsConnectorSchemesWithoutPasswords() {
        registry.validateJdbcUrl("POSTGRESQL", "jdbc:postgresql://postgres:5432/commonbase");
        registry.validateJdbcUrl("MYSQL", "jdbc:mysql://mysql:3306/commonbase");

        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "POSTGRESQL", "jdbc:mysql://mysql:3306/commonbase"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("jdbc:postgresql://");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "MYSQL", "jdbc:postgresql://postgres:5432/commonbase"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("jdbc:mysql://");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "POSTGRESQL", "jdbc:postgresql://postgres:5432/commonbase?password=secret"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "POSTGRESQL", "jdbc:postgresql://user:secret@postgres:5432/commonbase"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
        assertThatThrownBy(() -> registry.validateJdbcUrl("ORACLE", "jdbc:oracle:thin:@host:1521/x"))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void connectorsAdvertiseTheirSchemeAndCapabilities() {
        MetadataConnector postgres = registry.require("POSTGRESQL");
        MetadataConnector mysql = registry.require("MYSQL");
        assertThat(postgres.sourceType()).isEqualTo("POSTGRESQL");
        assertThat(postgres.label()).isEqualTo("PostgreSQL");
        assertThat(postgres.supportsJdbcUrl("jdbc:postgresql://host:5432/db")).isTrue();
        assertThat(postgres.supportsJdbcUrl("jdbc:mysql://host:3306/db")).isFalse();
        assertThat(postgres.supportsJdbcUrl("JDBC:POSTGRESQL://host:5432/db")).isFalse();
        assertThat(mysql.sourceType()).isEqualTo("MYSQL");
        assertThat(mysql.label()).isEqualTo("MySQL");
        assertThat(mysql.supportsJdbcUrl("jdbc:mysql://host:3306/db")).isTrue();
        assertThat(mysql.supportsJdbcUrl("JDBC:MYSQL://host:3306/db")).isFalse();
        assertThat(mysql.capabilities().capabilities()).contains(MetadataCapabilities.INDEXES);
    }

    @Test
    void jdbcUrlSchemeMustUseTheExactLowercasePrefix() {
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "POSTGRESQL", "JDBC:POSTGRESQL://postgres:5432/commonbase"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("lowercase prefix");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "POSTGRESQL", "jdbc:PostgreSQL://postgres:5432/commonbase"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "MYSQL", "JDBC:MYSQL://mysql:3306/commonbase"))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void timeoutDefaultsAreAppendedOnlyWhenAbsent() {
        String postgres = postgreSQLDialect.applyTimeoutDefaults("jdbc:postgresql://host:5432/db");
        assertThat(postgres).contains("connectTimeout=10").contains("socketTimeout=30");
        String postgresOverride = postgreSQLDialect.applyTimeoutDefaults(
                "jdbc:postgresql://host:5432/db?connectTimeout=3&ApplicationName=governance");
        assertThat(postgresOverride)
                .contains("connectTimeout=3")
                .contains("ApplicationName=governance")
                .contains("socketTimeout=30")
                .doesNotContain("connectTimeout=10");
        String mysql = mySQLDialect.applyTimeoutDefaults("jdbc:mysql://host:3306/db");
        assertThat(mysql)
                .contains("connectTimeout=10000")
                .contains("socketTimeout=30000")
                // Keep TINYINT(1) numeric and YEAR numeric instead of Connector/J's
                // BIT/Boolean and SQL-date defaults (M10 type fidelity).
                .contains("tinyInt1isBit=false")
                .contains("yearIsDateType=false");
        String mysqlOverride = mySQLDialect.applyTimeoutDefaults(
                "jdbc:mysql://host:3306/db?socketTimeout=5000");
        assertThat(mysqlOverride)
                .contains("socketTimeout=5000")
                .contains("connectTimeout=10000")
                .contains("tinyInt1isBit=false")
                .doesNotContain("socketTimeout=30000");
        // Explicit operator overrides for the type-fidelity flags are preserved.
        assertThat(mySQLDialect.applyTimeoutDefaults(
                "jdbc:mysql://host:3306/db?tinyInt1isBit=true"))
                .contains("tinyInt1isBit=true")
                .doesNotContain("tinyInt1isBit=false");
        assertThat(postgreSQLDialect.connectTimeoutSeconds()).isEqualTo(10);
        assertThat(postgreSQLDialect.queryTimeoutSeconds()).isEqualTo(30);
        assertThat(mySQLDialect.queryTimeoutSeconds()).isEqualTo(30);
    }

    @Test
    void dialectsAdvertisePartitionedTablesAndMaterializedViews() {
        assertThat(postgreSQLDialect.tableTypes())
                .contains("TABLE", "PARTITIONED TABLE", "VIEW", "MATERIALIZED VIEW");
        assertThat(mySQLDialect.tableTypes()).containsExactly("TABLE", "VIEW");
    }

    @Test
    void unreachableHostHonoursTheShortConnectTimeout() {
        long startedAt = System.nanoTime();
        ConnectionTestResult result = new PostgreSQLMetadataConnector().testConnection(
                new ConnectorConfig(
                        "jdbc:postgresql://192.0.2.1:5432/nope?connectTimeout=1&socketTimeout=1",
                        "user",
                        "TopSecret"));
        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;
        assertThat(result.success()).isFalse();
        assertThat(result.message()).doesNotContain("TopSecret");
        assertThat(elapsedMs).as("connect timeout should keep the failure short").isLessThan(10_000L);
    }

    @Test
    void testConnectionRejectsDisallowedSchemeWithoutLeakingPassword() {
        ConnectionTestResult result = new PostgreSQLMetadataConnector().testConnection(
                new ConnectorConfig("jdbc:mysql://host:3306/db?password=TopSecret", "user", "TopSecret"));
        assertThat(result.success()).isFalse();
        assertThat(result.message()).doesNotContain("TopSecret");
        assertThat(result.latencyMs()).isGreaterThanOrEqualTo(0L);
    }

    @Test
    void dialectsFilterSystemSchemas() {
        for (String system : List.of("pg_catalog", "information_schema", "pg_toast", "pg_temp_1")) {
            assertThat(postgreSQLDialect.isSystemSchema(system)).as("pg system schema %s", system).isTrue();
        }
        assertThat(postgreSQLDialect.isSystemSchema("public")).isFalse();
        assertThat(postgreSQLDialect.isSystemSchema("gov_a_sample")).isFalse();
        for (String system : List.of("information_schema", "mysql", "performance_schema", "sys")) {
            assertThat(mySQLDialect.isSystemSchema(system)).as("mysql system schema %s", system).isTrue();
        }
        assertThat(mySQLDialect.isSystemSchema("commonbase")).isFalse();
        assertThat(postgreSQLDialect.catalogFor("public")).isNull();
        assertThat(postgreSQLDialect.schemaPatternFor("public")).isEqualTo("public");
        assertThat(mySQLDialect.catalogFor("commonbase")).isEqualTo("commonbase");
        assertThat(mySQLDialect.schemaPatternFor("commonbase")).isNull();
    }

    @Test
    void dialectsNormalizeTypeNames() {
        assertThat(postgreSQLDialect.normalizeType(0, "int8", 0, 0)).isEqualTo("BIGINT");
        assertThat(postgreSQLDialect.normalizeType(0, "int4", 0, 0)).isEqualTo("INTEGER");
        assertThat(postgreSQLDialect.normalizeType(0, "varchar", 64, 0)).isEqualTo("VARCHAR(64)");
        assertThat(postgreSQLDialect.normalizeType(0, "bpchar", 10, 0)).isEqualTo("CHAR(10)");
        assertThat(postgreSQLDialect.normalizeType(0, "numeric", 12, 2)).isEqualTo("NUMERIC(12,2)");
        assertThat(postgreSQLDialect.normalizeType(0, "timestamptz", 0, 0))
                .isEqualTo("TIMESTAMP WITH TIME ZONE");
        assertThat(postgreSQLDialect.normalizeType(0, "bool", 0, 0)).isEqualTo("BOOLEAN");
        // BIT widths are preserved in both dialects (M10c).
        assertThat(postgreSQLDialect.normalizeType(0, "bit", 8, 0)).isEqualTo("BIT(8)");
        assertThat(postgreSQLDialect.normalizeType(0, "custom_type", 0, 0)).isEqualTo("CUSTOM_TYPE");

        assertThat(mySQLDialect.normalizeType(0, "varchar", 64, 0)).isEqualTo("VARCHAR(64)");
        assertThat(mySQLDialect.normalizeType(0, "int", 0, 0)).isEqualTo("INT");
        assertThat(mySQLDialect.normalizeType(0, "bigint", 0, 0)).isEqualTo("BIGINT");
        assertThat(mySQLDialect.normalizeType(0, "decimal", 12, 2)).isEqualTo("DECIMAL(12,2)");
        assertThat(mySQLDialect.normalizeType(0, "datetime", 0, 0)).isEqualTo("DATETIME");
        assertThat(mySQLDialect.normalizeType(0, "tinyint", 0, 0)).isEqualTo("TINYINT");
        assertThat(mySQLDialect.normalizeType(0, "longtext", 0, 0)).isEqualTo("LONGTEXT");
        assertThat(mySQLDialect.normalizeType(0, "bit", 8, 0)).isEqualTo("BIT(8)");
        assertThat(mySQLDialect.normalizeType(0, "bit", 1, 0)).isEqualTo("BIT(1)");
        // Unsigned markers stay visible so the copy mapper can refuse them
        // explicitly instead of misreading the type.
        assertThat(mySQLDialect.normalizeType(0, "int unsigned", 0, 0)).isEqualTo("INT UNSIGNED");
        assertThat(mySQLDialect.normalizeType(0, "bigint unsigned", 0, 0))
                .isEqualTo("BIGINT UNSIGNED");
        assertThat(mySQLDialect.normalizeType(0, "custom", 0, 0)).isEqualTo("CUSTOM");
    }
}
