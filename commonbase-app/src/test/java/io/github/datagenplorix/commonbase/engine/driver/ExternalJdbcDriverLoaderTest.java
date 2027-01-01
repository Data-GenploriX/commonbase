package io.github.datagenplorix.commonbase.engine.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;

import io.github.datagenplorix.commonbase.engine.QueryHandle;
import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.QueryResult;
import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverLoadReport.DirectoryStatus;
import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverLoadReport.FamilyStatus;
import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverStartupReporter.Level;
import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverStartupReporter.LogEntry;
import io.github.datagenplorix.commonbase.engine.jdbc.HiveQueryEngine;
import io.github.datagenplorix.commonbase.engine.jdbc.ImpalaQueryEngine;
import io.github.datagenplorix.commonbase.engine.jdbc.SparkQueryEngine;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngine;
import io.github.datagenplorix.commonbase.engine.spi.QueryExecutionRequest;
import io.github.datagenplorix.commonbase.governance.connector.ColumnMetadata;
import io.github.datagenplorix.commonbase.governance.connector.ConnectorConfig;
import io.github.datagenplorix.commonbase.governance.connector.HiveMetadataConnector;
import io.github.datagenplorix.commonbase.governance.connector.ImpalaMetadataConnector;
import io.github.datagenplorix.commonbase.governance.connector.SchemaMetadata;
import io.github.datagenplorix.commonbase.governance.connector.TableMetadata;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;

/**
 * Unit and no-cluster integration coverage for the external Hive/Spark/Impala
 * JDBC driver loader. Driver jars are generated at test time; no driver
 * dependency or binary stub is committed, and no big-data cluster is needed.
 */
class ExternalJdbcDriverLoaderTest {

    @TempDir
    Path tempDir;

    private final List<ExternalJdbcDriverLoader> loaders = new ArrayList<>();

    @AfterEach
    void closeLoaders() {
        for (ExternalJdbcDriverLoader loader : loaders) {
            loader.close();
        }
        loaders.clear();
    }

    @Test
    void unconfiguredDirectoryDisablesLoading() {
        ExternalDriverProperties defaults = new ExternalDriverProperties();
        assertThat(defaults.getDirectory()).isEmpty();
        assertThat(defaults.isFailFast()).isFalse();

        ExternalJdbcDriverLoader loader = new ExternalJdbcDriverLoader(defaults);
        loaders.add(loader);

        assertThat(loader.report().configured()).isFalse();
        assertThat(loader.report().directoryStatus()).isEqualTo(DirectoryStatus.DISABLED);
        assertThat(loader.report().hasErrors()).isFalse();
        assertThat(loader.report().families())
                .allSatisfy(family -> assertThat(family.status()).isEqualTo(FamilyStatus.SKIPPED));
    }

    @Test
    void emptyConfiguredDirectoryIsNotAnError() throws Exception {
        Path directory = drivers("empty-drivers");
        ExternalDriverProperties properties = new ExternalDriverProperties();
        properties.setDirectory(directory.toString());
        properties.setFailFast(true);

        ExternalJdbcDriverLoader loader = new ExternalJdbcDriverLoader(properties);
        loaders.add(loader);

        assertThat(loader.report().directoryStatus()).isEqualTo(DirectoryStatus.EMPTY);
        assertThat(loader.report().hasErrors()).isFalse();
        assertThat(loader.report().families())
                .allSatisfy(family -> assertThat(family.status()).isEqualTo(FamilyStatus.NOT_FOUND));
    }

    @Test
    void loadsStubDriversAndRunsQueriesThroughRealAdapters() throws Exception {
        Path directory = drivers("query-drivers");
        ExternalDriverTestJars.hiveJar(directory, "hive-jdbc-stub.jar");
        ExternalDriverTestJars.impalaJar(directory, "impala-jdbc-stub.jar");

        ExternalJdbcDriverLoader loader = load(directory.toString(), false);

        assertThat(loader.report().directoryStatus()).isEqualTo(DirectoryStatus.OK);
        assertThat(loader.report().hasErrors()).isFalse();
        assertThat(loader.report().families()).anySatisfy(family -> {
            assertThat(family.family()).isEqualTo(ExternalDriverFamily.HIVE);
            assertThat(family.status()).isEqualTo(FamilyStatus.LOADED);
            assertThat(family.driverClass()).isEqualTo("org.apache.hive.jdbc.HiveDriver");
            assertThat(family.driverVersion()).isEqualTo("9.2");
            assertThat(family.jarFile()).isEqualTo("hive-jdbc-stub.jar");
            assertThat(family.family().sourceTypes()).containsExactly("HIVE", "SPARK");
        });
        assertThat(loader.report().families()).anySatisfy(family -> {
            assertThat(family.family()).isEqualTo(ExternalDriverFamily.IMPALA);
            assertThat(family.status()).isEqualTo(FamilyStatus.LOADED);
            assertThat(family.driverClass()).isEqualTo("com.cloudera.impala.jdbc.Driver");
            assertThat(family.driverVersion()).isEqualTo("6.1");
            assertThat(family.jarFile()).isEqualTo("impala-jdbc-stub.jar");
        });
        assertThat(DriverManager.getDriver("jdbc:hive2://hive:10000/default")).isNotNull();
        assertThat(DriverManager.getDriver("jdbc:impala://impala:21050/default")).isNotNull();

        assertQueryRows(new HiveQueryEngine(new QueryProperties()), "HIVE", "jdbc:hive2://hive:10000/default");
        assertQueryRows(new SparkQueryEngine(new QueryProperties()), "SPARK", "jdbc:hive2://spark:10000/default");
        assertQueryRows(
                new ImpalaQueryEngine(new QueryProperties()), "IMPALA", "jdbc:impala://impala:21050/default");
    }

    @Test
    void metadataConnectorsUseExternallyLoadedDrivers() throws Exception {
        Path directory = drivers("metadata-drivers");
        ExternalDriverTestJars.hiveJar(directory, "hive-jdbc-stub.jar");
        ExternalDriverTestJars.impalaJar(directory, "impala-jdbc-stub.jar");
        load(directory.toString(), false);

        SchemaMetadata hive = new HiveMetadataConnector().readMetadata(
                new ConnectorConfig("jdbc:hive2://hive:10000/default", "tester", "secret"), "analytics");
        SchemaMetadata impala = new ImpalaMetadataConnector().readMetadata(
                new ConnectorConfig("jdbc:impala://impala:21050/default", "tester", "secret"), "analytics");

        assertMetadata(hive);
        assertMetadata(impala);
    }

    @Test
    void nonAllowlistedDriverClassIsNeverLoadedOrRegistered() throws Exception {
        Path directory = drivers("non-allowlisted");
        ExternalDriverTestJars.nonAllowlistedJar(directory, "evil-driver.jar");

        ExternalJdbcDriverLoader loader = load(directory.toString(), false);

        assertThat(loader.report().directoryStatus()).isEqualTo(DirectoryStatus.OK);
        assertThat(loader.report().families())
                .allSatisfy(family -> assertThat(family.status()).isEqualTo(FamilyStatus.NOT_FOUND));
        assertThatThrownBy(() -> DriverManager.getDriver("jdbc:hive2://hive:10000/default"))
                .isInstanceOf(SQLException.class);
    }

    @Test
    void impalaLegacyDriverClassNameIsAccepted() throws Exception {
        Path directory = drivers("impala-legacy");
        ExternalDriverTestJars.impalaLegacyJar(directory, "impala-jdbc41-stub.jar");

        ExternalJdbcDriverLoader loader = load(directory.toString(), false);

        assertThat(loader.report().families()).anySatisfy(family -> {
            assertThat(family.family()).isEqualTo(ExternalDriverFamily.IMPALA);
            assertThat(family.status()).isEqualTo(FamilyStatus.LOADED);
            assertThat(family.driverClass()).isEqualTo("com.cloudera.impala.jdbc41.Driver");
            assertThat(family.driverVersion()).isEqualTo("5.0");
        });
        assertQueryRows(
                new ImpalaQueryEngine(new QueryProperties()), "IMPALA", "jdbc:impala://impala:21050/default");
    }

    @Test
    void nonDriverClassFailsSafelyAndHonoursFailFast() throws Exception {
        Path directory = drivers("wrong-type");
        ExternalDriverTestJars.wrongTypeHiveJar(directory, "hive-wrong.jar");

        ExternalJdbcDriverLoader warnOnly = load(directory.toString(), false);

        assertThat(warnOnly.report().directoryStatus()).isEqualTo(DirectoryStatus.OK);
        assertThat(warnOnly.report().families()).anySatisfy(family -> {
            assertThat(family.family()).isEqualTo(ExternalDriverFamily.HIVE);
            assertThat(family.status()).isEqualTo(FamilyStatus.FAILED);
            assertThat(family.reason()).contains("java.sql.Driver");
        });
        assertThat(warnOnly.report().hasErrors()).isTrue();
        assertThatThrownBy(() -> DriverManager.getDriver("jdbc:hive2://hive:10000/default"))
                .isInstanceOf(SQLException.class);

        ExternalDriverProperties properties = new ExternalDriverProperties();
        properties.setDirectory(directory.toString());
        properties.setFailFast(true);
        assertThatThrownBy(() -> new ExternalJdbcDriverLoader(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("external JDBC driver loading failed")
                .hasMessageContaining("HIVE/SPARK")
                .satisfies(exception -> assertThat(exception.getMessage()).doesNotContain(tempDir.toString()));
    }

    @Test
    void duplicateDriverJarsAreRejectedAsAmbiguous() throws Exception {
        Path directory = drivers("duplicate-drivers");
        ExternalDriverTestJars.hiveJar(directory, "hive-a.jar");
        ExternalDriverTestJars.hiveJar(directory, "hive-b.jar");

        ExternalJdbcDriverLoader loader = load(directory.toString(), false);

        assertThat(loader.report().directoryStatus()).isEqualTo(DirectoryStatus.OK);
        assertThat(loader.report().families()).anySatisfy(family -> {
            assertThat(family.family()).isEqualTo(ExternalDriverFamily.HIVE);
            assertThat(family.status()).isEqualTo(FamilyStatus.AMBIGUOUS);
            assertThat(family.reason()).contains("hive-a.jar").contains("hive-b.jar");
        });
        assertThat(loader.report().hasErrors()).isTrue();
        assertThatThrownBy(() -> DriverManager.getDriver("jdbc:hive2://hive:10000/default"))
                .isInstanceOf(SQLException.class);
    }

    @Test
    void invalidJarsAndSymlinkedEntriesAreRejected() throws Exception {
        Path corruptDirectory = drivers("corrupt-drivers");
        Files.writeString(corruptDirectory.resolve("broken.jar"), "this is not a zip archive");
        ExternalJdbcDriverLoader corrupt = load(corruptDirectory.toString(), false);
        assertThat(corrupt.report().directoryStatus()).isEqualTo(DirectoryStatus.INVALID);
        assertThat(corrupt.report().directoryErrors())
                .anySatisfy(error -> assertThat(error).contains("invalid jar file: broken.jar"));
        assertThat(corrupt.report().families())
                .allSatisfy(family -> assertThat(family.status()).isEqualTo(FamilyStatus.SKIPPED));
        assertThat(corrupt.report().hasErrors()).isTrue();

        Path outside = drivers("outside-drivers");
        Path outsideJar = ExternalDriverTestJars.hiveJar(outside, "hive-outside.jar");
        Path linkedDirectory = drivers("linked-drivers");
        try {
            Files.createSymbolicLink(linkedDirectory.resolve("linked.jar"), outsideJar);
        } catch (UnsupportedOperationException | IOException | SecurityException exception) {
            Assumptions.assumeTrue(false, "symbolic links are not available: " + exception.getClass().getSimpleName());
        }
        ExternalJdbcDriverLoader linked = load(linkedDirectory.toString(), false);
        assertThat(linked.report().directoryStatus()).isEqualTo(DirectoryStatus.INVALID);
        assertThat(linked.report().directoryErrors())
                .anySatisfy(error -> assertThat(error).contains("symbolic links are not allowed: linked.jar"));
        assertThatThrownBy(() -> DriverManager.getDriver("jdbc:hive2://hive:10000/default"))
                .isInstanceOf(SQLException.class);
    }

    @Test
    void jarCountAndSizeLimitsAreEnforced() throws Exception {
        Path directory = drivers("limit-drivers");
        ExternalDriverTestJars.hiveJar(directory, "hive-a.jar");
        ExternalDriverTestJars.hiveJar(directory, "hive-b.jar");
        ExternalDriverProperties properties = new ExternalDriverProperties();
        properties.setDirectory(directory.toString());

        ExternalJdbcDriverLoader countLimited = ExternalJdbcDriverLoader.create(
                properties, new ExternalJdbcDriverLoader.Limits(1, 1024L * 1024L, 4L * 1024L * 1024L));
        loaders.add(countLimited);
        assertThat(countLimited.report().directoryStatus()).isEqualTo(DirectoryStatus.INVALID);
        assertThat(countLimited.report().directoryErrors())
                .anySatisfy(error -> assertThat(error).contains("too many jar files"));

        ExternalJdbcDriverLoader sizeLimited = ExternalJdbcDriverLoader.create(
                properties, new ExternalJdbcDriverLoader.Limits(10, 16L, 4L * 1024L * 1024L));
        loaders.add(sizeLimited);
        assertThat(sizeLimited.report().directoryErrors())
                .anySatisfy(error -> assertThat(error).contains("jar file exceeds the size limit"));

        ExternalJdbcDriverLoader totalLimited = ExternalJdbcDriverLoader.create(
                properties, new ExternalJdbcDriverLoader.Limits(10, 1024L * 1024L, 16L));
        loaders.add(totalLimited);
        assertThat(totalLimited.report().directoryErrors())
                .anySatisfy(error -> assertThat(error).contains("total jar size exceeds the limit"));
    }

    @Test
    void failFastAbortsOnInvalidConfigurationWithoutLeakingPaths() {
        Path missing = tempDir.resolve("missing-drivers");
        ExternalDriverProperties properties = new ExternalDriverProperties();
        properties.setDirectory(missing.toString());
        properties.setFailFast(true);

        assertThatThrownBy(() -> new ExternalJdbcDriverLoader(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("external JDBC driver loading failed")
                .hasMessageContaining("does not exist")
                .satisfies(exception -> assertThat(exception.getMessage()).doesNotContain(tempDir.toString()));

        ExternalDriverProperties warnOnlyProperties = new ExternalDriverProperties();
        warnOnlyProperties.setDirectory(missing.toString());
        ExternalJdbcDriverLoader warnOnly = new ExternalJdbcDriverLoader(warnOnlyProperties);
        loaders.add(warnOnly);
        assertThat(warnOnly.report().directoryStatus()).isEqualTo(DirectoryStatus.INVALID);
        assertThat(warnOnly.report().hasErrors()).isTrue();
        assertThat(warnOnly.report().directoryName()).isEqualTo("missing-drivers");
    }

    @Test
    void closingTheLoaderDeregistersTheDriver() throws Exception {
        Path directory = drivers("close-drivers");
        ExternalDriverTestJars.hiveJar(directory, "hive-stub.jar");
        ExternalJdbcDriverLoader loader = load(directory.toString(), false);

        assertThat(DriverManager.getDriver("jdbc:hive2://hive:10000/default")).isNotNull();

        loader.close();

        assertThatThrownBy(() -> DriverManager.getDriver("jdbc:hive2://hive:10000/default"))
                .isInstanceOf(SQLException.class);
    }

    @Test
    void startupDiagnosticsDescribeLoadedAndInvalidDriversWithoutAbsolutePaths() throws Exception {
        Path loadedDirectory = drivers("diagnostic-drivers");
        ExternalDriverTestJars.hiveJar(loadedDirectory, "hive-jdbc-stub.jar");
        ExternalJdbcDriverLoader loaded = load(loadedDirectory.toString(), false);
        ExternalDriverStartupReporter loadedReporter = new ExternalDriverStartupReporter(loaded);
        List<LogEntry> loadedLines = ExternalDriverStartupReporter.describe(loaded.report());
        assertThat(loadedLines).anySatisfy(line -> {
            assertThat(line.level()).isEqualTo(Level.INFO);
            assertThat(line.message())
                    .contains("org.apache.hive.jdbc.HiveDriver")
                    .contains("9.2")
                    .contains("hive-jdbc-stub.jar");
        });
        assertThat(loadedLines).anySatisfy(line -> {
            assertThat(line.level()).isEqualTo(Level.WARN);
            assertThat(line.message()).contains("IMPALA").contains("not installed");
        });
        assertThat(loadedLines).allSatisfy(line -> assertThat(line.message()).doesNotContain(tempDir.toString()));
        loadedReporter.run(null);

        Path brokenDirectory = drivers("broken-diagnostics");
        Files.writeString(brokenDirectory.resolve("broken.jar"), "not a jar");
        ExternalJdbcDriverLoader broken = load(brokenDirectory.toString(), false);
        List<LogEntry> brokenLines = ExternalDriverStartupReporter.describe(broken.report());
        assertThat(brokenLines).anySatisfy(line -> {
            assertThat(line.level()).isEqualTo(Level.ERROR);
            assertThat(line.message()).contains("invalid jar file: broken.jar");
        });
        assertThat(brokenLines).allSatisfy(line -> assertThat(line.message()).doesNotContain(tempDir.toString()));
        new ExternalDriverStartupReporter(broken).run(null);
    }

    @Test
    void propertiesBindEnvironmentVariablesAndDefaults() {
        ExternalDriverProperties defaults = new ExternalDriverProperties();
        assertThat(defaults.getDirectory()).isEmpty();
        assertThat(defaults.isFailFast()).isFalse();

        Map<String, Object> environmentVariables = new HashMap<>();
        environmentVariables.put("COMMONBASE_ENGINE_EXTERNAL_DRIVERS_DIRECTORY", "/opt/commonbase/jdbc-drivers");
        environmentVariables.put("COMMONBASE_ENGINE_EXTERNAL_DRIVERS_FAIL_FAST", "true");
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources()
                .addFirst(new SystemEnvironmentPropertySource("testEnvironment", environmentVariables));

        ExternalDriverProperties bound = Binder.get(environment)
                .bind("commonbase.engine.external-drivers", Bindable.of(ExternalDriverProperties.class))
                .orElseThrow(() -> new IllegalStateException("external driver properties did not bind"));

        assertThat(bound.getDirectory()).isEqualTo("/opt/commonbase/jdbc-drivers");
        assertThat(bound.isFailFast()).isTrue();
    }

    private ExternalJdbcDriverLoader load(String directory, boolean failFast) {
        ExternalDriverProperties properties = new ExternalDriverProperties();
        properties.setDirectory(directory);
        properties.setFailFast(failFast);
        ExternalJdbcDriverLoader loader = new ExternalJdbcDriverLoader(properties);
        loaders.add(loader);
        return loader;
    }

    private Path drivers(String name) throws IOException {
        return Files.createDirectories(tempDir.resolve(name));
    }

    private static void assertQueryRows(QueryEngine engine, String sourceType, String jdbcUrl) {
        QueryExecutionRequest request = new QueryExecutionRequest(
                "query-" + sourceType,
                new DataSourceConnection(
                        1L, "external-driver-test", sourceType, jdbcUrl, "tester", "secret"),
                "select id, name from stub_table",
                List.of(),
                5,
                10,
                50);
        QueryHandle handle = engine.execute(request);
        try {
            QueryResult result = handle.awaitResult();
            try (result) {
                assertThat(result.columnNames()).containsExactly("id", "name");
                assertThat(result.rows().next()).containsExactly(1, "alpha");
                assertThat(result.rows().next()).containsExactly(2, "beta");
                assertThat(result.rows().next()).isNull();
            }
        } finally {
            handle.close();
        }
    }

    private static void assertMetadata(SchemaMetadata metadata) {
        assertThat(metadata.schema()).isEqualTo("analytics");
        assertThat(metadata.tables()).extracting(TableMetadata::name).containsExactly("orders", "orders_view");

        TableMetadata orders = metadata.tables().get(0);
        assertThat(orders.type()).isEqualTo(TableMetadata.TABLE);
        assertThat(orders.comment()).isEqualTo("orders table");
        assertThat(orders.indexes()).isEmpty();
        assertThat(orders.columns()).extracting(ColumnMetadata::name)
                .containsExactly("order_id", "customer_id");
        assertThat(orders.columns()).extracting(ColumnMetadata::dataType)
                .containsExactly("INT", "BIGINT");
        assertThat(orders.columns()).extracting(ColumnMetadata::nullable)
                .containsExactly(false, true);
        assertThat(orders.columns()).extracting(ColumnMetadata::comment)
                .containsExactly("order id", "customer id");

        TableMetadata view = metadata.tables().get(1);
        assertThat(view.type()).isEqualTo(TableMetadata.VIEW);
        assertThat(view.comment()).isEqualTo("orders view");
    }
}
