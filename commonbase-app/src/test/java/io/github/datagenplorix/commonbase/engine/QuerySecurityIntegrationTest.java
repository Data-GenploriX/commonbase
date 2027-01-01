package io.github.datagenplorix.commonbase.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Security surface of the query engine: read-only SQL validation, statement
 * capabilities, data source availability errors, request validation and audit
 * detail that never contains SQL or bound values.
 */
@EngineIntegrationTest
class QuerySecurityIntegrationTest extends EngineIntegrationTestBase {

    @Test
    void rejectsDdlDmlMultiStatementAndDataModifyingCte() {
        List<String> forbidden = List.of(
                "insert into engine_sample.customers (id, name, balance) values (99, 'x', 0)",
                "update engine_sample.customers set phone = 'hacked'",
                "delete from engine_sample.customers",
                "drop table engine_sample.customers",
                "create table engine_sample.should_not_exist (id bigint)",
                "alter table engine_sample.customers add column hacked text",
                "truncate table engine_sample.customers",
                "select 1; select 2",
                "select 1; drop table engine_sample.customers",
                "with x as (delete from engine_sample.customers returning id) select * from x",
                "explain analyze insert into engine_sample.customers (id, name, balance) values (99, 'x', 0)",
                "select id into engine_sample.should_not_exist from engine_sample.customers",
                "grant all on engine_sample.customers to public",
                "call some_procedure()");

        for (String sql : forbidden) {
            QueryException failure = executeAndExpectFailure(
                    QueryRequest.builder().dataSourceId(sourceId).sql(sql).build());
            assertThat(failure.code()).as("SQL: %s", sql).isEqualTo(QueryError.INVALID_SQL);
        }

        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from engine_sample.customers", Integer.class)).isEqualTo(5);
        assertThat(jdbcTemplate.queryForObject(
                "select phone from engine_sample.customers where id = 1", String.class))
                .isEqualTo("13800138000");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables "
                        + "where table_schema = 'engine_sample' and table_name = 'should_not_exist'",
                Integer.class)).isZero();

        List<EngineTestSupport.AuditRow> queryAudits = audits().stream()
                .filter(row -> "QUERY".equals(row.action()))
                .toList();
        assertThat(queryAudits).hasSize(forbidden.size());
        assertThat(queryAudits).allSatisfy(row -> {
            assertThat(row.result()).isEqualTo("failed");
            assertThat(row.detail()).contains("error=INVALID_SQL");
        });
        assertThat(auditsFor(QueryAction.QUERY, "success")).isEmpty();
    }

    @Test
    void acceptsSelectWithShowExplainAndWithButNotUnsupportedDescribe() {
        QueryRequest withRequest = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("with recent as (select id from engine_sample.customers where id <= 2) "
                        + "select id from recent order by id")
                .build();
        try (QueryHandle handle = queryService.execute(
                withRequest, security(QueryAction.QUERY), auditContext())) {
            List<Object[]> rows = readAll(handle.awaitResult());
            assertThat(rows).extracting(row -> ((Number) row[0]).longValue()).containsExactly(1L, 2L);
        }

        QueryRequest showRequest = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("show server_version")
                .build();
        try (QueryHandle handle = queryService.execute(
                showRequest, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            assertThat(result.columns()).hasSize(1);
            assertThat(readAll(result)).hasSize(1);
        }

        QueryRequest explainRequest = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("explain select id from engine_sample.customers where id = 1")
                .build();
        try (QueryHandle handle = queryService.execute(
                explainRequest, security(QueryAction.QUERY), auditContext())) {
            assertThat(readAll(handle.awaitResult())).isNotEmpty();
        }

        // PostgreSQL does not support DESCRIBE, so its capabilities exclude it.
        QueryException describe = executeAndExpectFailure(QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("describe engine_sample.customers")
                .build());
        assertThat(describe.code()).isEqualTo(QueryError.INVALID_SQL);
        assertThat(describe.getMessage()).contains("DESCRIBE");

        assertThat(auditsFor(QueryAction.QUERY, "success")).hasSize(3);
        assertThat(auditsFor(QueryAction.QUERY, "failed")).hasSize(1);
    }

    @Test
    void rejectsMissingAndDisabledDataSources() {
        QueryRequest missing = QueryRequest.builder()
                .dataSourceId(2_147_483_000L)
                .sql("select 1")
                .build();
        QueryException notFound = executeAndExpectFailure(missing);
        assertThat(notFound.code()).isEqualTo(QueryError.DATA_SOURCE_UNAVAILABLE);
        assertThat(notFound.getMessage()).contains("not found");

        otherSourceId = EngineTestSupport.createDataSource(
                jdbcTemplate, passwordCipher, "POSTGRESQL",
                testJdbcUrl, testDbUsername, testDbPassword, false);
        QueryRequest disabled = QueryRequest.builder()
                .dataSourceId(otherSourceId)
                .sql("select 1")
                .build();
        QueryException disabledFailure = executeAndExpectFailure(disabled);
        assertThat(disabledFailure.code()).isEqualTo(QueryError.DATA_SOURCE_UNAVAILABLE);
        assertThat(disabledFailure.getMessage()).contains("disabled");

        List<EngineTestSupport.AuditRow> failed = auditsFor(QueryAction.QUERY, "failed");
        assertThat(failed).hasSize(2);
        assertThat(failed).allSatisfy(row ->
                assertThat(row.detail()).contains("error=DATA_SOURCE_UNAVAILABLE"));
    }

    @Test
    void sourceTypeWithoutRegisteredEngineIsRejectedWithUnsupportedEngine() {
        otherSourceId = EngineTestSupport.createDataSource(
                jdbcTemplate, passwordCipher, "ORACLE",
                "jdbc:oracle:thin:@db.example:1521/XE", "oracle-user", "oracle-pass", true);
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(otherSourceId)
                .sql("select 1 from dual")
                .build();

        QueryException failure = executeAndExpectFailure(request);

        assertThat(failure.code()).isEqualTo(QueryError.UNSUPPORTED_ENGINE);
        assertThat(failure.getMessage()).doesNotContain("oracle-pass");
        EngineTestSupport.AuditRow audit = singleAudit("QUERY");
        assertThat(audit.result()).isEqualTo("failed");
        assertThat(audit.detail()).contains("error=UNSUPPORTED_ENGINE").doesNotContain("oracle-pass");
    }

    @Test
    void connectionFailureIsMappedToConnectionFailed() {
        otherSourceId = EngineTestSupport.createDataSource(
                jdbcTemplate, passwordCipher, "POSTGRESQL",
                "jdbc:postgresql://127.0.0.1:1/commonbase?connectTimeout=1&socketTimeout=1&loginTimeout=1",
                "nobody", "wrong-password-value", true);
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(otherSourceId)
                .sql("select 1")
                .build();

        QueryException failure = executeAndExpectFailure(request);

        assertThat(failure.code()).isEqualTo(QueryError.CONNECTION_FAILED);
        assertThat(failure.getMessage()).doesNotContain("wrong-password-value");
        EngineTestSupport.AuditRow audit = singleAudit("QUERY");
        assertThat(audit.result()).isEqualTo("failed");
        assertThat(audit.detail())
                .contains("error=CONNECTION_FAILED")
                .doesNotContain("wrong-password-value")
                .doesNotContain("select");
    }

    @Test
    void invalidRequestsAreRejectedWithoutRunningSql() {
        QueryException timeout = executeAndExpectFailure(QueryRequest.builder()
                .dataSourceId(sourceId).sql("select 1").timeoutSeconds(0).build());
        assertThat(timeout.code()).isEqualTo(QueryError.INVALID_REQUEST);

        QueryException maxRows = executeAndExpectFailure(QueryRequest.builder()
                .dataSourceId(sourceId).sql("select 1").maxRows(0).build());
        assertThat(maxRows.code()).isEqualTo(QueryError.INVALID_REQUEST);

        QueryException blank = executeAndExpectFailure(QueryRequest.builder()
                .dataSourceId(sourceId).sql("   ").build());
        assertThat(blank.code()).isEqualTo(QueryError.INVALID_SQL);

        QueryException tooLong = executeAndExpectFailure(QueryRequest.builder()
                .dataSourceId(sourceId).sql("select 1 /*" + "x".repeat(70_000) + "*/").build());
        assertThat(tooLong.code()).isEqualTo(QueryError.INVALID_SQL);

        try {
            queryService.execute(null, security(QueryAction.QUERY), auditContext());
            fail("expected a QueryException");
        } catch (QueryException exception) {
            assertThat(exception.code()).isEqualTo(QueryError.INVALID_REQUEST);
        }
        try {
            queryService.execute(QueryRequest.builder()
                    .dataSourceId(sourceId).sql("select 1").build(), null, auditContext());
            fail("expected a QueryException");
        } catch (QueryException exception) {
            assertThat(exception.code()).isEqualTo(QueryError.INVALID_REQUEST);
        }
        try {
            queryService.exportCsv(QueryRequest.builder()
                    .dataSourceId(sourceId).sql("select 1").build(),
                    security(QueryAction.EXPORT), auditContext(), null);
            fail("expected a QueryException");
        } catch (QueryException exception) {
            assertThat(exception.code()).isEqualTo(QueryError.INVALID_REQUEST);
        }

        assertThat(auditsFor(QueryAction.QUERY, "failed")).hasSize(4);
        assertThat(auditsFor(QueryAction.QUERY, "success")).isEmpty();
    }

    @Test
    void auditFailureNeverContainsSqlTextOrLiterals() {
        String secret = "top-secret-value";
        QueryException failure = executeAndExpectFailure(QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("delete from engine_sample.customers where note = '" + secret + "'")
                .build());

        assertThat(failure.code()).isEqualTo(QueryError.INVALID_SQL);
        EngineTestSupport.AuditRow audit = singleAudit("QUERY");
        assertThat(audit.result()).isEqualTo("failed");
        assertThat(audit.detail())
                .contains("error=INVALID_SQL")
                .doesNotContain(secret)
                .doesNotContain("delete")
                .doesNotContain("customers");
    }

    @Test
    void boundParameterValuesNeverAppearInExceptionMessageOrCauseChain() {
        String secret = "engine-secret-value-123";
        QueryException failure = executeAndExpectFailure(QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select cast(? as integer)")
                .parameter(secret)
                .build());

        assertThat(failure.code()).isEqualTo(QueryError.EXECUTION_FAILED);
        assertThat(failure.getMessage()).doesNotContain(secret);
        Throwable cause = failure.getCause();
        assertThat(cause).isNotNull();
        while (cause != null) {
            assertThat(cause.getMessage()).doesNotContain(secret);
            cause = cause.getCause();
        }
        EngineTestSupport.AuditRow audit = singleAudit("QUERY");
        assertThat(audit.result()).isEqualTo("failed");
        assertThat(audit.detail()).doesNotContain(secret).doesNotContain("cast");
    }

    @Test
    void postgresQueryRunsInAReadOnlyTransaction() {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("show transaction_read_only")
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            List<Object[]> rows = readAll(handle.awaitResult());
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0)[0]).isEqualTo("on");
        }

        assertThat(singleAudit("QUERY").result()).isEqualTo("success");
    }

    @Test
    void allowedSqlWithSemicolonsAndKeywordsInsideStringsOrCommentsIsAccepted() {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("/* delete from x; */ select 'drop table y; update z' as note, $$insert into q$$ as other -- ; delete\n")
                .build();
        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            assertThat(result.columns()).extracting(ResultColumn::name).containsExactly("note", "other");
            List<Object[]> rows = readAll(result);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0)[0]).isEqualTo("drop table y; update z");
            assertThat(rows.get(0)[1]).isEqualTo("insert into q");
        }
    }

    private QueryException executeAndExpectFailure(QueryRequest request) {
        try {
            QueryHandle handle = queryService.execute(
                    request, security(QueryAction.QUERY), auditContext());
            try {
                handle.awaitResult();
            } finally {
                handle.close();
            }
            fail("expected the query to be rejected");
            return null;
        } catch (QueryException exception) {
            return exception;
        }
    }

    private EngineTestSupport.AuditRow singleAudit(String action) {
        List<EngineTestSupport.AuditRow> rows = audits().stream()
                .filter(row -> action.equals(row.action()))
                .toList();
        assertThat(rows).as("audit rows for %s", action).hasSize(1);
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
}
