package io.github.datagenplorix.commonbase.engine.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.engine.QueryHandle;
import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.spi.QueryExecutionRequest;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;

/**
 * The database-level read-only fallback must never be swallowed: PostgreSQL
 * and MySQL fail the query when the driver cannot switch the connection to
 * read-only mode, and PostgreSQL additionally starts an explicit read-only
 * transaction. Hive/Spark/Impala tolerate only the documented "feature not
 * supported" case because those engines have no portable read-only mode.
 */
class JdbcConnectionGuardTest {

    private final QueryProperties properties = new QueryProperties();

    @Test
    void postgresReadOnlyFailureFailsTheQueryConfiguration() {
        SQLException failure = new SQLException("cannot set read-only mode", "0A000");
        Connection connection = connection((proxy, method, args) -> {
            if ("setReadOnly".equals(method.getName())) {
                throw failure;
            }
            return defaultValue(method.getReturnType());
        });

        assertThatThrownBy(() -> new PostgreSQLQueryEngine(properties).configureConnection(connection))
                .isSameAs(failure);
    }

    @Test
    void mysqlReadOnlyFailureFailsTheQueryConfiguration() {
        SQLException failure = new SQLException("cannot set read-only mode", "0A000");
        Connection connection = connection((proxy, method, args) -> {
            if ("setReadOnly".equals(method.getName())) {
                throw failure;
            }
            return defaultValue(method.getReturnType());
        });

        assertThatThrownBy(() -> new MySQLQueryEngine(properties).configureConnection(connection))
                .isSameAs(failure);
    }

    @Test
    void postgresEnablesReadOnlyAndStartsAReadOnlyTransaction() throws Exception {
        List<String> calls = new ArrayList<>();
        Connection connection = connection((proxy, method, args) -> {
            switch (method.getName()) {
                case "setReadOnly" -> {
                    calls.add("setReadOnly:" + args[0]);
                    return null;
                }
                case "setAutoCommit" -> {
                    calls.add("setAutoCommit:" + args[0]);
                    return null;
                }
                case "createStatement" -> {
                    calls.add("createStatement");
                    return statement(calls);
                }
                default -> {
                    return defaultValue(method.getReturnType());
                }
            }
        });

        new PostgreSQLQueryEngine(properties).configureConnection(connection);

        assertThat(calls).containsExactly(
                "setReadOnly:true",
                "setAutoCommit:false",
                "createStatement",
                "execute:SET TRANSACTION READ ONLY",
                "close");
    }

    @Test
    void postgresFailsWhenTheReadOnlyTransactionCannotBeStarted() {
        SQLException failure = new SQLException("SET TRANSACTION failed", "25001");
        Connection connection = connection((proxy, method, args) -> {
            if ("setReadOnly".equals(method.getName()) || "setAutoCommit".equals(method.getName())) {
                return null;
            }
            if ("createStatement".equals(method.getName())) {
                return Proxy.newProxyInstance(
                        JdbcConnectionGuardTest.class.getClassLoader(),
                        new Class<?>[] {Statement.class},
                        (statementProxy, statementMethod, statementArgs) -> {
                            if ("execute".equals(statementMethod.getName())) {
                                throw failure;
                            }
                            return defaultValue(statementMethod.getReturnType());
                        });
            }
            return defaultValue(method.getReturnType());
        });

        assertThatThrownBy(() -> new PostgreSQLQueryEngine(properties).configureConnection(connection))
                .isSameAs(failure);
    }

    @Test
    void bigDataAdaptersTolerateUnsupportedReadOnlyButPropagateRealFailures() {
        Connection unsupportedFeature = connection((proxy, method, args) -> {
            if ("setReadOnly".equals(method.getName())) {
                throw new SQLFeatureNotSupportedException("setReadOnly not supported");
            }
            return defaultValue(method.getReturnType());
        });
        for (JdbcQueryEngine engine : List.of(
                new HiveQueryEngine(properties),
                new SparkQueryEngine(properties),
                new ImpalaQueryEngine(properties))) {
            assertThatCode(() -> engine.configureConnection(unsupportedFeature))
                    .as("%s tolerates unsupported read-only", engine.sourceType())
                    .doesNotThrowAnyException();
        }

        Connection genericUnsupported = connection((proxy, method, args) -> {
            if ("setReadOnly".equals(method.getName())) {
                throw new SQLException("read-only mode is not supported by this server", "S1000");
            }
            return defaultValue(method.getReturnType());
        });
        assertThatCode(() -> new HiveQueryEngine(properties).configureConnection(genericUnsupported))
                .doesNotThrowAnyException();

        SQLException connectionClosed = new SQLException("connection is closed", "08003");
        Connection broken = connection((proxy, method, args) -> {
            if ("setReadOnly".equals(method.getName())) {
                throw connectionClosed;
            }
            return defaultValue(method.getReturnType());
        });
        assertThatThrownBy(() -> new HiveQueryEngine(properties).configureConnection(broken))
                .isSameAs(connectionClosed);
    }

    @Test
    void optionalStatementSettingsTolerateUnsupportedFeatureErrors() {
        List<SQLException> unsupported = List.of(
                new SQLFeatureNotSupportedException("setFetchSize not supported"),
                new SQLException("feature is not available", "0A000"),
                new SQLException("Query timeouts are NOT SUPPORTED by this driver", "S1000"));
        for (JdbcQueryEngine engine : List.of(
                new HiveQueryEngine(properties),
                new SparkQueryEngine(properties),
                new ImpalaQueryEngine(properties))) {
            for (SQLException failure : unsupported) {
                List<String> calls = new ArrayList<>();
                PreparedStatement statement = failingStatement(null, failure, calls);
                assertThatCode(() -> engine.configureStatement(statement, executionRequest(engine)))
                        .as("%s tolerates optional feature failure: %s", engine.sourceType(), failure.getMessage())
                        .doesNotThrowAnyException();
                assertThat(calls).containsExactly(
                        "setFetchDirection:" + ResultSet.FETCH_FORWARD,
                        "setFetchSize:50",
                        "setQueryTimeout:5");
            }
        }
    }

    @Test
    void optionalStatementSettingsPropagateRealFailures() {
        SQLException fetchSizeFailure = new SQLException("connection is closed", "08003");
        for (JdbcQueryEngine engine : List.of(
                new HiveQueryEngine(properties),
                new SparkQueryEngine(properties),
                new ImpalaQueryEngine(properties))) {
            List<String> calls = new ArrayList<>();
            PreparedStatement fetchFailing = failingStatement("setFetchSize", fetchSizeFailure, calls);
            assertThatThrownBy(() -> engine.configureStatement(fetchFailing, executionRequest(engine)))
                    .as("%s propagates a real fetch-size failure", engine.sourceType())
                    .isSameAs(fetchSizeFailure);
            assertThat(calls).doesNotContain("setQueryTimeout:5");

            SQLException timeoutFailure = new SQLException("socket write failed", "08S01");
            List<String> timeoutCalls = new ArrayList<>();
            PreparedStatement timeoutFailing = failingStatement("setQueryTimeout", timeoutFailure, timeoutCalls);
            assertThatThrownBy(() -> engine.configureStatement(timeoutFailing, executionRequest(engine)))
                    .as("%s propagates a real query-timeout failure", engine.sourceType())
                    .isSameAs(timeoutFailure);
            assertThat(timeoutCalls).containsExactly(
                    "setFetchDirection:" + ResultSet.FETCH_FORWARD,
                    "setFetchSize:50",
                    "setQueryTimeout:5");
        }
    }

    @Test
    void queryExecutionDoesNotMutateTheGlobalDriverManagerLoginTimeout() {
        int original = DriverManager.getLoginTimeout();
        try {
            for (int initial : new int[] {0, 17}) {
                DriverManager.setLoginTimeout(initial);
                for (JdbcQueryEngine engine : List.of(
                        new HiveQueryEngine(properties),
                        new SparkQueryEngine(properties),
                        new ImpalaQueryEngine(properties))) {
                    QueryHandle handle = engine.execute(executionRequest(engine));
                    try {
                        assertThatThrownBy(handle::awaitResult)
                                .isInstanceOf(QueryException.class)
                                .satisfies(exception -> assertThat(((QueryException) exception).code())
                                        .isEqualTo(QueryError.DRIVER_UNAVAILABLE));
                    } finally {
                        handle.close();
                    }
                    assertThat(DriverManager.getLoginTimeout())
                            .as("%s must not change the process-wide login timeout", engine.sourceType())
                            .isEqualTo(initial);
                }
            }
        } finally {
            DriverManager.setLoginTimeout(original);
        }
    }

    private static QueryExecutionRequest executionRequest(JdbcQueryEngine engine) {
        String jdbcUrl = switch (engine.sourceType()) {
            case "HIVE", "SPARK" -> "jdbc:hive2://host:10000/default";
            case "IMPALA" -> "jdbc:impala://host:21050/default";
            default -> throw new IllegalArgumentException("unsupported test engine: " + engine.sourceType());
        };
        DataSourceConnection connection = new DataSourceConnection(
                1L, "guard-test-source", engine.sourceType(), jdbcUrl, "engine-user", "engine-password");
        return new QueryExecutionRequest(
                "query-" + engine.sourceType(), connection, "select 1", List.of(), 5, 10, 50);
    }

    /**
     * Prepared statement proxy for optional-setting tests. Each of
     * {@code setFetchDirection}, {@code setFetchSize} and {@code setQueryTimeout}
     * is recorded and throws {@code failure}; when {@code failingMethod} is not
     * null only that method throws.
     */
    private static PreparedStatement failingStatement(
            String failingMethod, SQLException failure, List<String> calls) {
        return (PreparedStatement) Proxy.newProxyInstance(
                JdbcConnectionGuardTest.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setFetchDirection", "setFetchSize", "setQueryTimeout" -> {
                        calls.add(method.getName() + ":" + args[0]);
                        if (failingMethod == null || failingMethod.equals(method.getName())) {
                            throw failure;
                        }
                        yield null;
                    }
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Statement statement(List<String> calls) {
        return (Statement) Proxy.newProxyInstance(
                JdbcConnectionGuardTest.class.getClassLoader(),
                new Class<?>[] {Statement.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "execute" -> {
                            calls.add("execute:" + args[0]);
                            return false;
                        }
                        case "close" -> {
                            calls.add("close");
                            return null;
                        }
                        default -> {
                            return defaultValue(method.getReturnType());
                        }
                    }
                });
    }

    private static Connection connection(java.lang.reflect.InvocationHandler handler) {
        return (Connection) Proxy.newProxyInstance(
                JdbcConnectionGuardTest.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                handler);
    }

    private static Object defaultValue(Class<?> returnType) {
        if (returnType == boolean.class) {
            return false;
        }
        if (returnType == int.class) {
            return 0;
        }
        if (returnType == long.class) {
            return 0L;
        }
        if (returnType == short.class) {
            return (short) 0;
        }
        if (returnType == byte.class) {
            return (byte) 0;
        }
        if (returnType == float.class) {
            return 0f;
        }
        if (returnType == double.class) {
            return 0d;
        }
        if (returnType == char.class) {
            return '\0';
        }
        return null;
    }
}
