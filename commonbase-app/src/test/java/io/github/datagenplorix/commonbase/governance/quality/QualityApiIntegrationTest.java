package io.github.datagenplorix.commonbase.governance.quality;

import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAudit;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.count;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.delete;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertColumn;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertPhysicalAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.items;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.total;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.model.GovernanceIntegrationTest;
import io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport;

/**
 * Phase 4B quality rules: CRUD, rule-type/column/params/severity validation,
 * read-only result queries with pagination and filters.
 */
@GovernanceIntegrationTest
class QualityApiIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String adminToken;
    private UUID asset;
    private UUID column1;
    private UUID column2;
    private UUID otherAsset;
    private UUID otherColumn;
    private final List<Long> ruleIds = new ArrayList<>();
    private final List<UUID> fixtureAssets = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        asset = insertPhysicalAsset(jdbcTemplate, unique("phys-quality"), "quality_target");
        fixtureAssets.add(asset);
        column1 = insertColumn(jdbcTemplate, asset, "id", "id", 1);
        column2 = insertColumn(jdbcTemplate, asset, "email", "email", 2);
        otherAsset = insertPhysicalAsset(jdbcTemplate, unique("phys-other"), "quality_other");
        fixtureAssets.add(otherAsset);
        otherColumn = insertColumn(jdbcTemplate, otherAsset, "id", "id", 1);
    }

    @AfterEach
    void cleanup() {
        for (Long ruleId : ruleIds) {
            jdbcTemplate.update("DELETE FROM gov_quality_rule WHERE id = ?", ruleId);
            cleanupAudit(jdbcTemplate, "quality_rule", String.valueOf(ruleId));
        }
        for (UUID fixture : fixtureAssets) {
            cleanupAsset(jdbcTemplate, fixture);
        }
    }

    @Test
    void ruleCrudAndTypeSpecificValidation() {
        Map<String, Object> rowCountBody = new LinkedHashMap<>();
        rowCountBody.put("assetId", asset);
        rowCountBody.put("columnId", null);
        rowCountBody.put("name", "行数检查");
        rowCountBody.put("ruleType", "ROW_COUNT");
        rowCountBody.put("params", Map.of("minRows", 1));
        rowCountBody.put("severity", "WARN");
        rowCountBody.put("enabled", true);
        rowCountBody.put("description", "检查行数");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/quality/rules", rowCountBody, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long rowCountRuleId = idOf(created);
        ruleIds.add(rowCountRuleId);
        assertThat(created.getBody())
                .containsEntry("assetId", asset.toString())
                .containsEntry("columnId", null)
                .containsEntry("name", "行数检查")
                .containsEntry("ruleType", "ROW_COUNT")
                .containsEntry("params", Map.of("minRows", 1))
                .containsEntry("severity", "WARN")
                .containsEntry("enabled", true)
                .containsEntry("description", "检查行数");
        assertThat(created.getBody().get("createdAt")).isNotNull();
        assertThat(created.getBody().get("updatedAt")).isNotNull();

        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/quality/rules/" + rowCountRuleId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody())
                .containsEntry("id", ((Number) rowCountRuleId).intValue())
                .containsEntry("ruleType", "ROW_COUNT")
                .containsEntry("params", Map.of("minRows", 1));

        Map<String, Object> update = new LinkedHashMap<>();
        update.put("name", "行数检查2");
        update.put("ruleType", "ROW_COUNT");
        update.put("params", Map.of("minRows", 10, "maxRows", 100));
        update.put("severity", "ERROR");
        update.put("enabled", false);
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/governance/quality/rules/" + rowCountRuleId,
                update,
                adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("assetId", asset.toString())
                .containsEntry("columnId", null)
                .containsEntry("name", "行数检查2")
                .containsEntry("ruleType", "ROW_COUNT")
                .containsEntry("params", Map.of("minRows", 10, "maxRows", 100))
                .containsEntry("severity", "ERROR")
                .containsEntry("enabled", false)
                .containsEntry("description", "检查行数");

        Map<String, Object> notNullBody = ruleBody(asset, column1, "非空", "NOT_NULL", Map.of());
        ResponseEntity<Map<String, Object>> notNull = post(
                restTemplate, "/api/v1/governance/quality/rules", notNullBody, adminToken);
        assertThat(notNull.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long notNullRuleId = idOf(notNull);
        ruleIds.add(notNullRuleId);
        assertThat(notNull.getBody())
                .containsEntry("assetId", asset.toString())
                .containsEntry("columnId", column1.toString())
                .containsEntry("severity", "ERROR")
                .containsEntry("enabled", true);

        // A JSON object encoded as a string is accepted as well.
        Map<String, Object> uniqueBody = ruleBody(asset, column1, "唯一", "UNIQUE", null);
        uniqueBody.put("params", "{\"distinct\":true}");
        ResponseEntity<Map<String, Object>> uniqueRule = post(
                restTemplate, "/api/v1/governance/quality/rules", uniqueBody, adminToken);
        assertThat(uniqueRule.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long uniqueRuleId = idOf(uniqueRule);
        ruleIds.add(uniqueRuleId);
        assertThat(uniqueRule.getBody())
                .containsEntry("params", Map.of("distinct", true));

        // ROW_COUNT is table-level: a columnId is rejected.
        Map<String, Object> rowCountWithColumn = ruleBody(asset, column1, "错", "ROW_COUNT", Map.of());
        assertThat(post(restTemplate, "/api/v1/governance/quality/rules", rowCountWithColumn, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        // Other types require a column of the same asset.
        assertThat(post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                ruleBody(asset, null, "缺列", "NOT_NULL", Map.of()),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                ruleBody(asset, otherColumn, "跨资产列", "NOT_NULL", Map.of()),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                ruleBody(asset, UUID.randomUUID(), "未知列", "NOT_NULL", Map.of()),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                ruleBody(UUID.randomUUID(), column1, "未知资产", "NOT_NULL", Map.of()),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                ruleBody(asset, column1, "未知类型", "LENGTH", Map.of()),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> badSeverity = ruleBody(asset, column1, "严重级别", "NOT_NULL", Map.of());
        badSeverity.put("severity", "FATAL");
        assertThat(post(restTemplate, "/api/v1/governance/quality/rules", badSeverity, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> noName = ruleBody(asset, column1, null, "NOT_NULL", Map.of());
        assertThat(post(restTemplate, "/api/v1/governance/quality/rules", noName, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                ruleBody(asset, column1, "数组参数", "NOT_NULL", List.of("a")),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                ruleBody(asset, column1, "损坏参数", "NOT_NULL", "not-json"),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // List filters and pagination.
        ResponseEntity<Map<String, Object>> byAsset = get(
                restTemplate, "/api/v1/governance/quality/rules?assetId=" + asset, adminToken);
        assertThat(byAsset.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(byAsset)).isEqualTo(3L);
        assertThat(items(byAsset)).hasSize(3);
        assertThat(total(get(
                restTemplate,
                "/api/v1/governance/quality/rules?assetId=" + asset + "&ruleType=NOT_NULL",
                adminToken))).isEqualTo(1L);
        assertThat(total(get(
                restTemplate,
                "/api/v1/governance/quality/rules?assetId=" + asset + "&columnId=" + column1,
                adminToken))).isEqualTo(2L);
        assertThat(total(get(
                restTemplate,
                "/api/v1/governance/quality/rules?assetId=" + asset + "&enabled=false",
                adminToken))).isEqualTo(1L);
        ResponseEntity<Map<String, Object>> paged = get(
                restTemplate,
                "/api/v1/governance/quality/rules?assetId=" + asset + "&page=1&size=2",
                adminToken);
        assertThat(total(paged)).isEqualTo(3L);
        assertThat(items(paged)).hasSize(2);
        assertThat(paged.getBody()).containsEntry("page", 1).containsEntry("size", 2);
        assertThat(get(
                restTemplate,
                "/api/v1/governance/quality/rules?ruleType=LENGTH",
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(
                restTemplate,
                "/api/v1/governance/quality/rules?page=0",
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(
                restTemplate,
                "/api/v1/governance/quality/rules?size=201",
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Unknown rules and malformed ids.
        ResponseEntity<Map<String, Object>> missing = get(
                restTemplate, "/api/v1/governance/quality/rules/999999999", adminToken);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody()).containsKeys("error", "message");
        assertThat(get(restTemplate, "/api/v1/governance/quality/rules/abc", adminToken).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        // Delete (results cascade) and repeated delete.
        assertThat(delete(
                restTemplate,
                "/api/v1/governance/quality/rules/" + notNullRuleId,
                adminToken).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(get(
                restTemplate,
                "/api/v1/governance/quality/rules/" + notNullRuleId,
                adminToken).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(delete(
                restTemplate,
                "/api/v1/governance/quality/rules/" + notNullRuleId,
                adminToken).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void resultsAreReadOnlyPaginatedAndFiltered() {
        Map<String, Object> body = ruleBody(asset, column1, "非空", "NOT_NULL", Map.of());
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/quality/rules", body, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long ruleId = idOf(created);
        ruleIds.add(ruleId);

        UUID run1 = UUID.randomUUID();
        UUID run2 = UUID.randomUUID();
        UUID run3 = UUID.randomUUID();
        insertResult(ruleId, run1, "PASSED", true, "{\"invalidCount\":0}", null, 3);
        insertResult(ruleId, run2, "FAILED", false, "{\"invalidCount\":3}", "3 rows are null", 2);
        insertResult(ruleId, run3, "ERROR", false, null, "query failed", 1);

        ResponseEntity<Map<String, Object>> firstPage = get(
                restTemplate,
                "/api/v1/governance/quality/results?ruleId=" + ruleId + "&page=1&size=2",
                adminToken);
        assertThat(firstPage.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(firstPage)).isEqualTo(3L);
        assertThat(firstPage.getBody()).containsEntry("page", 1).containsEntry("size", 2);
        List<Map<String, Object>> firstItems = items(firstPage);
        assertThat(firstItems).hasSize(2);
        assertThat(firstItems.get(0))
                .containsEntry("ruleId", ((Number) ruleId).intValue())
                .containsEntry("runId", run3.toString())
                .containsEntry("status", "ERROR")
                .containsEntry("passed", false)
                .containsEntry("metrics", null)
                .containsEntry("message", "query failed");
        assertThat(firstItems.get(0).get("checkedAt")).isNotNull();
        assertThat(firstItems.get(1))
                .containsEntry("runId", run2.toString())
                .containsEntry("status", "FAILED")
                .containsEntry("passed", false)
                .containsEntry("metrics", Map.of("invalidCount", 3))
                .containsEntry("message", "3 rows are null");

        ResponseEntity<Map<String, Object>> secondPage = get(
                restTemplate,
                "/api/v1/governance/quality/results?ruleId=" + ruleId + "&page=2&size=2",
                adminToken);
        List<Map<String, Object>> secondItems = items(secondPage);
        assertThat(secondItems).hasSize(1);
        assertThat(secondItems.get(0))
                .containsEntry("runId", run1.toString())
                .containsEntry("status", "PASSED")
                .containsEntry("passed", true)
                .containsEntry("metrics", Map.of("invalidCount", 0));

        ResponseEntity<Map<String, Object>> failedOnly = get(
                restTemplate,
                "/api/v1/governance/quality/results?ruleId=" + ruleId + "&status=failed",
                adminToken);
        assertThat(total(failedOnly)).isEqualTo(1L);
        assertThat(items(failedOnly).get(0)).containsEntry("runId", run2.toString());
        assertThat(total(get(
                restTemplate,
                "/api/v1/governance/quality/results?ruleId=" + ruleId + "&status=PASSED",
                adminToken))).isEqualTo(1L);
        assertThat(get(
                restTemplate,
                "/api/v1/governance/quality/results?status=UNKNOWN",
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(total(get(
                restTemplate,
                "/api/v1/governance/quality/results?ruleId=999999999",
                adminToken))).isZero();
        assertThat(get(
                restTemplate,
                "/api/v1/governance/quality/results?page=0",
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Results are read-only for Phase 4B: no write mapping is exposed.
        ResponseEntity<String> postResult = restTemplate.exchange(
                "/api/v1/governance/quality/results",
                org.springframework.http.HttpMethod.POST,
                GovernanceTestSupport.jsonEntity(Map.of("ruleId", ruleId), adminToken),
                String.class);
        assertThat(postResult.getStatusCode().is4xxClientError()).isTrue();
        assertThat(count(jdbcTemplate, "SELECT COUNT(*) FROM gov_quality_result WHERE rule_id = ?", ruleId))
                .isEqualTo(3L);

        // Deleting the rule cascades to its results.
        assertThat(delete(
                restTemplate, "/api/v1/governance/quality/rules/" + ruleId, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(count(jdbcTemplate, "SELECT COUNT(*) FROM gov_quality_result WHERE rule_id = ?", ruleId))
                .isZero();
        assertThat(total(get(
                restTemplate,
                "/api/v1/governance/quality/results?ruleId=" + ruleId,
                adminToken))).isZero();
    }

    private void insertResult(
            long ruleId,
            UUID runId,
            String status,
            boolean passed,
            String metrics,
            String message,
            int hoursAgo) {
        jdbcTemplate.update(
                "INSERT INTO gov_quality_result (rule_id, run_id, status, passed, metrics, message,"
                        + " checked_at, created_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP - (? * INTERVAL '1 hour'),"
                        + " CURRENT_TIMESTAMP)",
                ruleId,
                runId,
                status,
                passed,
                metrics,
                message,
                hoursAgo);
    }

    private static Map<String, Object> ruleBody(
            UUID assetId, UUID columnId, String name, String ruleType, Object params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assetId", assetId);
        body.put("columnId", columnId);
        body.put("name", name);
        body.put("ruleType", ruleType);
        body.put("params", params);
        body.put("severity", "ERROR");
        body.put("enabled", true);
        body.put("description", "desc");
        return body;
    }
}
