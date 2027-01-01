package io.github.datagenplorix.commonbase.engine.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.engine.EngineIntegrationTest;
import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.engine.QueryHandle;
import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.QueryResult;
import io.github.datagenplorix.commonbase.engine.RowStream;
import io.github.datagenplorix.commonbase.engine.spi.EngineCapabilities;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngine;
import io.github.datagenplorix.commonbase.engine.spi.QueryExecutionRequest;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;

/**
 * The query watchdog enforces {@code timeoutSeconds} even when the driver's
 * {@code Statement.setQueryTimeout} is not used. The engine used here reports
 * {@code queryTimeout=false} in its capabilities so the statement timeout is
 * skipped and only the watchdog can cancel the query; the database is the real
 * PostgreSQL test database.
 */
@EngineIntegrationTest
class QueryWatchdogIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    @Test
    void watchdogTimesOutBlockedStatementWhenDriverTimeoutIsNotUsed() throws Exception {
        long startedAt = System.nanoTime();
        QueryHandle handle = execute("select pg_sleep(10)", 1);
        try {
            assertThatThrownBy(handle::awaitResult)
                    .isInstanceOf(QueryException.class)
                    .satisfies(exception -> assertThat(((QueryException) exception).code())
                            .isEqualTo(QueryError.TIMEOUT));
        } finally {
            handle.close();
        }
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;
        assertThat(elapsedMillis).isLessThan(4000L);

        awaitNoActiveQuery("pg_sleep");
    }

    @Test
    void watchdogAlsoCoversAnOpenRowStream() throws Exception {
        // One million function-scan rows are enough to keep the row stream open
        // while the watchdog fires; PostgreSQL materializes the function scan
        // quickly but the client still fetches the result in cursor batches.
        QueryHandle handle = execute("select g as n from generate_series(1, 1000000) g", 1);
        try {
            QueryResult result = handle.awaitResult();
            RowStream rows = result.rows();
            assertThat(rows.next()).isNotNull();
            Thread.sleep(1600L);
            assertThatThrownBy(rows::next)
                    .isInstanceOf(QueryException.class)
                    .satisfies(exception -> assertThat(((QueryException) exception).code())
                            .isEqualTo(QueryError.TIMEOUT));
        } finally {
            handle.close();
        }

        awaitNoActiveQuery("generate_series");
    }

    @Test
    void fastQueryCompletesWellBeforeTheWatchdogFires() {
        QueryHandle handle = execute("select 1 as one", 1);
        try {
            QueryResult result = handle.awaitResult();
            RowStream rows = result.rows();
            assertThat(rows.next()).isNotNull();
            assertThat(rows.next()).isNull();
            assertThat(rows.truncated()).isFalse();
        } finally {
            handle.close();
        }
    }

    private QueryHandle execute(String sql, int timeoutSeconds) {
        DataSourceConnection connection = new DataSourceConnection(
                1L, "watchdog-test", "POSTGRESQL", testJdbcUrl, testDbUsername, testDbPassword);
        QueryEngine engine = new NoStatementTimeoutEngine();
        QueryExecutionRequest request = new QueryExecutionRequest(
                "watchdog-" + UUID.randomUUID(),
                connection,
                sql,
                List.of(),
                timeoutSeconds,
                1000,
                50);
        return engine.execute(request);
    }

    private void awaitNoActiveQuery(String fragment) throws Exception {
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            Integer count = jdbcTemplate.queryForObject(
                    "select count(*) from pg_stat_activity "
                            + "where datname = current_database() and pid <> pg_backend_pid() "
                            + "and state = 'active' and query ilike ?",
                    Integer.class,
                    "%" + fragment + "%");
            if (count == null || count == 0) {
                return;
            }
            Thread.sleep(100L);
        }
        fail("statement containing '%s' is still active after the watchdog timeout", fragment);
    }

    /**
     * PostgreSQL engine whose capabilities claim that the driver statement
     * timeout is not available, so only the watchdog can enforce the timeout.
     */
    private static final class NoStatementTimeoutEngine extends PostgreSQLQueryEngine {

        private NoStatementTimeoutEngine() {
            super(new QueryProperties());
        }

        @Override
        public EngineCapabilities capabilities() {
            EngineCapabilities base = super.capabilities();
            return new EngineCapabilities(
                    base.dialect(),
                    base.jdbcUrlPrefix(),
                    base.allowedStatements(),
                    base.parameterBinding(),
                    base.streaming(),
                    base.cancellation(),
                    false);
        }
    }
}
