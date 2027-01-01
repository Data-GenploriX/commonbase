package io.github.datagenplorix.commonbase.engine.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.engine.QueryHandle;
import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.spi.EngineCapabilities;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngine;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngineRegistry;
import io.github.datagenplorix.commonbase.engine.spi.QueryExecutionRequest;
import io.github.datagenplorix.commonbase.engine.sql.SqlDialect;
import io.github.datagenplorix.commonbase.engine.sql.SqlStatementKind;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;

/**
 * Adapter contract tests that do not need a real cluster: registration,
 * capabilities, JDBC URL prefixes/defaults and dialect differences for the
 * PostgreSQL, MySQL, Hive, Spark Thrift and Impala engines. The Hive, Spark and
 * Impala JDBC drivers are intentionally not bundled; their adapters are
 * exercised through {@link java.sql.DriverManager} only.
 */
class QueryEngineAdaptersTest {

    private final QueryProperties properties = new QueryProperties();

    @Test
    void adaptersAdvertiseSourceTypePrefixStatementsAndGuarantees() {
        QueryEngine postgres = new PostgreSQLQueryEngine(properties);
        QueryEngine mysql = new MySQLQueryEngine(properties);
        QueryEngine hive = new HiveQueryEngine(properties);
        QueryEngine spark = new SparkQueryEngine(properties);
        QueryEngine impala = new ImpalaQueryEngine(properties);

        assertThat(postgres.sourceType()).isEqualTo("POSTGRESQL");
        assertThat(mysql.sourceType()).isEqualTo("MYSQL");
        assertThat(hive.sourceType()).isEqualTo("HIVE");
        assertThat(spark.sourceType()).isEqualTo("SPARK");
        assertThat(impala.sourceType()).isEqualTo("IMPALA");

        assertThat(postgres.capabilities().jdbcUrlPrefix()).isEqualTo("jdbc:postgresql://");
        assertThat(mysql.capabilities().jdbcUrlPrefix()).isEqualTo("jdbc:mysql://");
        assertThat(hive.capabilities().jdbcUrlPrefix()).isEqualTo("jdbc:hive2://");
        assertThat(spark.capabilities().jdbcUrlPrefix()).isEqualTo("jdbc:hive2://");
        assertThat(impala.capabilities().jdbcUrlPrefix()).isEqualTo("jdbc:impala://");

        assertThat(postgres.capabilities().dialect()).isEqualTo(SqlDialect.POSTGRESQL);
        assertThat(mysql.capabilities().dialect()).isEqualTo(SqlDialect.MYSQL);
        assertThat(hive.capabilities().dialect()).isEqualTo(SqlDialect.HIVE);
        assertThat(spark.capabilities().dialect()).isEqualTo(SqlDialect.SPARK);
        assertThat(impala.capabilities().dialect()).isEqualTo(SqlDialect.IMPALA);

        assertThat(postgres.capabilities().allowedStatements())
                .containsExactlyInAnyOrder(
                        SqlStatementKind.SELECT,
                        SqlStatementKind.WITH,
                        SqlStatementKind.SHOW,
                        SqlStatementKind.EXPLAIN);
        for (QueryEngine engine : List.of(mysql, hive, spark, impala)) {
            assertThat(engine.capabilities().allowedStatements())
                    .as("%s capabilities", engine.sourceType())
                    .containsExactlyInAnyOrder(
                            SqlStatementKind.SELECT,
                            SqlStatementKind.WITH,
                            SqlStatementKind.SHOW,
                            SqlStatementKind.DESCRIBE,
                            SqlStatementKind.EXPLAIN);
        }
        for (QueryEngine engine : List.of(postgres, mysql)) {
            EngineCapabilities capabilities = engine.capabilities();
            assertThat(capabilities.parameterBinding()).isTrue();
            assertThat(capabilities.streaming()).isTrue();
            assertThat(capabilities.cancellation()).isTrue();
            assertThat(capabilities.queryTimeout()).isTrue();
        }
        // Big data drivers may buffer results and ignore Statement.cancel(), so
        // those capabilities are declared conservatively; the timeout is still
        // enforced by the engine watchdog.
        for (QueryEngine engine : List.of(hive, spark, impala)) {
            EngineCapabilities capabilities = engine.capabilities();
            assertThat(capabilities.parameterBinding()).as("%s parameters", engine.sourceType()).isTrue();
            assertThat(capabilities.streaming()).as("%s streaming", engine.sourceType()).isFalse();
            assertThat(capabilities.cancellation()).as("%s cancellation", engine.sourceType()).isFalse();
            assertThat(capabilities.queryTimeout()).as("%s timeout", engine.sourceType()).isTrue();
        }
    }

    @Test
    void registryRegistersAllAdaptersDispatchesByTypeAndRejectsDuplicatesAndUnknownTypes() {
        QueryEngineRegistry registry = new QueryEngineRegistry(List.of(
                new PostgreSQLQueryEngine(properties),
                new MySQLQueryEngine(properties),
                new HiveQueryEngine(properties),
                new SparkQueryEngine(properties),
                new ImpalaQueryEngine(properties)));

        assertThat(registry.sourceTypes())
                .containsExactlyInAnyOrder("POSTGRESQL", "MYSQL", "HIVE", "SPARK", "IMPALA");
        assertThat(registry.supports("postgresql")).isTrue();
        assertThat(registry.supports("ORACLE")).isFalse();
        assertThat(registry.require("POSTGRESQL")).isInstanceOf(PostgreSQLQueryEngine.class);
        assertThat(registry.require("mysql")).isInstanceOf(MySQLQueryEngine.class);
        assertThat(registry.require("HIVE")).isInstanceOf(HiveQueryEngine.class);
        assertThat(registry.require("SPARK")).isInstanceOf(SparkQueryEngine.class);
        assertThat(registry.require("IMPALA")).isInstanceOf(ImpalaQueryEngine.class);

        assertThatThrownBy(() -> registry.require("ORACLE"))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.UNSUPPORTED_ENGINE));

        assertThatThrownBy(() -> new QueryEngineRegistry(List.of(
                new HiveQueryEngine(properties), new HiveQueryEngine(properties))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Duplicate QueryEngine");
    }

    @Test
    void executionRejectsMismatchedSourceTypeJdbcUrlAndUnsupportedSqlBeforeStarting() {
        PostgreSQLQueryEngine postgres = new PostgreSQLQueryEngine(properties);

        assertThatThrownBy(() -> postgres.execute(request(
                "POSTGRESQL", "jdbc:mysql://db:3306/app", "select 1")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_REQUEST))
                .hasMessageContaining("jdbc:postgresql://");
        assertThatThrownBy(() -> postgres.execute(request(
                "MYSQL", "jdbc:postgresql://db:5432/app", "select 1")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_REQUEST));
        assertThatThrownBy(() -> postgres.execute(request(
                "POSTGRESQL", "jdbc:postgresql://db:5432/app", "delete from t")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL));
        assertThatThrownBy(() -> postgres.execute(request(
                "POSTGRESQL", "jdbc:postgresql://db:5432/app", "describe t")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL));
        assertThatThrownBy(() -> postgres.execute(null))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_REQUEST));
    }

    @Test
    void postgresUrlDefaultsAddTimeoutsWithoutOverridingExplicitValues() {
        PostgreSQLQueryEngine postgres = new PostgreSQLQueryEngine(properties);

        assertThat(postgres.adjustJdbcUrl("jdbc:postgresql://db:5432/app"))
                .isEqualTo("jdbc:postgresql://db:5432/app?connectTimeout=10&socketTimeout=310");
        assertThat(postgres.adjustJdbcUrl("jdbc:postgresql://db:5432/app?connectTimeout=3"))
                .isEqualTo("jdbc:postgresql://db:5432/app?connectTimeout=3&socketTimeout=310");
        assertThat(postgres.adjustJdbcUrl(
                "jdbc:postgresql://db:5432/app?socketTimeout=5&connectTimeout=3"))
                .isEqualTo("jdbc:postgresql://db:5432/app?socketTimeout=5&connectTimeout=3");
    }

    @Test
    void mysqlUrlDefaultsUseMillisecondsAndEnableServerSideCursorStreaming() {
        MySQLQueryEngine mysql = new MySQLQueryEngine(properties);

        assertThat(mysql.adjustJdbcUrl("jdbc:mysql://db:3306/app"))
                .isEqualTo("jdbc:mysql://db:3306/app?connectTimeout=10000&socketTimeout=310000"
                        + "&useCursorFetch=true&useServerPrepStmts=true");
        assertThat(mysql.adjustJdbcUrl(
                "jdbc:mysql://db:3306/app?connectTimeout=500&useCursorFetch=false"))
                .isEqualTo("jdbc:mysql://db:3306/app?connectTimeout=500&useCursorFetch=false"
                        + "&socketTimeout=310000&useServerPrepStmts=true");
    }

    @Test
    void bigDataAdaptersReportDriverUnavailableWhenTheDriverIsNotBundled() {
        assertDriverUnavailable(new HiveQueryEngine(properties),
                "HIVE", "jdbc:hive2://hive-host:10000/default");
        assertDriverUnavailable(new SparkQueryEngine(properties),
                "SPARK", "jdbc:hive2://spark-host:10000/default");
        assertDriverUnavailable(new ImpalaQueryEngine(properties),
                "IMPALA", "jdbc:impala://impala-host:21050/default");
    }

    @Test
    void adaptersValidateSqlWithTheirDialect() {
        PostgreSQLQueryEngine postgres = new PostgreSQLQueryEngine(properties);
        // PostgreSQL ordinary strings do not treat backslash as an escape.
        assertThatThrownBy(() -> postgres.execute(request(
                "POSTGRESQL", "jdbc:postgresql://db:5432/app",
                "select 'a\\'; delete from t; --'")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL));

        MySQLQueryEngine mysql = new MySQLQueryEngine(properties);
        // MySQL "--1" is double negation, not a comment, so the DELETE is a
        // second statement that must be rejected by the MySQL lexer.
        assertThatThrownBy(() -> mysql.execute(request(
                "MYSQL", "jdbc:mysql://db:3306/app", "select 1--1; delete from t")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL));
        // MySQL executable comments are rejected as well.
        assertThatThrownBy(() -> mysql.execute(request(
                "MYSQL", "jdbc:mysql://db:3306/app", "select 1 /*!50000 ; delete from t */")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL));

        // MySQL DESCRIBE is an EXPLAIN alias: ANALYZE/DML must not be accepted
        // through a blanket keyword exemption.
        assertThatThrownBy(() -> mysql.execute(request(
                "MYSQL", "jdbc:mysql://db:3306/app", "describe analyze update t set x = 1")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL));
        assertThatThrownBy(() -> mysql.execute(request(
                "MYSQL", "jdbc:mysql://db:3306/app", "describe analyze delete from t")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL));

        SparkQueryEngine spark = new SparkQueryEngine(properties);
        // Under Spark 2 lexing this is a comment plus a string literal; under
        // Spark 3+/4 it is a nested comment followed by DROP TABLE. The adapter
        // must reject it before any driver/connection is touched.
        assertThatThrownBy(() -> spark.execute(request(
                "SPARK", "jdbc:hive2://spark-host:10000/default",
                "/* /* */ SELECT ' */ DROP TABLE t --'")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL));
        // Spark raw string literals are rejected explicitly.
        assertThatThrownBy(() -> spark.execute(request(
                "SPARK", "jdbc:hive2://spark-host:10000/default",
                "select r'a\\' ; drop table t; --'")))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL));
    }

    @Test
    void queryPropertiesValidateDefaultsAndRejectInvalidValues() {
        properties.validate();
        assertThat(properties.getQueryTimeoutSeconds()).isPositive();
        assertThat(properties.getMaxQueryTimeoutSeconds())
                .isGreaterThanOrEqualTo(properties.getQueryTimeoutSeconds());

        QueryProperties invalid = new QueryProperties();
        invalid.setQueryTimeoutSeconds(0);
        assertThatThrownBy(invalid::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("queryTimeoutSeconds");

        QueryProperties inverted = new QueryProperties();
        inverted.setQueryTimeoutSeconds(400);
        inverted.setMaxQueryTimeoutSeconds(300);
        assertThatThrownBy(inverted::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must not exceed");
    }

    private static void assertDriverUnavailable(QueryEngine engine, String sourceType, String jdbcUrl) {
        QueryHandle handle = engine.execute(request(sourceType, jdbcUrl, "select 1"));
        try {
            assertThatThrownBy(handle::awaitResult)
                    .isInstanceOf(QueryException.class)
                    .satisfies(exception -> {
                        QueryException queryException = (QueryException) exception;
                        assertThat(queryException.code()).isEqualTo(QueryError.DRIVER_UNAVAILABLE);
                        assertThat(queryException.getMessage()).containsIgnoringCase("JDBC driver");
                    });
        } finally {
            handle.close();
        }
    }

    private static QueryExecutionRequest request(String sourceType, String jdbcUrl, String sql) {
        DataSourceConnection connection = new DataSourceConnection(
                1L, "engine-test-source", sourceType, jdbcUrl, "engine-user", "engine-password");
        return new QueryExecutionRequest(
                "query-" + sourceType, connection, sql, List.of(), 5, 10, 50);
    }
}
