package io.github.datagenplorix.commonbase.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Column-level permission and masking behaviour of {@link QueryService}
 * against real policies in {@code data_permission_policy} and the Phase 2
 * {@code PermissionEvaluator}: DENY rejects (also for filter-only bindings),
 * MASK applies NULL/PARTIAL per the frozen Phase 5 rules, ALLOW passes through,
 * role subjects work, and export cannot be used to bypass an export policy.
 */
@EngineIntegrationTest
class ColumnPermissionIntegrationTest extends EngineIntegrationTestBase {

    @Test
    void maskNullPolicyNullsValuesAndAuditsPolicyMask() {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "QUERY", "MASK", "NULL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, phone, name from engine_sample.customers order by id")
                .columnBinding(binding(COL_PHONE, "phone"))
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            assertThat(result.columns()).extracting(ResultColumn::name)
                    .containsExactly("id", "phone", "name");
            assertThat(result.columns()).extracting(ResultColumn::masked)
                    .containsExactly(false, true, false);
            List<Object[]> rows = readAll(result);
            assertThat(rows).hasSize(5);
            assertThat(rows).allSatisfy(row -> assertThat(row[1]).isNull());
            assertThat(rows.get(0)[2]).isEqualTo("Alice");
            assertThat(rows.get(3)[2]).isEqualTo("D");
        }

        EngineTestSupport.AuditRow policy = singleAudit("POLICY_MASK");
        assertThat(policy.result()).isEqualTo("success");
        assertThat(policy.detail())
                .contains("action=QUERY")
                .contains("maskedBindings=1")
                .contains("maskedColumns=1")
                .contains("maskTypes=NULL");
        EngineTestSupport.AuditRow query = singleAudit("QUERY");
        assertThat(query.result()).isEqualTo("success");
        assertThat(query.detail()).contains("maskedColumns=1").contains("rows=5");
    }

    @Test
    void maskPartialPolicyMasksStringsAndNumbers() {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "QUERY", "MASK", "PARTIAL");
        savePolicy("USER", String.valueOf(userId), COL_BALANCE, "QUERY", "MASK", "PARTIAL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, phone, balance from engine_sample.customers order by id")
                .columnBinding(binding(COL_PHONE, "phone"))
                .columnBinding(binding(COL_BALANCE, "balance"))
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            assertThat(result.columns()).extracting(ResultColumn::masked)
                    .containsExactly(false, true, true);
            List<Object[]> rows = readAll(result);
            assertThat(rows).extracting(row -> row[1]).containsExactly(
                    "1*********0", "**", "*", null, "");
            assertThat(rows).extracting(row -> row[2]).containsExactly(
                    "1******7", "1***4", "1**0", "0**0", "1****0");
            // Column values are returned as masked text, other columns are untouched.
            assertThat(((Number) rows.get(0)[0]).longValue()).isEqualTo(1L);
        }

        EngineTestSupport.AuditRow policy = singleAudit("POLICY_MASK");
        assertThat(policy.detail())
                .contains("maskedBindings=2")
                .contains("maskedColumns=2")
                .contains("maskTypes=PARTIAL");
        assertThat(singleAudit("QUERY").detail()).contains("maskedColumns=2");
    }

    @Test
    void denyPolicyRejectsQueryAndAuditsPolicyDeny() {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "QUERY", "DENY", null);
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, phone from engine_sample.customers order by id")
                .columnBinding(binding(COL_PHONE, "phone"))
                .build();

        QueryException failure = executeAndExpectFailure(request);

        assertThat(failure.code()).isEqualTo(QueryError.PERMISSION_DENIED);
        assertThat(failure.getMessage()).contains(COL_PHONE);
        assertThat(auditsFor(QueryAction.QUERY, "success")).isEmpty();
        EngineTestSupport.AuditRow denied = singleAudit("POLICY_DENY");
        assertThat(denied.result()).isEqualTo("denied");
        assertThat(denied.detail())
                .contains("action=QUERY")
                .contains("deniedColumns=1")
                .contains("columnIds=" + COL_PHONE);
        EngineTestSupport.AuditRow query = singleAudit("QUERY");
        assertThat(query.result()).isEqualTo("failed");
        assertThat(query.detail()).contains("error=PERMISSION_DENIED");
    }

    @Test
    void denyPolicyAlsoAppliesToBindingsThatAreNotReturned() {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "QUERY", "DENY", null);
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id from engine_sample.customers where phone is not null order by id")
                .columnBinding(binding(COL_PHONE, null))
                .build();

        QueryException failure = executeAndExpectFailure(request);

        assertThat(failure.code()).isEqualTo(QueryError.PERMISSION_DENIED);
        assertThat(singleAudit("POLICY_DENY").result()).isEqualTo("denied");
    }

    @Test
    void driverErrorsNeverLeakValuesOfMaskedColumns() {
        String phone = "13800138000";
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "QUERY", "MASK", "PARTIAL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                // The database rejects the cast and PostgreSQL's error message
                // quotes the stored value of the MASKed phone column.
                .sql("select cast(phone as integer) from engine_sample.customers where id = 1")
                .columnBinding(binding(COL_PHONE, "phone"))
                .build();

        QueryException failure = executeAndExpectFailure(request);

        assertThat(failure.code()).isEqualTo(QueryError.EXECUTION_FAILED);
        assertThat(failure.sqlState()).isEqualTo("22003");
        assertThat(failure.getMessage())
                .doesNotContain(phone)
                .doesNotContain("out of range")
                .contains("query execution failed")
                .contains("22003")
                .contains("PSQLException");
        Throwable cause = failure.getCause();
        assertThat(cause).isNotNull();
        while (cause != null) {
            assertThat(cause.getMessage()).doesNotContain(phone);
            cause = cause.getCause();
        }

        EngineTestSupport.AuditRow mask = singleAudit("POLICY_MASK");
        assertThat(mask.detail()).contains("maskTypes=PARTIAL");
        EngineTestSupport.AuditRow query = singleAudit("QUERY");
        assertThat(query.result()).isEqualTo("failed");
        assertThat(query.detail())
                .contains("error=EXECUTION_FAILED")
                .doesNotContain(phone)
                .doesNotContain("select");
    }

    @Test
    void allowWithoutPolicyReturnsOriginalValuesAndNoPolicyAudit() {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, phone, balance from engine_sample.customers order by id")
                .columnBinding(binding(COL_PHONE, "phone"))
                .columnBinding(binding(COL_BALANCE, "balance"))
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            assertThat(result.columns()).extracting(ResultColumn::masked)
                    .containsExactly(false, false, false);
            List<Object[]> rows = readAll(result);
            assertThat(rows.get(0)[1]).isEqualTo("13800138000");
            assertThat((BigDecimal) rows.get(0)[2]).isEqualByComparingTo("12345.67");
            assertThat(rows.get(2)[1]).isEqualTo("x");
            assertThat(rows.get(3)[1]).isNull();
        }

        assertThat(auditsFor(QueryAction.QUERY, "success")).hasSize(1);
        assertThat(audits().stream().map(EngineTestSupport.AuditRow::action))
                .containsExactly("QUERY");
    }

    @Test
    void roleSubjectMaskPolicyAppliesThroughUserRoleMapping() {
        long roleId = saveRole("ENGINE_MASK_ROLE");
        EngineTestSupport.assignRole(jdbcTemplate, userId, roleId);
        savePolicy("ROLE", String.valueOf(roleId), COL_EMAIL, "QUERY", "MASK", "PARTIAL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select email from engine_sample.customers where id = 1")
                .columnBinding(binding(COL_EMAIL, "email"))
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            List<Object[]> rows = readAll(result);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0)[0]).isEqualTo("a" + "*".repeat(15) + "m");
        }

        assertThat(singleAudit("POLICY_MASK").detail()).contains("maskTypes=PARTIAL");
    }

    @Test
    void tableLevelMaskPolicyAppliesThroughTheBindingPath() {
        saveTablePolicy("USER", String.valueOf(userId), TABLE_PATH, "QUERY", "MASK", "PARTIAL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select phone from engine_sample.customers where id = 1")
                .columnBinding(binding(COL_PHONE, "phone"))
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            List<Object[]> rows = readAll(handle.awaitResult());
            assertThat(rows.get(0)[0]).isEqualTo("1*********0");
        }
    }

    @Test
    void maskBindingWhoseOutputColumnIsMissingFailsClosed() {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "QUERY", "MASK", "PARTIAL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, phone from engine_sample.customers order by id")
                .columnBinding(binding(COL_PHONE, "phone_alias"))
                .build();

        QueryException failure = executeAndExpectFailure(request);

        assertThat(failure.code()).isEqualTo(QueryError.MASKING_FAILED);
        assertThat(auditsFor(QueryAction.QUERY, "success")).isEmpty();
        EngineTestSupport.AuditRow query = singleAudit("QUERY");
        assertThat(query.result()).isEqualTo("failed");
        assertThat(query.detail()).contains("error=MASKING_FAILED");
        // The mask decision itself is still audited before execution.
        assertThat(singleAudit("POLICY_MASK").result()).isEqualTo("success");
    }

    @Test
    void duplicateResultLabelsAreAllMaskedInQueryAndCsv() throws Exception {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "QUERY", "MASK", "PARTIAL");
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "EXPORT", "MASK", "PARTIAL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, phone as phone, phone as phone "
                        + "from engine_sample.customers where id = 1")
                .columnBinding(binding(COL_PHONE, "phone"))
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            assertThat(result.columns()).extracting(ResultColumn::masked)
                    .containsExactly(false, true, true);
            List<Object[]> rows = readAll(result);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0)[1]).isEqualTo("1*********0");
            assertThat(rows.get(0)[2]).isEqualTo("1*********0");
        }
        EngineTestSupport.AuditRow query = singleAudit("QUERY");
        assertThat(query.result()).isEqualTo("success");
        assertThat(query.detail()).contains("maskedColumns=2");

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        queryService.exportCsv(request, security(QueryAction.EXPORT), auditContext(), output);
        assertThat(output.toString(StandardCharsets.UTF_8))
                .isEqualTo("id,phone,phone\r\n1,1*********0,1*********0\r\n");
        EngineTestSupport.AuditRow export = singleAudit("EXPORT");
        assertThat(export.result()).isEqualTo("success");
        assertThat(export.detail()).contains("maskedColumns=2").contains("rows=1");
    }

    @Test
    void caseInsensitiveMaskConflictMasksAllColumnsWithTheStrongestMask() {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "QUERY", "MASK", "PARTIAL");
        savePolicy("USER", String.valueOf(userId), COL_EMAIL, "QUERY", "MASK", "NULL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, phone as phone, email as PHONE "
                        + "from engine_sample.customers where id = 1")
                .columnBinding(binding(COL_PHONE, "phone"))
                .columnBinding(binding(COL_EMAIL, "PHONE"))
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            assertThat(result.columns()).extracting(ResultColumn::masked)
                    .containsExactly(false, true, true);
            List<Object[]> rows = readAll(result);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0)[1]).isNull();
            assertThat(rows.get(0)[2]).isNull();
        }

        EngineTestSupport.AuditRow query = singleAudit("QUERY");
        assertThat(query.result()).isEqualTo("success");
        assertThat(query.detail()).contains("maskedColumns=2");
    }

    @Test
    void maskBindingWithoutOutputNameIsAuditedButMasksNothing() {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "QUERY", "MASK", "PARTIAL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id from engine_sample.customers where phone is not null order by id")
                .columnBinding(binding(COL_PHONE, null))
                .build();

        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            QueryResult result = handle.awaitResult();
            assertThat(result.columns()).extracting(ResultColumn::masked).containsExactly(false);
            assertThat(readAll(result)).hasSize(4);
        }

        EngineTestSupport.AuditRow mask = singleAudit("POLICY_MASK");
        assertThat(mask.detail()).contains("maskedBindings=1").contains("maskedColumns=0");
        EngineTestSupport.AuditRow query = singleAudit("QUERY");
        assertThat(query.result()).isEqualTo("success");
        assertThat(query.detail()).contains("maskedColumns=0").contains("rows=4");
    }

    @Test
    void exportDenyCannotBeBypassedByQueryAction() throws Exception {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "EXPORT", "DENY", null);
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, phone from engine_sample.customers order by id")
                .columnBinding(binding(COL_PHONE, "phone"))
                .build();

        // QUERY is not denied: the user may still read the column through the query API.
        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            List<Object[]> rows = readAll(handle.awaitResult());
            assertThat(rows.get(0)[1]).isEqualTo("13800138000");
        }
        assertThat(auditsFor(QueryAction.QUERY, "success")).hasSize(1);

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        // Even when the caller claims QUERY, exportCsv always evaluates EXPORT.
        QueryException failure = exportAndExpectFailure(
                request, security(QueryAction.QUERY), output);

        assertThat(failure.code()).isEqualTo(QueryError.PERMISSION_DENIED);
        assertThat(output.size()).isZero();
        EngineTestSupport.AuditRow denied = singleAudit("POLICY_DENY");
        assertThat(denied.result()).isEqualTo("denied");
        assertThat(denied.detail()).contains("action=EXPORT").contains("deniedColumns=1");
        EngineTestSupport.AuditRow export = singleAudit("EXPORT");
        assertThat(export.result()).isEqualTo("failed");
        assertThat(export.detail()).contains("error=PERMISSION_DENIED");
    }

    @Test
    void exportMaskIsEnforcedEvenWhenContextSaysQuery() throws Exception {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "EXPORT", "MASK", "NULL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, phone from engine_sample.customers order by id")
                .columnBinding(binding(COL_PHONE, "phone"))
                .build();

        // QUERY is unrestricted, so the query result exposes the raw values.
        try (QueryHandle handle = queryService.execute(
                request, security(QueryAction.QUERY), auditContext())) {
            List<Object[]> rows = readAll(handle.awaitResult());
            assertThat(rows.get(0)[1]).isEqualTo("13800138000");
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        queryService.exportCsv(request, security(QueryAction.QUERY), auditContext(), output);

        String csv = output.toString(StandardCharsets.UTF_8);
        assertThat(csv).isEqualTo("id,phone\r\n1,\r\n2,\r\n3,\r\n4,\r\n5,\r\n");
        EngineTestSupport.AuditRow mask = singleAudit("POLICY_MASK");
        assertThat(mask.detail()).contains("action=EXPORT").contains("maskTypes=NULL");
        EngineTestSupport.AuditRow export = singleAudit("EXPORT");
        assertThat(export.result()).isEqualTo("success");
        assertThat(export.detail()).contains("maskedColumns=1").contains("rows=5");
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

    private QueryException exportAndExpectFailure(
            QueryRequest request, QuerySecurityContext security, ByteArrayOutputStream output) {
        try {
            queryService.exportCsv(request, security, auditContext(), output);
            fail("expected the export to be rejected");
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
