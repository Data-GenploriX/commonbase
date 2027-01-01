package io.github.datagenplorix.commonbase.engine.realenv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.engine.QueryHandle;
import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.QueryResult;
import io.github.datagenplorix.commonbase.engine.RowStream;
import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverLoadReport;
import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverProperties;
import io.github.datagenplorix.commonbase.engine.driver.ExternalJdbcDriverLoader;
import io.github.datagenplorix.commonbase.engine.jdbc.HiveQueryEngine;
import io.github.datagenplorix.commonbase.engine.jdbc.ImpalaQueryEngine;
import io.github.datagenplorix.commonbase.engine.jdbc.SparkQueryEngine;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngine;
import io.github.datagenplorix.commonbase.engine.spi.QueryExecutionRequest;
import io.github.datagenplorix.commonbase.governance.connector.ColumnMetadata;
import io.github.datagenplorix.commonbase.governance.connector.ConnectorConfig;
import io.github.datagenplorix.commonbase.governance.connector.HiveMetadataConnector;
import io.github.datagenplorix.commonbase.governance.connector.ImpalaMetadataConnector;
import io.github.datagenplorix.commonbase.governance.connector.MetadataConnector;
import io.github.datagenplorix.commonbase.governance.connector.SchemaMetadata;
import io.github.datagenplorix.commonbase.governance.connector.SparkMetadataConnector;
import io.github.datagenplorix.commonbase.governance.connector.TableMetadata;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;

/**
 * Opt-in real-environment acceptance for the external Hive/Spark/Impala JDBC
 * driver loader. It is skipped unless {@code -Dcommonbase.realenv=true} is
 * supplied, so it never affects the default test suite.
 *
 * <p>Each configured environment is described by system properties:</p>
 * <pre>
 * -Dcommonbase.realenv.&lt;name&gt;.sourceType=SPARK|HIVE|IMPALA
 * -Dcommonbase.realenv.&lt;name&gt;.jdbcUrl=jdbc:hive2://127.0.0.1:10100/default
 * -Dcommonbase.realenv.&lt;name&gt;.driverDir=/workspace/target/realenv-drivers/hive-2.3.9
 * [-Dcommonbase.realenv.&lt;name&gt;.user=hive]
 * [-Dcommonbase.realenv.&lt;name&gt;.password=]
 * [-Dcommonbase.realenv.&lt;name&gt;.schema=default]
 * </pre>
 *
 * <p>The test uses the production {@link ExternalJdbcDriverLoader} and the
 * production query engines/metadata connectors. DDL/DML setup is performed
 * through a raw JDBC connection created by the externally loaded driver;
 * engine queries are read-only SELECTs; guard checks use non-existent
 * sacrificial table names. This test does not start containers or download
 * drivers; the surrounding harness script does that.</p>
 */
class RealBigDataEnvironmentTest {

    private static final List<String> ENVIRONMENTS = List.of("spark2", "spark3", "spark4", "hive4", "impala");

    @Test
    void realBigDataEnvironmentsAcceptance() {
        Assumptions.assumeTrue(
                Boolean.parseBoolean(System.getProperty("commonbase.realenv")),
                "set -Dcommonbase.realenv=true and commonbase.realenv.<name>.* properties to run real-environment acceptance");

        List<String> failures = new ArrayList<>();
        int executed = 0;
        for (String name : ENVIRONMENTS) {
            Environment environment = environment(name);
            if (environment == null) {
                log("skip %s (no jdbcUrl configured)", name);
                continue;
            }
            executed++;
            try {
                runEnvironment(environment);
                log("PASS %s", name);
            } catch (Throwable failure) {
                failures.add(name + ": " + failure.getMessage());
                log("FAIL %s: %s", name, failure);
                failure.printStackTrace(System.out);
            }
        }
        log("environments executed=%d failures=%d", executed, failures.size());
        if (executed == 0) {
            fail("no real environments configured (set commonbase.realenv.<name>.jdbcUrl)");
        }
        if (!failures.isEmpty()) {
            fail("real-environment failures: " + String.join(" | ", failures));
        }
    }

    private static void runEnvironment(Environment environment) throws Exception {
        log("=== %s sourceType=%s url=%s driverDir=%s user=%s",
                environment.name(),
                environment.sourceType(),
                environment.jdbcUrl(),
                environment.driverDir(),
                environment.user());

        ExternalDriverProperties properties = new ExternalDriverProperties();
        properties.setDirectory(environment.driverDir());
        properties.setFailFast(false);
        ExternalJdbcDriverLoader loader = new ExternalJdbcDriverLoader(properties);
        try {
            logReport(environment.name(), loader.report());
            assertTrue(
                    loader.report().families().stream().anyMatch(family ->
                            family.status() == ExternalDriverLoadReport.FamilyStatus.LOADED
                                    && family.family().sourceTypes().contains(environment.sourceType())),
                    "no loaded driver family for " + environment.sourceType() + ": " + loader.report());

            String table = "realenv_" + environment.name() + "_" + System.currentTimeMillis();
            try (Connection connection = DriverManager.getConnection(
                    environment.jdbcUrl(), environment.user(), environment.password())) {
                try {
                    createTable(connection, environment.name(), table);
                    insertRows(connection, environment.name(), table);

                    verifyEngineQuery(environment, table);
                    verifyEngineShowTables(environment, table);
                    verifyGuardRejections(environment, table);
                    if ("SPARK".equals(environment.sourceType())) {
                        probeRawServerBehavior(connection, environment.name());
                    }
                    verifyMetadata(environment, table);
                } finally {
                    dropTable(connection, environment.name(), table);
                }
            }
        } finally {
            loader.close();
        }
    }

    private static void logReport(String name, ExternalDriverLoadReport report) {
        log("%s loader directoryStatus=%s configured=%s errors=%s failFast=%s",
                name, report.directoryStatus(), report.configured(), report.directoryErrors(), report.failFast());
        for (ExternalDriverLoadReport.FamilyReport family : report.families()) {
            log("%s family=%s status=%s driverClass=%s version=%s jar=%s reason=%s",
                    name,
                    family.family().displayName(),
                    family.status(),
                    family.driverClass(),
                    family.driverVersion(),
                    family.jarFile(),
                    family.reason());
        }
    }

    private static void createTable(Connection connection, String name, String table) throws SQLException {
        String withComments = "CREATE TABLE " + table
                + " (id INT COMMENT 'identifier', name STRING COMMENT 'display name')"
                + " COMMENT 'realenv acceptance table'";
        try (Statement statement = connection.createStatement()) {
            statement.execute(withComments);
            log("%s CREATE TABLE with comments succeeded: %s", name, table);
        } catch (SQLException exception) {
            log("%s CREATE TABLE with comments rejected (%s: %s); retrying without comments",
                    name, exception.getClass().getSimpleName(), exception.getMessage());
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE " + table + " (id INT, name STRING)");
            }
            log("%s CREATE TABLE (no comments) succeeded: %s", name, table);
        }
    }

    private static void insertRows(Connection connection, String name, String table) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO " + table + " VALUES (1, 'alpha')");
            statement.execute("INSERT INTO " + table + " VALUES (2, 'beta')");
        }
        log("%s INSERT 2 rows succeeded", name);
    }

    private static void verifyEngineQuery(Environment environment, String table) throws Exception {
        QueryEngine engine = engine(environment);
        QueryHandle handle = engine.execute(request(environment, "select-" + table,
                "SELECT id, name FROM " + table + " ORDER BY id"));
        try {
            QueryResult result = handle.awaitResult();
            List<Object[]> rows = new ArrayList<>();
            List<String> columns;
            try (result) {
                columns = result.columnNames();
                RowStream stream = result.rows();
                Object[] row;
                while ((row = stream.next()) != null) {
                    rows.add(row);
                }
            }
            log("%s engine SELECT columns=%s rows=%d values=%s",
                    environment.name(), columns, rows.size(), render(rows));
            assertEquals(2, rows.size(), environment.name() + " SELECT row count");
            assertEquals(1, ((Number) rows.get(0)[0]).intValue(), environment.name() + " first id");
            assertEquals("alpha", String.valueOf(rows.get(0)[1]), environment.name() + " first name");
            assertEquals(2, ((Number) rows.get(1)[0]).intValue(), environment.name() + " second id");
            assertEquals("beta", String.valueOf(rows.get(1)[1]), environment.name() + " second name");
        } finally {
            handle.close();
        }
    }

    private static void verifyEngineShowTables(Environment environment, String table) throws Exception {
        QueryEngine engine = engine(environment);
        QueryHandle handle = engine.execute(request(environment, "show-" + table, "SHOW TABLES"));
        boolean found = false;
        List<Object[]> rows = new ArrayList<>();
        try {
            QueryResult result = handle.awaitResult();
            try (result) {
                Object[] row;
                while ((row = result.rows().next()) != null) {
                    rows.add(row);
                    for (Object value : row) {
                        if (table.equalsIgnoreCase(String.valueOf(value))) {
                            found = true;
                        }
                    }
                }
            }
        } finally {
            handle.close();
        }
        log("%s engine SHOW TABLES rows=%d containsTestTable=%s sample=%s",
                environment.name(), rows.size(), found, renderFirst(rows, 5));
        assertTrue(found, environment.name() + " SHOW TABLES should list " + table);
    }

    private static void verifyGuardRejections(Environment environment, String table) {
        QueryEngine engine = engine(environment);
        String sacrificial = "realenv_guard_should_not_exist";
        List<String> rejected = new ArrayList<>();
        if ("SPARK".equals(environment.sourceType())) {
            // H7: this parses as a harmless string under Spark 2 comments but
            // as a destructive statement under Spark 3+ nested comments.
            String nested = "/* /* */ SELECT ' */ DROP TABLE " + sacrificial + " --'";
            assertGuardRejects(engine, environment, "nested-comment payload", nested);
            rejected.add("nested-comment");
            // H7: raw string literals are explicitly rejected for Spark.
            String raw = "select r'a\\' ; drop table " + sacrificial + "; --'";
            assertGuardRejects(engine, environment, "raw-string payload", raw);
            rejected.add("raw-string");
        }
        assertGuardRejects(engine, environment, "DDL payload", "CREATE TABLE " + sacrificial + " (id INT)");
        assertGuardRejects(engine, environment, "multi-statement payload",
                "SELECT 1; DROP TABLE " + sacrificial);
        rejected.add("ddl");
        rejected.add("multi-statement");
        log("%s SQL guard rejected as expected: %s", environment.name(), rejected);
    }

    private static void assertGuardRejects(QueryEngine engine, Environment environment, String label, String sql) {
        QueryExecutionRequest request = new QueryExecutionRequest(
                "guard-" + environment.name() + "-" + label,
                connection(environment),
                sql,
                List.of(),
                5,
                10,
                50);
        QueryException exception = assertThrows(QueryException.class, () -> {
            QueryHandle handle = engine.execute(request);
            if (handle != null) {
                handle.close();
            }
        }, environment.name() + " " + label + " must be rejected");
        assertEquals(QueryError.INVALID_SQL, exception.code(), environment.name() + " " + label);
        log("%s guard rejected %s: %s", environment.name(), label, exception.getMessage());
    }

    private static void probeRawServerBehavior(Connection connection, String name) {
        probe(connection, name, "nested-comment", "SELECT 1 /* outer /* inner */ */");
        probe(connection, name, "raw-string", "SELECT r'a\\nb'");
    }

    private static void probe(Connection connection, String name, String label, String sql) {
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)) {
            Object value = resultSet.next() ? resultSet.getObject(1) : null;
            log("%s server probe %s SQL=[%s] succeeded value=%s", name, label, sql, value);
        } catch (SQLException exception) {
            log("%s server probe %s SQL=[%s] failed %s: %s",
                    name, label, sql, exception.getClass().getName(), exception.getMessage());
        }
    }

    private static void verifyMetadata(Environment environment, String table) {
        MetadataConnector connector = switch (environment.sourceType()) {
            case "HIVE" -> new HiveMetadataConnector();
            case "SPARK" -> new SparkMetadataConnector();
            case "IMPALA" -> new ImpalaMetadataConnector();
            default -> throw new IllegalArgumentException("unsupported sourceType " + environment.sourceType());
        };
        SchemaMetadata metadata = connector.readMetadata(
                new ConnectorConfig(environment.jdbcUrl(), environment.user(), environment.password()),
                environment.schema());
        TableMetadata found = metadata.tables().stream()
                .filter(candidate -> candidate.name().equalsIgnoreCase(table))
                .findFirst()
                .orElse(null);
        log("%s metadata schema=%s tables=%d targetFound=%s",
                environment.name(), metadata.schema(), metadata.tables().size(), found != null);
        assertNotNull(found, environment.name() + " metadata should contain " + table);
        assertEquals(TableMetadata.TABLE, found.type(), environment.name() + " table type");
        List<String> names = found.columns().stream().map(ColumnMetadata::name).toList();
        log("%s metadata table=%s comment=%s columns=%s types=%s nullable=%s comments=%s indexes=%s",
                environment.name(),
                found.name(),
                found.comment(),
                names,
                found.columns().stream().map(ColumnMetadata::dataType).toList(),
                found.columns().stream().map(ColumnMetadata::nullable).toList(),
                found.columns().stream().map(ColumnMetadata::comment).toList(),
                found.indexes());
        assertTrue(names.stream().anyMatch("id"::equalsIgnoreCase), environment.name() + " metadata id column");
        assertTrue(names.stream().anyMatch("name"::equalsIgnoreCase), environment.name() + " metadata name column");
        assertEquals(2, found.columns().size(), environment.name() + " column count");
    }

    private static void dropTable(Connection connection, String name, String table) {
        try (Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + table);
            log("%s cleanup DROP TABLE succeeded: %s", name, table);
        } catch (SQLException exception) {
            log("%s cleanup DROP TABLE failed %s: %s", name, exception.getClass().getSimpleName(), exception.getMessage());
        }
    }

    private static QueryEngine engine(Environment environment) {
        QueryProperties properties = new QueryProperties();
        return switch (environment.sourceType()) {
            case "HIVE" -> new HiveQueryEngine(properties);
            case "SPARK" -> new SparkQueryEngine(properties);
            case "IMPALA" -> new ImpalaQueryEngine(properties);
            default -> throw new IllegalArgumentException("unsupported sourceType " + environment.sourceType());
        };
    }

    private static QueryExecutionRequest request(Environment environment, String queryId, String sql) {
        return new QueryExecutionRequest(queryId, connection(environment), sql, List.of(), 30, 100, 50);
    }

    private static DataSourceConnection connection(Environment environment) {
        return new DataSourceConnection(
                1L,
                "realenv-" + environment.name(),
                environment.sourceType(),
                environment.jdbcUrl(),
                environment.user(),
                environment.password());
    }

    private static Environment environment(String name) {
        String prefix = "commonbase.realenv." + name + ".";
        String jdbcUrl = System.getProperty(prefix + "jdbcUrl");
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return null;
        }
        String sourceType = System.getProperty(prefix + "sourceType", "").trim().toUpperCase(Locale.ROOT);
        String driverDir = System.getProperty(prefix + "driverDir", "").trim();
        String user = System.getProperty(prefix + "user", "hive");
        String password = System.getProperty(prefix + "password", "");
        String schema = System.getProperty(prefix + "schema", "default");
        return new Environment(name, sourceType, jdbcUrl.trim(), driverDir, user, password, schema);
    }

    private static String render(List<Object[]> rows) {
        StringBuilder builder = new StringBuilder("[");
        for (int index = 0; index < rows.size(); index++) {
            if (index > 0) {
                builder.append(", ");
            }
            builder.append(java.util.Arrays.toString(rows.get(index)));
        }
        return builder.append(']').toString();
    }

    private static String renderFirst(List<Object[]> rows, int limit) {
        return render(rows.subList(0, Math.min(limit, rows.size())));
    }

    private static void log(String format, Object... arguments) {
        System.out.println("REALENV " + String.format(format, arguments));
        System.out.flush();
    }

    private record Environment(
            String name,
            String sourceType,
            String jdbcUrl,
            String driverDir,
            String user,
            String password,
            String schema) {
    }
}
