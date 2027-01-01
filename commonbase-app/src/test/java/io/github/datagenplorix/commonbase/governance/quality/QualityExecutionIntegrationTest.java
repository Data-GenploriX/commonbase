package io.github.datagenplorix.commonbase.governance.quality;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupUsersAndRoles;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.createRole;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.createUser;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.resourceId;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.model.GovernanceIntegrationTest;

/**
 * Quality execution API on real PostgreSQL: all five rule types produce
 * PASSED/FAILED/ERROR results with metrics, batches, scheduler runs, audit,
 * rule/asset/permission guards, and no checked data values in results, logs
 * or audit.
 */
@GovernanceIntegrationTest
class QualityExecutionIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private long sourceId;
    private UUID assetId;
    private Map<String, UUID> columns;
    private final List<Long> ruleIds = new ArrayList<>();
    private final List<UUID> runIds = new ArrayList<>();
    private final Set<String> taskCodes = new LinkedHashSet<>();
    private final List<Long> userIds = new ArrayList<>();
    private final List<String> usernames = new ArrayList<>();
    private final List<Long> roleIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        QualityTestSupport.recreateSchema(jdbcTemplate);
        sourceId = QualityTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("q-src"), testJdbcUrl, testDbUsername, testDbPassword);
        QualityTestSupport.syncSource(restTemplate, adminToken, sourceId, QualityTestSupport.SCHEMA);
        assetId = QualityTestSupport.findPhysicalAssetId(
                jdbcTemplate, sourceId, QualityTestSupport.SCHEMA, "customer_checks");
        columns = QualityTestSupport.columnIds(jdbcTemplate, assetId);
    }

    @AfterEach
    void tearDown() {
        cleanupRunsAndTasks();
        for (Long ruleId : ruleIds) {
            QualityTestSupport.cleanupRule(jdbcTemplate, ruleId);
        }
        cleanupUsersAndRoles(jdbcTemplate, userIds, usernames, roleIds);
        cleanupSource(jdbcTemplate, sourceId);
        QualityTestSupport.dropSchema(jdbcTemplate);
    }

    @Test
    void fiveRuleTypesProducePassedFailedAndErrorResults() {
        long notNullEmail = createRule("email", "邮箱非空", "NOT_NULL", Map.of());
        long notNullNote = createRule("note", "备注非空", "NOT_NULL", Map.of());
        long uniqueCode = createRule("code", "编码唯一", "UNIQUE", Map.of());
        long uniqueId = createRule("id", "主键唯一", "UNIQUE", Map.of());
        long regexEmail = createRule("email", "邮箱格式", "REGEX",
                Map.of("pattern", "^[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}$"));
        long regexCode = createRule("code", "编码格式", "REGEX", Map.of("pattern", "^[A-Z0-9]+$"));
        long regexBad = createRule("email", "非法正则", "REGEX", Map.of("pattern", "["));
        long rangeFail = createRule("amount", "金额范围0-100", "RANGE", Map.of("min", 0, "max", 100));
        long rangePass = createRule("amount", "金额范围0-200", "RANGE", Map.of("min", 0, "max", 200));
        long rowCountPass = createRowCountRule("行数4", Map.of("min", 4, "max", 4));
        long rowCountFail = createRowCountRule("行数至少5", Map.of("min", 5));
        long rowCountMissing = createRowCountRule("行数无阈值", Map.of());

        runAndAssertRule(notNullEmail, "PASSED", true, "SUCCEEDED", 1, 0, 0,
                Map.of("nullCount", 0L));
        runAndAssertRule(notNullNote, "FAILED", false, "SUCCEEDED", 0, 1, 0,
                Map.of("nullCount", 1L));
        runAndAssertRule(uniqueCode, "FAILED", false, "SUCCEEDED", 0, 1, 0,
                Map.of("duplicateGroups", 1L, "duplicateRows", 2L));
        runAndAssertRule(uniqueId, "PASSED", true, "SUCCEEDED", 1, 0, 0,
                Map.of("duplicateGroups", 0L, "duplicateRows", 0L));
        runAndAssertRule(regexEmail, "FAILED", false, "SUCCEEDED", 0, 1, 0,
                Map.of("unmatchedCount", 1L));
        runAndAssertRule(regexCode, "PASSED", true, "SUCCEEDED", 1, 0, 0,
                Map.of("unmatchedCount", 0L));
        runAndAssertRule(regexBad, "ERROR", false, "FAILED", 0, 0, 1, null);
        runAndAssertRule(rangeFail, "FAILED", false, "SUCCEEDED", 0, 1, 0,
                Map.of("outOfRangeCount", 1L));
        runAndAssertRule(rangePass, "PASSED", true, "SUCCEEDED", 1, 0, 0,
                Map.of("outOfRangeCount", 0L));
        runAndAssertRule(rowCountPass, "PASSED", true, "SUCCEEDED", 1, 0, 0,
                Map.of("rowCount", 4L));
        runAndAssertRule(rowCountFail, "FAILED", false, "SUCCEEDED", 0, 1, 0,
                Map.of("rowCount", 4L));
        runAndAssertRule(rowCountMissing, "ERROR", false, "FAILED", 0, 0, 1, null);

        // ERROR results carry a safe message, not a fake pass.
        Map<String, Object> regexBadResult = latestResult(regexBad);
        assertThat(String.valueOf(regexBadResult.get("message")))
                .contains("database operation failed");
        assertThat(regexBadResult).containsEntry("passed", false);
        Map<String, Object> rowCountMissingResult = latestResult(rowCountMissing);
        assertThat(String.valueOf(rowCountMissingResult.get("message")))
                .contains("ROW_COUNT rule requires");

        // The batch history is paginated and validated.
        ResponseEntity<Map<String, Object>> page = get(
                restTemplate, "/api/v1/governance/quality/check-runs?page=1&size=5", adminToken);
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Number) page.getBody().get("total")).longValue())
                .isGreaterThanOrEqualTo((long) runIds.size());
        assertThat((List<?>) page.getBody().get("items")).hasSize(5);
        assertThat(page.getBody()).containsEntry("page", 1).containsEntry("size", 5);
        assertThat(get(restTemplate, "/api/v1/governance/quality/check-runs?page=0", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/governance/quality/check-runs?size=201", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Unknown and disabled rules.
        assertThat(post(restTemplate, "/api/v1/governance/quality/rules/999999999/run",
                Map.of(), adminToken).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        long disabledRule = createRule("email", "停用规则", "NOT_NULL", Map.of());
        ResponseEntity<Map<String, Object>> disabledUpdate = put(
                restTemplate,
                "/api/v1/governance/quality/rules/" + disabledRule,
                Map.of("enabled", false),
                adminToken);
        assertThat(disabledUpdate.getStatusCode()).isEqualTo(HttpStatus.OK);
        long before = count("SELECT COUNT(*) FROM gov_quality_check_run");
        ResponseEntity<Map<String, Object>> disabledRun = post(
                restTemplate,
                "/api/v1/governance/quality/rules/" + disabledRule + "/run",
                Map.of(),
                adminToken);
        assertThat(disabledRun.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(disabledRun.getBody()).containsEntry("error", "conflict");
        assertThat(String.valueOf(disabledRun.getBody().get("message")))
                .contains("quality rule is disabled");
        assertThat(count("SELECT COUNT(*) FROM gov_quality_check_run")).isEqualTo(before);

        // Audit: trigger + handler completion summaries, without sensitive data.
        int auditEvents = 0;
        for (UUID runId : runIds) {
            int events = (int) count(
                    "SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_QUALITY_CHECK_RUN'"
                            + " AND resource_type = 'quality_check_run' AND resource_id = ?",
                    runId.toString());
            assertThat(events).isEqualTo(2);
            auditEvents += events;
        }
        assertThat(auditEvents).isEqualTo(runIds.size() * 2);
        List<String> details = jdbcTemplate.queryForList(
                "SELECT COALESCE(detail, '') FROM audit_log WHERE action = 'GOV_QUALITY_CHECK_RUN'",
                String.class);
        for (String detail : details) {
            assertThat(detail).doesNotContain(testDbPassword)
                    .doesNotContain("bad-email")
                    .doesNotContain("a@example.com");
        }
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE resource_type = 'quality_rule'"
                + " AND action = 'GOV_QUALITY_RULE_CREATE'")).isEqualTo(ruleIds.size());
    }

    @Test
    void completionAuditFailureIsPersistedAsAuditPendingAndLoggedAsError() {
        long ruleId = createRule("email", "审计失败规则", "NOT_NULL", Map.of());
        String function = "t82_fail_quality_audit_" + ruleId;
        String trigger = "t82_fail_quality_audit_trg_" + ruleId;
        jdbcTemplate.execute("create or replace function " + function
                + "() returns trigger language plpgsql as $$ begin"
                + " if NEW.action = 'GOV_QUALITY_CHECK_RUN' and NEW.resource_type = 'quality_check_run'"
                + " and NEW.actor like 'scheduler:gov.quality.%' then"
                + " raise exception 'simulated quality audit failure'; end if;"
                + " return NEW; end $$");
        jdbcTemplate.execute("drop trigger if exists " + trigger + " on audit_log");
        jdbcTemplate.execute("create trigger " + trigger
                + " before insert on audit_log for each row execute function " + function + "()");
        UUID runId;
        Map<String, Object> run;
        try {
            ResponseEntity<Map<String, Object>> triggered = post(
                    restTemplate,
                    "/api/v1/governance/quality/rules/" + ruleId + "/run",
                    Map.of(),
                    adminToken);
            assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            runId = UUID.fromString((String) triggered.getBody().get("runId"));
            track(runId, (String) triggered.getBody().get("taskCode"));
            run = QualityTestSupport.awaitCheckRun(restTemplate, adminToken, runId);
        } finally {
            jdbcTemplate.execute("drop trigger if exists " + trigger + " on audit_log");
            jdbcTemplate.execute("drop function if exists " + function + "()");
        }
        // Data results stay truthful: the rule passed and the batch SUCCEEDED,
        // while the missing audit event is visibly flagged on the batch row.
        assertThat(run)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("passedCount", 1)
                .containsEntry("failedCount", 0)
                .containsEntry("errorCount", 0);
        assertThat(String.valueOf(run.get("message")))
                .contains("audit pending")
                .contains("quality check audit could not be recorded");
        assertThat(latestResult(ruleId)).containsEntry("status", "PASSED");
        // The manual trigger audit (HTTP actor) is still present; only the
        // completion audit written by the scheduler handler is missing.
        List<String> auditDetails = jdbcTemplate.queryForList(
                "SELECT COALESCE(detail, '') FROM audit_log WHERE action = 'GOV_QUALITY_CHECK_RUN'"
                        + " AND resource_id = ?", String.class, runId.toString());
        assertThat(auditDetails).hasSize(1);
        assertThat(auditDetails.get(0)).contains("trigger=MANUAL");
        assertThat(auditDetails).allSatisfy(detail -> assertThat(detail).doesNotContain("status=SUCCEEDED"));
        List<String> logs = jdbcTemplate.queryForList(
                "SELECT message FROM sched_task_run_log WHERE run_id = ?", String.class, runId);
        assertThat(logs).anySatisfy(message -> assertThat(message)
                .contains("audit pending")
                .contains("quality check audit recording failed"));
    }

    @Test
    void assetBatchAndRuleSetChecksWithPermissions() {
        long passRule = createRule("email", "邮箱非空", "NOT_NULL", Map.of());
        long failRule = createRule("code", "编码唯一", "UNIQUE", Map.of());
        long disabledRule = createRowCountRule("行数至少4", Map.of("min", 4));
        assertThat(put(restTemplate, "/api/v1/governance/quality/rules/" + disabledRule,
                Map.of("enabled", false), adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Asset-level batch checks only enabled rules of the asset.
        Map<String, Object> assetCheck = new HashMap<>();
        assetCheck.put("assetId", assetId.toString());
        ResponseEntity<Map<String, Object>> assetTrigger = post(
                restTemplate, "/api/v1/governance/quality/checks", assetCheck, adminToken);
        assertThat(assetTrigger.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID assetRunId = UUID.fromString((String) assetTrigger.getBody().get("runId"));
        String assetTaskCode = (String) assetTrigger.getBody().get("taskCode");
        track(assetRunId, assetTaskCode);
        assertThat(assetTaskCode).isEqualTo("gov.quality.asset." + assetId);
        Map<String, Object> assetRun = QualityTestSupport.awaitCheckRun(
                restTemplate, adminToken, assetRunId);
        assertThat(assetRun)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("assetId", assetId.toString())
                .containsEntry("taskCode", "gov.quality.asset." + assetId)
                .containsEntry("ruleCount", 2)
                .containsEntry("passedCount", 1)
                .containsEntry("failedCount", 1)
                .containsEntry("errorCount", 0)
                .containsEntry("message", "rules=2; passed=1; failed=1; errors=0")
                .containsEntry("createdBy", "test-admin");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT timeout_seconds FROM sched_task_definition WHERE code = ?",
                Integer.class,
                "gov.quality.asset." + assetId)).isEqualTo(3600);
        String ruleIdsJson = jdbcTemplate.queryForObject(
                "SELECT rule_ids FROM gov_quality_check_run WHERE run_id = ?",
                String.class,
                assetRunId);
        assertThat(ruleIdsJson).contains(String.valueOf(passRule), String.valueOf(failRule))
                .doesNotContain(String.valueOf(disabledRule));
        List<String> statuses = jdbcTemplate.queryForList(
                "SELECT status FROM gov_quality_result WHERE run_id = ? ORDER BY status",
                String.class,
                assetRunId);
        assertThat(statuses).containsExactly("FAILED", "PASSED");
        assertThat(schedulerStatus(assetRunId)).isEqualTo("SUCCEEDED");
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_QUALITY_CHECK_RUN'"
                + " AND resource_type = 'quality_check_run' AND resource_id = ?",
                assetRunId.toString())).isEqualTo(2L);

        // Explicit rule set: pass and disabled rules.
        Map<String, Object> passIds = new HashMap<>();
        passIds.put("ruleIds", List.of(passRule));
        ResponseEntity<Map<String, Object>> ruleSetTrigger = post(
                restTemplate, "/api/v1/governance/quality/checks", passIds, adminToken);
        assertThat(ruleSetTrigger.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID ruleSetRunId = UUID.fromString((String) ruleSetTrigger.getBody().get("runId"));
        String ruleSetTaskCode = (String) ruleSetTrigger.getBody().get("taskCode");
        track(ruleSetRunId, ruleSetTaskCode);
        assertThat(ruleSetTaskCode).startsWith("gov.quality.rules.");
        Map<String, Object> ruleSetRun = QualityTestSupport.awaitCheckRun(
                restTemplate, adminToken, ruleSetRunId);
        assertThat(ruleSetRun)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("ruleCount", 1)
                .containsEntry("passedCount", 1)
                .containsEntry("failedCount", 0)
                .containsEntry("errorCount", 0);
        assertThat(ruleSetRun.get("assetId")).isNull();

        Map<String, Object> disabledIds = new HashMap<>();
        disabledIds.put("ruleIds", List.of(disabledRule));
        ResponseEntity<Map<String, Object>> disabledTrigger = post(
                restTemplate, "/api/v1/governance/quality/checks", disabledIds, adminToken);
        assertThat(disabledTrigger.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID disabledRunId = UUID.fromString((String) disabledTrigger.getBody().get("runId"));
        track(disabledRunId, (String) disabledTrigger.getBody().get("taskCode"));
        Map<String, Object> disabledRun = QualityTestSupport.awaitCheckRun(
                restTemplate, adminToken, disabledRunId);
        assertThat(disabledRun)
                .containsEntry("status", "FAILED")
                .containsEntry("ruleCount", 1)
                .containsEntry("errorCount", 1);
        assertThat(schedulerStatus(disabledRunId)).isEqualTo("FAILED");
        Map<String, Object> disabledResult = latestResult(disabledRule);
        assertThat(disabledResult)
                .containsEntry("status", "ERROR")
                .containsEntry("passed", false)
                .containsEntry("runId", disabledRunId.toString());
        assertThat(String.valueOf(disabledResult.get("message"))).contains("rule is disabled");

        // Both asset and rule ids: explicit rules are checked, asset is recorded.
        Map<String, Object> both = new HashMap<>();
        both.put("assetId", assetId.toString());
        both.put("ruleIds", List.of(passRule));
        ResponseEntity<Map<String, Object>> bothTrigger = post(
                restTemplate, "/api/v1/governance/quality/checks", both, adminToken);
        assertThat(bothTrigger.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID bothRunId = UUID.fromString((String) bothTrigger.getBody().get("runId"));
        String bothTaskCode = (String) bothTrigger.getBody().get("taskCode");
        track(bothRunId, bothTaskCode);
        assertThat(bothTaskCode).startsWith("gov.quality.asset." + assetId + ".rules.");
        Map<String, Object> bothRun = QualityTestSupport.awaitCheckRun(
                restTemplate, adminToken, bothRunId);
        assertThat(bothRun)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("ruleCount", 1)
                .containsEntry("assetId", assetId.toString());

        // Invalid batch bodies.
        assertThat(post(restTemplate, "/api/v1/governance/quality/checks", Map.of(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> emptyIds = new HashMap<>();
        emptyIds.put("ruleIds", List.of());
        assertThat(post(restTemplate, "/api/v1/governance/quality/checks", emptyIds, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> nullIds = new HashMap<>();
        List<Long> idsWithNull = new ArrayList<>();
        idsWithNull.add(null);
        nullIds.put("ruleIds", idsWithNull);
        assertThat(post(restTemplate, "/api/v1/governance/quality/checks", nullIds, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> unknownAsset = new HashMap<>();
        unknownAsset.put("assetId", UUID.randomUUID().toString());
        assertThat(post(restTemplate, "/api/v1/governance/quality/checks", unknownAsset, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        Map<String, Object> unknownRule = new HashMap<>();
        unknownRule.put("ruleIds", List.of(999999999L));
        assertThat(post(restTemplate, "/api/v1/governance/quality/checks", unknownRule, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Permission separation: read vs run.
        long readRoleId = createRole(restTemplate, adminToken, "qread",
                List.of(resourceId(restTemplate, adminToken, "governance:quality:read")));
        roleIds.add(readRoleId);
        String readUser = unique("q-reader");
        userIds.add(createUser(restTemplate, adminToken, readUser, "test-password", List.of(readRoleId)));
        usernames.add(readUser);
        String readToken = loginAndGetToken(restTemplate, readUser, "test-password");
        assertThat(get(restTemplate, "/api/v1/governance/quality/check-runs", readToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/governance/quality/rules", readToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(post(restTemplate, "/api/v1/governance/quality/rules/" + passRule + "/run",
                Map.of(), readToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(restTemplate, "/api/v1/governance/quality/checks", assetCheck, readToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(restTemplate, "/api/v1/governance/quality/rules",
                QualityTestSupport.ruleBody(assetId, columns.get("email"), "无权限", "NOT_NULL", Map.of()),
                readToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        long runRoleId = createRole(restTemplate, adminToken, "qrun",
                List.of(resourceId(restTemplate, adminToken, "governance:quality:run")));
        roleIds.add(runRoleId);
        String runUser = unique("q-runner");
        userIds.add(createUser(restTemplate, adminToken, runUser, "test-password", List.of(runRoleId)));
        usernames.add(runUser);
        String runToken = loginAndGetToken(restTemplate, runUser, "test-password");
        ResponseEntity<Map<String, Object>> runByRunner = post(
                restTemplate,
                "/api/v1/governance/quality/rules/" + passRule + "/run",
                Map.of(),
                runToken);
        assertThat(runByRunner.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID runnerRunId = UUID.fromString((String) runByRunner.getBody().get("runId"));
        track(runnerRunId, (String) runByRunner.getBody().get("taskCode"));
        Map<String, Object> runnerRun = QualityTestSupport.awaitCheckRun(
                restTemplate, adminToken, runnerRunId);
        assertThat(runnerRun).containsEntry("status", "SUCCEEDED")
                .containsEntry("createdBy", runUser);
        assertThat(get(restTemplate, "/api/v1/governance/quality/check-runs", runToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get(restTemplate, "/api/v1/governance/quality/rules", runToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        long noneRoleId = createRole(restTemplate, adminToken, "qnone", List.of());
        roleIds.add(noneRoleId);
        String noneUser = unique("q-none");
        userIds.add(createUser(restTemplate, adminToken, noneUser, "test-password", List.of(noneRoleId)));
        usernames.add(noneUser);
        String noneToken = loginAndGetToken(restTemplate, noneUser, "test-password");
        assertThat(get(restTemplate, "/api/v1/governance/quality/check-runs", noneToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(restTemplate, "/api/v1/governance/quality/rules/" + passRule + "/run",
                Map.of(), noneToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private long createRule(String columnName, String name, String ruleType, Object params) {
        UUID columnId = "ROW_COUNT".equals(ruleType) ? null : columns.get(columnName);
        assertThat(columnId != null || "ROW_COUNT".equals(ruleType))
                .as("column %s must exist", columnName)
                .isTrue();
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                QualityTestSupport.ruleBody(assetId, columnId, name, ruleType, params),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = idOf(created);
        ruleIds.add(id);
        return id;
    }

    private long createRowCountRule(String name, Object params) {
        return createRule(null, name, "ROW_COUNT", params);
    }

    private void runAndAssertRule(
            long ruleId,
            String resultStatus,
            boolean passed,
            String batchStatus,
            int passedCount,
            int failedCount,
            int errorCount,
            Map<String, Long> expectedMetrics) {
        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate,
                "/api/v1/governance/quality/rules/" + ruleId + "/run",
                Map.of(),
                adminToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID runId = UUID.fromString((String) triggered.getBody().get("runId"));
        track(runId, (String) triggered.getBody().get("taskCode"));
        Map<String, Object> run = QualityTestSupport.awaitCheckRun(restTemplate, adminToken, runId);
        assertThat(run)
                .containsEntry("status", batchStatus)
                .containsEntry("taskCode", "gov.quality.rule." + ruleId)
                .containsEntry("ruleCount", 1)
                .containsEntry("passedCount", passedCount)
                .containsEntry("failedCount", failedCount)
                .containsEntry("errorCount", errorCount)
                .containsEntry("createdBy", "test-admin");
        assertThat(run.get("assetId")).isNull();
        Map<String, Object> result = latestResult(ruleId);
        assertThat(result)
                .containsEntry("runId", runId.toString())
                .containsEntry("status", resultStatus)
                .containsEntry("passed", passed);
        if (expectedMetrics == null) {
            assertThat(result.get("metrics")).isNull();
        } else {
            @SuppressWarnings("unchecked")
            Map<String, Object> metrics = (Map<String, Object>) result.get("metrics");
            for (Map.Entry<String, Long> entry : expectedMetrics.entrySet()) {
                assertThat(((Number) metrics.get(entry.getKey())).longValue())
                        .as("metric %s", entry.getKey())
                        .isEqualTo(entry.getValue());
            }
        }
        String message = String.valueOf(result.get("message"));
        assertThat(message)
                .doesNotContain("a@example.com")
                .doesNotContain("bad-email")
                .doesNotContain("c@example.com")
                .doesNotContain("d@example.com")
                .doesNotContain("A1")
                .doesNotContain("B2")
                .doesNotContain("C3")
                .doesNotContain(testDbPassword);
        assertThat(schedulerStatus(runId))
                .isEqualTo("SUCCEEDED".equals(batchStatus) ? "SUCCEEDED" : "FAILED");
        assertThat(count("SELECT COUNT(*) FROM sched_task_definition WHERE code = ?"
                + " AND handler_type = 'governance.quality-check' AND cron_expression IS NULL"
                + " AND timeout_seconds = 3600",
                "gov.quality.rule." + ruleId)).isEqualTo(1L);
    }

    private Map<String, Object> latestResult(long ruleId) {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate,
                "/api/v1/governance/quality/results?ruleId=" + ruleId + "&page=1&size=5",
                adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<?> items = (List<?>) response.getBody().get("items");
        assertThat(items).as("results for rule %s", ruleId).isNotEmpty();
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) items.get(0);
        return result;
    }

    private String schedulerStatus(UUID runId) {
        // The governance run row is finalized just before the handler returns;
        // the scheduler records its own terminal state asynchronously afterwards.
        long deadline = System.currentTimeMillis() + 5_000L;
        String status = null;
        while (System.currentTimeMillis() < deadline) {
            List<String> statuses = jdbcTemplate.queryForList(
                    "SELECT status FROM sched_task_run WHERE run_id = ?", String.class, runId);
            if (!statuses.isEmpty()) {
                status = statuses.get(0);
                if ("SUCCEEDED".equals(status) || "FAILED".equals(status)
                        || "CANCELED".equals(status)) {
                    return status;
                }
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return status;
    }

    private void track(UUID runId, String taskCode) {
        runIds.add(runId);
        if (taskCode != null) {
            taskCodes.add(taskCode);
        }
    }

    private void cleanupRunsAndTasks() {
        for (UUID runId : runIds) {
            QualityTestSupport.cleanupCheckRun(jdbcTemplate, runId);
        }
        for (String taskCode : taskCodes) {
            QualityTestSupport.cleanupTaskCode(jdbcTemplate, taskCode);
        }
        for (Long ruleId : ruleIds) {
            QualityTestSupport.cleanupTaskCode(jdbcTemplate, "gov.quality.rule." + ruleId);
        }
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }
}
