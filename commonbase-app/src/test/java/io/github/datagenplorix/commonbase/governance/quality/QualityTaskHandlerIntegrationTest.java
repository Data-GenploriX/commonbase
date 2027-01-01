package io.github.datagenplorix.commonbase.governance.quality;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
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
import io.github.datagenplorix.commonbase.scheduler.api.TaskCancelledException;
import io.github.datagenplorix.commonbase.scheduler.api.TaskTimeoutException;

/**
 * Quality handler semantics without the scheduler: missing/disabled/
 * unsupported rules produce ERROR results (never a fake pass), failed rules
 * are normal findings, batch-level errors throw so the scheduler marks the run
 * failed, cancellation/timeout write CANCELLED batches, checked data values
 * never appear in results/logs/audit, and a successful run writes the same
 * batch row the trigger would have created.
 */
@GovernanceIntegrationTest
class QualityTaskHandlerIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private QualityCheckTaskHandler taskHandler;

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
    private final List<UUID> fixtureAssets = new ArrayList<>();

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
        for (UUID runId : runIds) {
            QualityTestSupport.cleanupCheckRun(jdbcTemplate, runId);
        }
        for (String taskCode : taskCodes) {
            QualityTestSupport.cleanupTaskCode(jdbcTemplate, taskCode);
        }
        for (Long ruleId : ruleIds) {
            QualityTestSupport.cleanupRule(jdbcTemplate, ruleId);
            QualityTestSupport.cleanupTaskCode(jdbcTemplate, "gov.quality.rule." + ruleId);
        }
        for (UUID asset : fixtureAssets) {
            jdbcTemplate.update("DELETE FROM gov_asset WHERE id = ?", asset);
        }
        cleanupSource(jdbcTemplate, sourceId);
        QualityTestSupport.dropSchema(jdbcTemplate);
    }

    @Test
    void handlerFailureModesResultsAndCancellation() {
        long failingRule = createRule("note", "备注非空", "NOT_NULL", Map.of());
        long validRule = createRule("email", "邮箱非空", "NOT_NULL", Map.of());
        long disabledRule = createRule("email", "停用规则", "NOT_NULL", Map.of());
        assertThat(put(restTemplate, "/api/v1/governance/quality/rules/" + disabledRule,
                Map.of("enabled", false), adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        Long unsupportedRule = jdbcTemplate.queryForObject(
                "INSERT INTO gov_quality_rule (asset_id, column_id, name, rule_type, params,"
                        + " severity, enabled, created_by, created_at, updated_by, updated_at)"
                        + " VALUES (?, ?, '不支持的规则类型', 'LENGTH', '{}', 'ERROR', TRUE,"
                        + " 'test-fixture', CURRENT_TIMESTAMP, 'test-fixture', CURRENT_TIMESTAMP)"
                        + " RETURNING id",
                Long.class,
                assetId,
                columns.get("email"));
        assertThat(unsupportedRule).isNotNull();
        ruleIds.add(unsupportedRule);

        // A rule that finds bad data is a completed check (batch SUCCEEDED, result FAILED).
        UUID failingRunId = track(UUID.randomUUID(), "gov.quality.rule." + failingRule);
        QualityTestSupport.RecordingTaskContext failingContext = new QualityTestSupport.RecordingTaskContext(
                failingRunId,
                "gov.quality.rule." + failingRule,
                Map.of("ruleId", failingRule),
                false,
                false);
        taskHandler.execute(failingContext);
        Map<String, Object> failingRow = jdbcTemplate.queryForMap(
                "SELECT status, asset_id, rule_ids, rule_count, passed_count, failed_count,"
                        + " error_count, message, created_by FROM gov_quality_check_run"
                        + " WHERE run_id = ?",
                failingRunId);
        assertThat(failingRow)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rule_count", 1)
                .containsEntry("passed_count", 0)
                .containsEntry("failed_count", 1)
                .containsEntry("error_count", 0)
                .containsEntry("message", "rules=1; passed=0; failed=1; errors=0")
                .containsEntry("rule_ids", "[" + failingRule + "]");
        assertThat(failingRow.get("asset_id")).isNull();
        assertThat(failingRow.get("created_by")).isNull();
        Map<String, Object> failingResult = jdbcTemplate.queryForMap(
                "SELECT status, passed, metrics, message FROM gov_quality_result WHERE run_id = ?",
                failingRunId);
        assertThat(failingResult)
                .containsEntry("status", "FAILED")
                .containsEntry("passed", false)
                .containsEntry("metrics", "{\"nullCount\":1}")
                .containsEntry("message", "null values found: 1");
        assertThat(failingContext.logs()).isNotEmpty();
        assertThat(failingContext.logs()).anyMatch(log -> log.contains("quality rule " + failingRule + " FAILED"));
        assertThat(failingContext.logs())
                .noneMatch(log -> log.contains("a@example.com")
                        || log.contains("bad-email")
                        || log.contains("A1")
                        || log.contains(testDbPassword));
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_QUALITY_CHECK_RUN'"
                + " AND resource_type = 'quality_check_run' AND resource_id = ?",
                failingRunId.toString())).isEqualTo(1L);

        // Missing rule: batch FAILED with errorCount, no result row can exist (FK).
        UUID missingRunId = track(UUID.randomUUID(), "gov.quality.rule.999999999");
        assertThatThrownBy(() -> taskHandler.execute(
                new QualityTestSupport.RecordingTaskContext(
                        missingRunId,
                        "gov.quality.rule.999999999",
                        Map.of("ruleId", 999999999L),
                        false,
                        false)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("quality check completed with errors");
        Map<String, Object> missingRow = runRow(missingRunId);
        assertThat(missingRow)
                .containsEntry("status", "FAILED")
                .containsEntry("rule_count", 1)
                .containsEntry("passed_count", 0)
                .containsEntry("failed_count", 0)
                .containsEntry("error_count", 1);
        assertThat(count("SELECT COUNT(*) FROM gov_quality_result WHERE run_id = ?", missingRunId))
                .isZero();

        // Disabled rule: ERROR result, no fake pass.
        UUID disabledRunId = track(UUID.randomUUID(), "gov.quality.rule." + disabledRule);
        assertThatThrownBy(() -> taskHandler.execute(
                new QualityTestSupport.RecordingTaskContext(
                        disabledRunId,
                        "gov.quality.rule." + disabledRule,
                        Map.of("ruleId", disabledRule),
                        false,
                        false)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(runRow(disabledRunId)).containsEntry("status", "FAILED")
                .containsEntry("error_count", 1);
        Map<String, Object> disabledResult = resultRow(disabledRunId);
        assertThat(disabledResult)
                .containsEntry("status", "ERROR")
                .containsEntry("passed", false)
                .containsEntry("message", "rule is disabled: " + disabledRule);
        assertThat(disabledResult.get("metrics")).isNull();

        // Unsupported rule type: ERROR result, batch FAILED.
        UUID unsupportedRunId = track(UUID.randomUUID(), "gov.quality.rule." + unsupportedRule);
        assertThatThrownBy(() -> taskHandler.execute(
                new QualityTestSupport.RecordingTaskContext(
                        unsupportedRunId,
                        "gov.quality.rule." + unsupportedRule,
                        Map.of("ruleId", unsupportedRule),
                        false,
                        false)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(runRow(unsupportedRunId)).containsEntry("status", "FAILED")
                .containsEntry("error_count", 1);
        Map<String, Object> unsupportedResult = resultRow(unsupportedRunId);
        assertThat(unsupportedResult).containsEntry("status", "ERROR");
        assertThat(String.valueOf(unsupportedResult.get("message")))
                .contains("unsupported rule type: LENGTH");
        assertThat(unsupportedResult).containsEntry("passed", false);
        assertThat(unsupportedResult.get("metrics")).isNull();

        // Asset batch with a missing asset: batch FAILED with a clear message.
        UUID unknownAsset = UUID.randomUUID();
        UUID unknownAssetRunId = track(UUID.randomUUID(), "gov.quality.asset." + unknownAsset);
        assertThatThrownBy(() -> taskHandler.execute(
                new QualityTestSupport.RecordingTaskContext(
                        unknownAssetRunId,
                        "gov.quality.asset." + unknownAsset,
                        Map.of("assetId", unknownAsset.toString()),
                        false,
                        false)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("asset not found");
        Map<String, Object> unknownAssetRow = runRow(unknownAssetRunId);
        assertThat(unknownAssetRow)
                .containsEntry("status", "FAILED")
                .containsEntry("rule_count", 0)
                .containsEntry("error_count", 0)
                .containsEntry("message", "asset not found: " + unknownAsset)
                .containsEntry("asset_id", unknownAsset)
                .containsEntry("rule_ids", "[]");

        // Asset batch with no enabled rules: SUCCEEDED with zero rules.
        UUID emptyAsset = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO gov_asset (id, asset_type, code, name, enabled, active, created_at, updated_at)"
                        + " VALUES (?, 'PHYSICAL_TABLE', ?, '空规则资产', TRUE, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                emptyAsset,
                unique("empty-asset"));
        fixtureAssets.add(emptyAsset);
        UUID emptyRunId = track(UUID.randomUUID(), "gov.quality.asset." + emptyAsset);
        taskHandler.execute(new QualityTestSupport.RecordingTaskContext(
                emptyRunId,
                "gov.quality.asset." + emptyAsset,
                Map.of("assetId", emptyAsset.toString()),
                false,
                false));
        assertThat(runRow(emptyRunId))
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rule_count", 0)
                .containsEntry("message", "no enabled rules for asset " + emptyAsset);

        // ruleIds array: both rules are checked in one batch.
        String ruleSetTaskCode = "gov.quality.rules.direct-" + UUID.randomUUID().toString().substring(0, 8);
        UUID ruleSetRunId = track(UUID.randomUUID(), ruleSetTaskCode);
        Map<String, Object> ruleSetParams = new LinkedHashMap<>();
        ruleSetParams.put("ruleIds", List.of(validRule, failingRule));
        taskHandler.execute(new QualityTestSupport.RecordingTaskContext(
                ruleSetRunId, ruleSetTaskCode, ruleSetParams, false, false));
        Map<String, Object> ruleSetRow = runRow(ruleSetRunId);
        assertThat(ruleSetRow)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rule_count", 2)
                .containsEntry("passed_count", 1)
                .containsEntry("failed_count", 1)
                .containsEntry("error_count", 0)
                .containsEntry("rule_ids", "[" + validRule + "," + failingRule + "]");
        assertThat(count("SELECT COUNT(*) FROM gov_quality_result WHERE run_id = ?", ruleSetRunId))
                .isEqualTo(2L);

        // Cancellation and timeout write CANCELLED batches with no results.
        UUID cancelledRunId = track(UUID.randomUUID(), "gov.quality.rule." + validRule);
        QualityTestSupport.RecordingTaskContext cancelledContext = new QualityTestSupport.RecordingTaskContext(
                cancelledRunId,
                "gov.quality.rule." + validRule,
                Map.of("ruleId", validRule),
                true,
                false);
        assertThatThrownBy(() -> taskHandler.execute(cancelledContext))
                .isInstanceOf(TaskCancelledException.class);
        assertThat(runRow(cancelledRunId))
                .containsEntry("status", "CANCELLED")
                .containsEntry("rule_count", 1)
                .containsEntry("passed_count", 0)
                .containsEntry("failed_count", 0)
                .containsEntry("error_count", 0)
                .containsEntry("message", "quality check cancelled");
        assertThat(count("SELECT COUNT(*) FROM gov_quality_result WHERE run_id = ?", cancelledRunId))
                .isZero();
        assertThat(cancelledContext.logs()).noneMatch(log -> log.contains(testDbPassword));

        UUID timedOutRunId = track(UUID.randomUUID(), "gov.quality.rule." + validRule);
        assertThatThrownBy(() -> taskHandler.execute(
                new QualityTestSupport.RecordingTaskContext(
                        timedOutRunId,
                        "gov.quality.rule." + validRule,
                        Map.of("ruleId", validRule),
                        false,
                        true)))
                .isInstanceOf(TaskTimeoutException.class);
        assertThat(runRow(timedOutRunId))
                .containsEntry("status", "CANCELLED")
                .containsEntry("message", "quality check timed out");

        // Invalid params fail before any batch row is written.
        UUID invalidRunId = UUID.randomUUID();
        assertThatThrownBy(() -> taskHandler.execute(
                new QualityTestSupport.RecordingTaskContext(
                        invalidRunId,
                        "gov.quality.invalid",
                        Map.of(),
                        false,
                        false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("params must contain");
        assertThat(count("SELECT COUNT(*) FROM gov_quality_check_run WHERE run_id = ?", invalidRunId))
                .isZero();

        // No quality result or audit detail leaks checked values or credentials.
        List<String> resultTexts = jdbcTemplate.queryForList(
                "SELECT COALESCE(metrics, '') || ' ' || COALESCE(message, '') FROM gov_quality_result",
                String.class);
        for (String text : resultTexts) {
            assertThat(text)
                    .doesNotContain("a@example.com")
                    .doesNotContain("bad-email")
                    .doesNotContain("A1")
                    .doesNotContain(testDbPassword);
        }
        List<String> auditDetails = jdbcTemplate.queryForList(
                "SELECT COALESCE(detail, '') FROM audit_log WHERE action = 'GOV_QUALITY_CHECK_RUN'",
                String.class);
        for (String detail : auditDetails) {
            assertThat(detail)
                    .doesNotContain("a@example.com")
                    .doesNotContain("bad-email")
                    .doesNotContain(testDbPassword);
        }
    }

    private long createRule(String columnName, String name, String ruleType, Object params) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                QualityTestSupport.ruleBody(assetId, columns.get(columnName), name, ruleType, params),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = idOf(created);
        ruleIds.add(id);
        return id;
    }

    private UUID track(UUID runId, String taskCode) {
        runIds.add(runId);
        taskCodes.add(taskCode);
        return runId;
    }

    private Map<String, Object> runRow(UUID runId) {
        return jdbcTemplate.queryForMap(
                "SELECT status, asset_id, rule_ids, rule_count, passed_count, failed_count,"
                        + " error_count, message, created_by FROM gov_quality_check_run"
                        + " WHERE run_id = ?",
                runId);
    }

    private Map<String, Object> resultRow(UUID runId) {
        return jdbcTemplate.queryForMap(
                "SELECT status, passed, metrics, message FROM gov_quality_result WHERE run_id = ?",
                runId);
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }
}
