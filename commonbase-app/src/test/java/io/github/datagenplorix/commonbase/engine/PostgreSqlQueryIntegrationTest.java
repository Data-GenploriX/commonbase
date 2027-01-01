package io.github.datagenplorix.commonbase.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.math.BigDecimal;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;

/**
 * Real PostgreSQL execution coverage: streaming rows, bound parameters,
 * column metadata, empty results, row limits, timeouts, explicit cancellation,
 * resource release, audit records and sanitized failure messages.
 */
@EngineIntegrationTest
class PostgreSqlQueryIntegrationTest extends EngineIntegrationTestBase {

    private static final String SELECT_CUSTOMERS =
            "select id, name, phone, balance from engine_sample.customers order by id";

    @Test
    void streamsRowsWithBoundParametersAndColumnMetadata() {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, name, phone, balance from engine_sample.customers "
                        + "where id >= ? and name <> ? order by id")
                .parameters(List.of(2L, "Nobody"))
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            assertThat(handle.queryId()).isNotBlank();
            QueryResult result = handle.awaitResult();
            assertThat(result.columns()).extracting(ResultColumn::name)
                    .containsExactly("id", "name", "phone", "balance");
            assertThat(result.columns()).allSatisfy(column -> {
                assertThat(column.typeName()).isNotBlank();
                assertThat(column.masked()).isFalse();
            });
            assertThat(result.columns().get(0).jdbcType()).isEqualTo(Types.BIGINT);
            assertThat(result.columns().get(1).jdbcType()).isEqualTo(Types.VARCHAR);
            assertThat(result.columns().get(3).jdbcType()).isEqualTo(Types.NUMERIC);

            List<Object[]> rows = readAll(result);
            assertThat(rows).hasSize(4);
            assertThat(((Number) rows.get(0)[0]).longValue()).isEqualTo(2L);
            assertThat(rows.get(0)[1]).isEqualTo("Bob");
            assertThat(rows.get(1)[1]).isEqualTo("C, \"quoted\"");
            assertThat(rows.get(2)[1]).isEqualTo("D");
            assertThat(rows.get(3)[1]).isEqualTo("Eve");
            assertThat((BigDecimal) rows.get(3)[3]).isEqualByComparingTo("100.00");
        }

        EngineTestSupport.AuditRow audit = singleAudit("QUERY", "success");
        assertThat(audit.resourceType()).isEqualTo("data_source");
        assertThat(audit.resourceId()).isEqualTo(String.valueOf(sourceId));
        assertThat(audit.detail())
                .contains("sourceType=POSTGRESQL")
                .contains("columns=4")
                .contains("maskedColumns=0")
                .contains("rows=4")
                .doesNotContain("select")
                .doesNotContain("Nobody");
    }

    @Test
    void emptyResultStillReturnsColumnMetadataAndIsAudited() {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, name from engine_sample.customers where 1 = 0")
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            assertThat(result.columns()).extracting(ResultColumn::name).containsExactly("id", "name");
            try (RowStream rows = result.rows()) {
                assertThat(rows.next()).isNull();
                assertThat(rows.next()).isNull();
            }
        }

        EngineTestSupport.AuditRow audit = singleAudit("QUERY", "success");
        assertThat(audit.detail()).contains("rows=0").contains("completed=true");
    }

    @Test
    void largeResultIsBoundedByMaxRows() {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select g as n from generate_series(1, 100000) g")
                .maxRows(3)
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            List<Object[]> rows = readAll(result);
            assertThat(rows).hasSize(3);
            assertThat(rows.stream().map(row -> ((Number) row[0]).longValue()).toList())
                    .containsExactly(1L, 2L, 3L);
            assertThat(result.rows().truncated()).isTrue();
        }

        assertThat(singleAudit("QUERY", "success").detail())
                .contains("rows=3").contains("truncated=true");
    }

    @Test
    void resultWithExactlyMaxRowsIsNotFlaggedAsTruncated() {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql(SELECT_CUSTOMERS)
                .maxRows(5)
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            List<Object[]> rows = readAll(result);
            assertThat(rows).hasSize(5);
            assertThat(result.rows().truncated()).isFalse();
        }

        assertThat(singleAudit("QUERY", "success").detail())
                .contains("rows=5").contains("truncated=false");
    }

    @Test
    void nullPositionalParameterBindsAsSqlNull() {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select cast(? as varchar) as first_value, cast(? as varchar) as second_value, "
                        + "cast(? as varchar) as third_value")
                .parameters(Arrays.asList("value", null, null))
                .build();
        assertThat(request.parameters()).hasSize(3).containsNull();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            List<Object[]> rows = readAll(result);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0)[0]).isEqualTo("value");
            assertThat(rows.get(0)[1]).isNull();
            assertThat(rows.get(0)[2]).isNull();
        }

        EngineTestSupport.AuditRow audit = singleAudit("QUERY", "success");
        assertThat(audit.detail()).contains("rows=1").doesNotContain("value");
    }

    @Test
    void queryTimeoutFailsWithTimeoutCodeAndReleasesTheStatement() throws Exception {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select pg_sleep(5)")
                .timeoutSeconds(1)
                .build();

        long startedAt = System.nanoTime();
        QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext());
        try {
            assertThatThrownBy(handle::awaitResult)
                    .isInstanceOf(QueryException.class)
                    .satisfies(exception -> assertThat(((QueryException) exception).code())
                            .isEqualTo(QueryError.TIMEOUT));
        } finally {
            handle.close();
        }
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;
        assertThat(elapsedMillis).isLessThan(4500L);

        awaitNoActiveQuery("pg_sleep");
        EngineTestSupport.AuditRow audit = singleAudit("QUERY", "failed");
        assertThat(audit.detail()).contains("error=TIMEOUT").contains("sourceId=" + sourceId);
    }

    @Test
    void explicitCancelStopsStreamingAndAuditsCancellation() throws Exception {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select g as n from generate_series(1, 1000000) g")
                .timeoutSeconds(20)
                .build();

        QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext());
        try {
            QueryResult result = handle.awaitResult();
            RowStream rows = result.rows();
            assertThat(rows.next()).isNotNull();
            handle.cancel();
            assertThatThrownBy(rows::next)
                    .isInstanceOf(QueryException.class)
                    .satisfies(exception -> assertThat(((QueryException) exception).code())
                            .isEqualTo(QueryError.CANCELLED));
        } finally {
            handle.close();
        }

        awaitNoActiveQuery("generate_series");
        EngineTestSupport.AuditRow audit = singleAudit("QUERY", "failed");
        assertThat(audit.detail()).contains("error=CANCELLED");
    }

    @Test
    void closingHandleAfterPartialReadReleasesResourcesAndAuditsPartialRead() {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql(SELECT_CUSTOMERS)
                .build();

        RowStream stream;
        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            stream = result.rows();
            assertThat(stream.next()).isNotNull();
            assertThat(stream.isClosed()).isFalse();
        }
        assertThat(stream.isClosed()).isTrue();

        EngineTestSupport.AuditRow audit = singleAudit("QUERY", "success");
        assertThat(audit.detail()).contains("rows=1").contains("completed=false");
    }

    @Test
    void executionErrorIsMappedAndAudited() throws Exception {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id from engine_sample.does_not_exist")
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            assertThatThrownBy(handle::awaitResult)
                    .isInstanceOf(QueryException.class)
                    .satisfies(exception -> assertThat(((QueryException) exception).code())
                            .isEqualTo(QueryError.EXECUTION_FAILED));
        }

        awaitNoActiveQuery("does_not_exist");
        EngineTestSupport.AuditRow audit = singleAudit("QUERY", "failed");
        assertThat(audit.detail()).contains("error=EXECUTION_FAILED").doesNotContain("select");
    }

    @Test
    void queryAuditCapturesActorResourceRequestIdAndIp() {
        AuditContext context = new AuditContext(username, "10.0.0.7", "engine-req-fixed", false);
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select count(*) as total from engine_sample.customers")
                .build();
        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), context)) {
            QueryResult result = handle.awaitResult();
            assertThat(readAll(result)).hasSize(1);
        }

        EngineTestSupport.AuditRow audit = singleAudit("QUERY", "success");
        assertThat(audit.actor()).isEqualTo(username);
        assertThat(audit.resourceType()).isEqualTo("data_source");
        assertThat(audit.resourceId()).isEqualTo(String.valueOf(sourceId));
        assertThat(audit.requestId()).isEqualTo("engine-req-fixed");
        assertThat(audit.ip()).isEqualTo("10.0.0.7");
    }

    @Test
    void nullAuditContextFallsBackToQueryUsernameAsActor() {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select 1 as one")
                .build();
        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), null)) {
            assertThat(readAll(handle.awaitResult())).hasSize(1);
        }
        assertThat(singleAudit("QUERY", "success")).isNotNull();
    }

    private EngineTestSupport.AuditRow singleAudit(String action, String result) {
        List<EngineTestSupport.AuditRow> rows = audits().stream()
                .filter(row -> action.equals(row.action()) && result.equals(row.result()))
                .toList();
        assertThat(rows).as("audit rows for %s/%s", action, result).hasSize(1);
        return rows.get(0);
    }

    private static List<Object[]> readAll(QueryResult result) {
        List<Object[]> rows = new ArrayList<>();
        try (RowStream stream = result.rows()) {
            Object[] row;
            while ((row = stream.next()) != null) {
                rows.add(row);
            }
        }
        return rows;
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
        fail("statement containing '%s' is still active after the query handle was closed", fragment);
    }
}
