package io.github.datagenplorix.commonbase.governance.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Unit coverage for the Phase 5B Hive, Spark Thrift Server and Impala metadata
 * connectors. The tests do not need a live big data cluster: they cover
 * registry dispatch, advertised capabilities, JDBC URL validation, dialect
 * system-schema filtering and type normalization. The Hive/Spark/Impala JDBC
 * drivers are supplied by the deployment environment and are intentionally
 * absent from the build.
 */
class BigDataConnectorUnitTest {

    private final HiveDialect hiveDialect = new HiveDialect();
    private final SparkDialect sparkDialect = new SparkDialect();
    private final ImpalaDialect impalaDialect = new ImpalaDialect();
    private final List<JdbcDialect> bigDataDialects = List.of(hiveDialect, sparkDialect, impalaDialect);
    private final MetadataConnectorRegistry registry = new MetadataConnectorRegistry(List.of(
            new PostgreSQLMetadataConnector(),
            new MySQLMetadataConnector(),
            new HiveMetadataConnector(),
            new SparkMetadataConnector(),
            new ImpalaMetadataConnector()));

    @Test
    void registryAdvertisesBigDataSourceTypesWithScopedCapabilities() {
        List<SourceTypeInfo> types = registry.sourceTypes();
        assertThat(types).extracting(SourceTypeInfo::sourceType)
                .containsExactlyInAnyOrder("POSTGRESQL", "MYSQL", "HIVE", "SPARK", "IMPALA");
        assertThat(types)
                .filteredOn(type -> List.of("HIVE", "SPARK", "IMPALA").contains(type.sourceType()))
                .hasSize(3)
                .allSatisfy(type -> {
                    assertThat(type.label()).isNotBlank();
                    assertThat(type.capabilities())
                            .contains(
                                    MetadataCapabilities.SCHEMAS,
                                    MetadataCapabilities.TABLES,
                                    MetadataCapabilities.VIEWS,
                                    MetadataCapabilities.COLUMNS,
                                    MetadataCapabilities.COMMENTS)
                            .doesNotContain(
                                    MetadataCapabilities.PRIMARY_KEYS,
                                    MetadataCapabilities.INDEXES);
                });
        assertThat(registry.require("hive")).isInstanceOf(HiveMetadataConnector.class);
        assertThat(registry.require("SPARK")).isInstanceOf(SparkMetadataConnector.class);
        assertThat(registry.require("impala")).isInstanceOf(ImpalaMetadataConnector.class);
        assertThat(registry.supports("HIVE")).isTrue();
        assertThat(registry.supports("SPARK")).isTrue();
        assertThat(registry.supports("IMPALA")).isTrue();
        assertThat(registry.supports("HBASE")).isFalse();
        assertThat(registry.supports("PHOENIX")).isFalse();
        assertThat(registry.supports("KYLIN")).isFalse();
    }

    @Test
    void connectorsAdvertiseTheirSourceTypeLabelAndScheme() {
        MetadataConnector hive = registry.require("HIVE");
        assertThat(hive.sourceType()).isEqualTo("HIVE");
        assertThat(hive.label()).isEqualTo("Hive");
        assertThat(hive.jdbcUrlPrefix()).isEqualTo("jdbc:hive2://");
        assertThat(hive.supportsJdbcUrl("jdbc:hive2://hive:10000/analytics")).isTrue();
        assertThat(hive.supportsJdbcUrl("jdbc:impala://impala:21050/analytics")).isFalse();
        assertThat(hive.supportsJdbcUrl("JDBC:HIVE2://hive:10000/analytics")).isFalse();

        MetadataConnector spark = registry.require("SPARK");
        assertThat(spark.sourceType()).isEqualTo("SPARK");
        assertThat(spark.label()).isEqualTo("Spark");
        assertThat(spark.jdbcUrlPrefix()).isEqualTo("jdbc:hive2://");
        assertThat(spark.supportsJdbcUrl("jdbc:hive2://spark:10000/analytics")).isTrue();
        assertThat(spark.supportsJdbcUrl("jdbc:spark://spark:10000/analytics")).isFalse();
        assertThat(spark.supportsJdbcUrl("JDBC:HIVE2://spark:10000/analytics")).isFalse();

        MetadataConnector impala = registry.require("IMPALA");
        assertThat(impala.sourceType()).isEqualTo("IMPALA");
        assertThat(impala.label()).isEqualTo("Impala");
        assertThat(impala.jdbcUrlPrefix()).isEqualTo("jdbc:impala://");
        assertThat(impala.supportsJdbcUrl("jdbc:impala://impala:21050/analytics")).isTrue();
        assertThat(impala.supportsJdbcUrl("jdbc:hive2://impala:21050/analytics")).isFalse();
        assertThat(impala.supportsJdbcUrl("JDBC:IMPALA://impala:21050/analytics")).isFalse();
    }

    @Test
    void jdbcUrlValidationEnforcesTheSchemeAndRejectsEmbeddedPasswords() {
        registry.validateJdbcUrl("HIVE", "jdbc:hive2://hive:10000/analytics;auth=noSasl");
        registry.validateJdbcUrl("HIVE", "jdbc:hive2://hive:10000/analytics;transportMode=http;httpPath=cliservice");
        registry.validateJdbcUrl("SPARK", "jdbc:hive2://spark:10000/analytics");
        registry.validateJdbcUrl("IMPALA", "jdbc:impala://impala:21050/analytics;AuthMech=0");
        registry.validateJdbcUrl("IMPALA", "jdbc:impala://impala:21050/analytics;UID=analyst");

        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "HIVE", "jdbc:impala://impala:21050/analytics"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("jdbc:hive2://");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "SPARK", "jdbc:mysql://mysql:3306/analytics"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("jdbc:hive2://");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "IMPALA", "jdbc:hive2://hive:10000/analytics"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("jdbc:impala://");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "HIVE", "JDBC:HIVE2://hive:10000/analytics"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("lowercase prefix");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "IMPALA", "JDBC:IMPALA://impala:21050/analytics"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("lowercase prefix");

        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "HIVE", "jdbc:hive2://hive:10000/analytics?password=secret"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "HIVE", "jdbc:hive2://analyst:secret@hive:10000/analytics"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "HIVE", "jdbc:hive2://hive:10000/analytics;auth=noSasl;password=secret"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "SPARK", "jdbc:hive2://spark:10000/analytics;PWD=secret"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "IMPALA", "jdbc:impala://impala:21050/analytics;AuthMech=3;UID=impala;PWD=secret"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
    }

    @Test
    void jdbcUrlValidationRejectsCredentialBearingDriverParameters() {
        for (String url : List.of(
                "jdbc:hive2://hive:10000/analytics?trustStorePassword=secret",
                "jdbc:hive2://hive:10000/analytics?keyStorePassword=secret",
                "jdbc:hive2://hive:10000/analytics?sslTrustStorePassword=secret",
                "jdbc:hive2://hive:10000/analytics?sslKeyStorePassword=secret",
                "jdbc:hive2://hive:10000/analytics;trustStorePassword=secret",
                "jdbc:hive2://hive:10000/analytics;keyStorePassword=secret",
                "jdbc:hive2://hive:10000/analytics;SSLTrustStorePwd=secret",
                "jdbc:hive2://hive:10000/analytics;SSLKeyStorePwd=secret",
                "jdbc:hive2://hive:10000/analytics;SSLKEYSTOREPWD=secret")) {
            assertThatThrownBy(() -> registry.validateJdbcUrl("HIVE", url))
                    .as("hive URL %s", url)
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("password");
        }
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "SPARK", "jdbc:hive2://spark:10000/analytics;SSLTrustStorePwd=secret"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
        for (String url : List.of(
                "jdbc:impala://impala:21050/analytics;SSLTrustStorePwd=secret",
                "jdbc:impala://impala:21050/analytics;SSLKeyStorePwd=secret",
                "jdbc:impala://impala:21050/analytics?trustStorePassword=secret",
                "jdbc:impala://impala:21050/analytics?keyStorePassword=secret",
                "jdbc:impala://impala:21050/analytics;trustStorePassword=secret",
                "jdbc:impala://impala:21050/analytics?ssl=true;trustStorePassword=secret")) {
            assertThatThrownBy(() -> registry.validateJdbcUrl("IMPALA", url))
                    .as("impala URL %s", url)
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("password");
        }
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "POSTGRESQL", "jdbc:postgresql://postgres:5432/commonbase?sslpassword=secret"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "POSTGRESQL",
                "jdbc:postgresql://postgres:5432/commonbase?sslpasswordcallback=com.example.Callback"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "MYSQL", "jdbc:mysql://mysql:3306/commonbase?trustCertificateKeyStorePassword=secret"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "MYSQL", "jdbc:mysql://mysql:3306/commonbase?clientCertificateKeyStorePassword=secret"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("password");

        // Credential-free SSL and trust-store settings remain accepted.
        registry.validateJdbcUrl("POSTGRESQL",
                "jdbc:postgresql://postgres:5432/commonbase?ssl=true&sslmode=require"
                        + "&sslcert=/certs/client.crt&sslkey=/certs/client.pk8");
        registry.validateJdbcUrl("MYSQL",
                "jdbc:mysql://mysql:3306/commonbase?useSSL=true&requireSSL=true"
                        + "&trustCertificateKeyStoreUrl=/certs/truststore.jks"
                        + "&trustCertificateKeyStoreType=JKS");
        registry.validateJdbcUrl("HIVE",
                "jdbc:hive2://hive:10000/analytics;ssl=true;sslTrustStore=/certs/truststore.jks"
                        + ";sslTrustStoreType=JKS");
        registry.validateJdbcUrl("IMPALA",
                "jdbc:impala://impala:21050/analytics;SSL=1;SSLTrustStore=/certs/truststore.jks");
    }

    @Test
    void jdbcUrlValidationRejectsDangerousDriverParameters() {
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "POSTGRESQL", "jdbc:postgresql://postgres:5432/commonbase?preferQueryMode=simple"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("preferQueryMode");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "POSTGRESQL", "jdbc:postgresql://postgres:5432/commonbase?preferQueryMode=SIMPLE"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("preferQueryMode");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "POSTGRESQL",
                "jdbc:postgresql://postgres:5432/commonbase?socketFactory=com.example.SocketFactory"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("disallowed");
        for (String url : List.of(
                "jdbc:mysql://mysql:3306/commonbase?allowMultiQueries=true",
                "jdbc:mysql://mysql:3306/commonbase?allowMultiQueries=TRUE",
                "jdbc:mysql://mysql:3306/commonbase?allowMultiQueries=1",
                "jdbc:mysql://mysql:3306/commonbase?allowLoadLocalInfile=true",
                "jdbc:mysql://mysql:3306/commonbase?allowLoadLocalInfile=1",
                "jdbc:mysql://mysql:3306/commonbase?allowUrlInLocalInfile=true",
                "jdbc:mysql://mysql:3306/commonbase?autoDeserialize=true",
                "jdbc:mysql://mysql:3306/commonbase?allowLoadLocalInfileInPath=/tmp",
                "jdbc:mysql://mysql:3306/commonbase?statementInterceptors=com.example.Interceptor",
                "jdbc:mysql://mysql:3306/commonbase?queryInterceptors=com.example.Interceptor",
                "jdbc:mysql://mysql:3306/commonbase?socketFactory=com.example.SocketFactory",
                "jdbc:mysql://mysql:3306/commonbase?authenticationPlugins=com.example.Plugin",
                "jdbc:mysql://mysql:3306/commonbase?allowMultiQueries=false&allowMultiQueries=true",
                "jdbc:mysql://mysql:3306/commonbase?allowMultiQueries=true;useSSL=false",
                "jdbc:mysql://mysql:3306/commonbase?useSSL=false;allowLoadLocalInfile=true",
                "jdbc:mysql://mysql:3306/commonbase?%61llowMultiQueries=%74rue")) {
            assertThatThrownBy(() -> registry.validateJdbcUrl("MYSQL", url))
                    .as("mysql URL %s", url)
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("disallowed");
        }
        // Hive/Impala semicolon properties go through the same parameter scan.
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "HIVE", "jdbc:hive2://hive:10000/analytics;allowMultiQueries=true"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("disallowed");
        assertThatThrownBy(() -> registry.validateJdbcUrl(
                "IMPALA", "jdbc:impala://impala:21050/analytics;preferQueryMode=simple"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("disallowed");

        // Explicitly safe values and normal tuning parameters remain accepted.
        registry.validateJdbcUrl("POSTGRESQL",
                "jdbc:postgresql://postgres:5432/commonbase?preferQueryMode=extended"
                        + "&connectTimeout=10&socketTimeout=30&ApplicationName=governance");
        registry.validateJdbcUrl("MYSQL",
                "jdbc:mysql://mysql:3306/commonbase?allowMultiQueries=false"
                        + "&allowLoadLocalInfile=false&autoDeserialize=false"
                        + "&useCursorFetch=true&connectTimeout=10000&socketTimeout=30000");
        registry.validateJdbcUrl("HIVE",
                "jdbc:hive2://hive:10000/analytics;transportMode=http;httpPath=cliservice");
    }

    @Test
    void dangerousParametersAreRejectedBeforeAnyConnectionIsOpened() {
        ConnectionTestResult postgres = new PostgreSQLMetadataConnector().testConnection(
                new ConnectorConfig(
                        "jdbc:postgresql://192.0.2.1:5432/nope?preferQueryMode=simple",
                        "user", "TopSecret"));
        assertThat(postgres.success()).isFalse();
        assertThat(postgres.message()).contains("preferQueryMode").doesNotContain("TopSecret");

        ConnectionTestResult hive = new HiveMetadataConnector().testConnection(
                new ConnectorConfig(
                        "jdbc:hive2://192.0.2.1:10000/default?allowMultiQueries=true",
                        "user", "TopSecret"));
        assertThat(hive.success()).isFalse();
        assertThat(hive.message()).contains("allowMultiQueries").doesNotContain("TopSecret");
    }

    @Test
    void listSchemasUsesShowDatabasesWithQueryTimeout() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        ResultSet resultSet = mock(ResultSet.class);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("show databases")).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true, true, false);
        when(resultSet.getString(1)).thenReturn("zeta", "analytics");

        List<String> schemas = hiveDialect.listSchemas(connection);

        assertThat(schemas).containsExactly("analytics", "zeta");
        verify(statement).setQueryTimeout(30);
    }

    @Test
    void listSchemasFallsBackToJdbcMetadataWhenShowDatabasesFails() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        ResultSet resultSet = mock(ResultSet.class);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("show databases"))
                .thenThrow(new SQLException("show databases is not supported"));
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.getSchemas()).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true, false);
        when(resultSet.getString(1)).thenReturn("analytics");

        assertThat(sparkDialect.listSchemas(connection)).containsExactly("analytics");
        verify(connection).getMetaData();
    }

    @Test
    void unsupportedKeysIndexesAndCommentQueriesAreNotFabricated() throws Exception {
        Connection connection = mock(Connection.class);
        for (JdbcDialect dialect : bigDataDialects) {
            assertThat(dialect.readPrimaryKey(connection, "analytics", "orders")).isNull();
            assertThat(dialect.readIndexes(connection, "analytics", "orders")).isEmpty();
            // Table/column comments come from the REMARKS columns of
            // DatabaseMetaData; no provider-specific comment SQL is executed.
            assertThat(dialect.readTableComments(connection, "analytics")).isEmpty();
            assertThat(dialect.readColumnComments(connection, "analytics")).isEmpty();
            verifyNoInteractions(connection);
        }
    }

    @Test
    void bigDataDialectsAvoidUnsupportedUrlParametersAndUseBoundedTimeouts() {
        String hiveUrl = "jdbc:hive2://hive:10000/analytics;auth=noSasl";
        String impalaUrl = "jdbc:impala://impala:21050/analytics;AuthMech=0";
        assertThat(hiveDialect.applyTimeoutDefaults(hiveUrl)).isEqualTo(hiveUrl);
        assertThat(sparkDialect.applyTimeoutDefaults(hiveUrl)).isEqualTo(hiveUrl);
        assertThat(impalaDialect.applyTimeoutDefaults(impalaUrl)).isEqualTo(impalaUrl);
        for (JdbcDialect dialect : bigDataDialects) {
            assertThat(dialect.validationQuery()).isEqualTo("select 1");
            // null lets the driver return managed, external, view and
            // materialized-view relations alike; AbstractJdbcMetadataConnector
            // classifies any type containing VIEW as a view.
            assertThat(dialect.tableTypes()).isNull();
            assertThat(dialect.connectTimeoutSeconds()).isEqualTo(10);
            assertThat(dialect.queryTimeoutSeconds()).isEqualTo(30);
            assertThat(dialect.catalogFor("analytics")).isNull();
            assertThat(dialect.schemaPatternFor("analytics")).isEqualTo("analytics");
        }
    }

    @Test
    void bigDataDialectsFilterOnlyTheirSystemSchemas() {
        for (String schema : List.of("information_schema", "INFORMATION_SCHEMA", "sys", "SYS", "", " ")) {
            assertThat(hiveDialect.isSystemSchema(schema)).as("hive system schema '%s'", schema).isTrue();
        }
        assertThat(hiveDialect.isSystemSchema(null)).isTrue();
        assertThat(hiveDialect.isSystemSchema("default")).isFalse();
        assertThat(hiveDialect.isSystemSchema("analytics")).isFalse();

        for (String schema : List.of("information_schema", "INFORMATION_SCHEMA", "global_temp", "GLOBAL_TEMP")) {
            assertThat(sparkDialect.isSystemSchema(schema)).as("spark system schema '%s'", schema).isTrue();
        }
        assertThat(sparkDialect.isSystemSchema(null)).isTrue();
        assertThat(sparkDialect.isSystemSchema("default")).isFalse();
        assertThat(sparkDialect.isSystemSchema("analytics")).isFalse();

        for (String schema : List.of(
                "information_schema", "INFORMATION_SCHEMA", "_impala_builtins", "_IMPALA_BUILTINS")) {
            assertThat(impalaDialect.isSystemSchema(schema)).as("impala system schema '%s'", schema).isTrue();
        }
        assertThat(impalaDialect.isSystemSchema(null)).isTrue();
        assertThat(impalaDialect.isSystemSchema("default")).isFalse();
        assertThat(impalaDialect.isSystemSchema("analytics")).isFalse();
    }

    @Test
    void bigDataDialectsNormalizeHiveFamilyTypeNames() {
        assertThat(hiveDialect.normalizeType(0, "tinyint", 0, 0)).isEqualTo("TINYINT");
        assertThat(hiveDialect.normalizeType(0, "smallint", 0, 0)).isEqualTo("SMALLINT");
        assertThat(hiveDialect.normalizeType(0, "int", 0, 0)).isEqualTo("INT");
        assertThat(hiveDialect.normalizeType(0, "integer", 0, 0)).isEqualTo("INT");
        assertThat(hiveDialect.normalizeType(0, "bigint", 0, 0)).isEqualTo("BIGINT");
        assertThat(hiveDialect.normalizeType(0, "boolean", 0, 0)).isEqualTo("BOOLEAN");
        assertThat(hiveDialect.normalizeType(0, "float", 0, 0)).isEqualTo("FLOAT");
        assertThat(hiveDialect.normalizeType(0, "double", 0, 0)).isEqualTo("DOUBLE");
        assertThat(hiveDialect.normalizeType(0, "string", 0, 0)).isEqualTo("STRING");
        assertThat(hiveDialect.normalizeType(0, "varchar", 64, 0)).isEqualTo("VARCHAR(64)");
        assertThat(hiveDialect.normalizeType(0, "char", 8, 0)).isEqualTo("CHAR(8)");
        assertThat(hiveDialect.normalizeType(0, "decimal", 12, 2)).isEqualTo("DECIMAL(12,2)");
        assertThat(hiveDialect.normalizeType(0, "decimal", 10, 0)).isEqualTo("DECIMAL(10)");
        assertThat(hiveDialect.normalizeType(0, "DECIMAL(10, 2)", 0, 0)).isEqualTo("DECIMAL(10,2)");
        assertThat(hiveDialect.normalizeType(0, "varchar(32)", 0, 0)).isEqualTo("VARCHAR(32)");
        assertThat(hiveDialect.normalizeType(0, "binary", 0, 0)).isEqualTo("BINARY");
        assertThat(hiveDialect.normalizeType(0, "date", 0, 0)).isEqualTo("DATE");
        assertThat(hiveDialect.normalizeType(0, "timestamp", 0, 0)).isEqualTo("TIMESTAMP");
        assertThat(hiveDialect.normalizeType(0, "timestamp with local time zone", 0, 0))
                .isEqualTo("TIMESTAMP WITH LOCAL TIME ZONE");
        assertThat(hiveDialect.normalizeType(0, "interval_year_month", 0, 0))
                .isEqualTo("INTERVAL_YEAR_MONTH");
        assertThat(hiveDialect.normalizeType(0, "array", 0, 0)).isEqualTo("ARRAY");
        assertThat(hiveDialect.normalizeType(0, "map", 0, 0)).isEqualTo("MAP");
        assertThat(hiveDialect.normalizeType(0, "struct", 0, 0)).isEqualTo("STRUCT");
        assertThat(hiveDialect.normalizeType(0, "custom_type", 0, 0)).isEqualTo("CUSTOM_TYPE");
        assertThat(hiveDialect.normalizeType(0, null, 0, 0)).isEqualTo("UNKNOWN");
        assertThat(hiveDialect.normalizeType(0, " ", 0, 0)).isEqualTo("UNKNOWN");

        assertThat(sparkDialect.normalizeType(0, "timestamp_ntz", 0, 0)).isEqualTo("TIMESTAMP_NTZ");
        assertThat(sparkDialect.normalizeType(0, "interval day to second", 0, 0))
                .isEqualTo("INTERVAL DAY TO SECOND");
        assertThat(sparkDialect.normalizeType(0, "varchar(32)", 0, 0)).isEqualTo("VARCHAR(32)");
        assertThat(sparkDialect.normalizeType(0, "bigint", 0, 0)).isEqualTo("BIGINT");
        assertThat(sparkDialect.normalizeType(0, "void", 0, 0)).isEqualTo("VOID");

        assertThat(impalaDialect.normalizeType(0, "char", 5, 0)).isEqualTo("CHAR(5)");
        assertThat(impalaDialect.normalizeType(0, "decimal(12, 4)", 0, 0)).isEqualTo("DECIMAL(12,4)");
        assertThat(impalaDialect.normalizeType(0, "string", 0, 0)).isEqualTo("STRING");
        assertThat(impalaDialect.normalizeType(0, "timestamp", 0, 0)).isEqualTo("TIMESTAMP");
        assertThat(impalaDialect.normalizeType(0, "complex", 0, 0)).isEqualTo("COMPLEX");
        assertThat(impalaDialect.normalizeType(0, "struct", 0, 0)).isEqualTo("STRUCT");
    }

    @Test
    void bigDataConnectorsRejectPasswordsEmbeddedInTheJdbcUrlWithoutLeakingThem() {
        ConnectionTestResult hive = new HiveMetadataConnector().testConnection(
                new ConnectorConfig(
                        "jdbc:hive2://hive:10000/analytics;password=TopSecret", "analyst", "TopSecret"));
        assertThat(hive.success()).isFalse();
        assertThat(hive.message()).doesNotContain("TopSecret");

        ConnectionTestResult spark = new SparkMetadataConnector().testConnection(
                new ConnectorConfig(
                        "jdbc:hive2://spark:10000/analytics?trustStorePassword=TopSecret",
                        "analyst", "TopSecret"));
        assertThat(spark.success()).isFalse();
        assertThat(spark.message()).doesNotContain("TopSecret");

        ConnectionTestResult impala = new ImpalaMetadataConnector().testConnection(
                new ConnectorConfig(
                        "jdbc:impala://impala:21050/analytics;UID=impala;PWD=TopSecret", "impala", "TopSecret"));
        assertThat(impala.success()).isFalse();
        assertThat(impala.message()).doesNotContain("TopSecret");
    }
}
