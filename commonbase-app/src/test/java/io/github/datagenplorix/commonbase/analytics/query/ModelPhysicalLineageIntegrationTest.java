package io.github.datagenplorix.commonbase.analytics.query;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsIntegrationTestBase.RestrictedUser;

/**
 * Phase 7 hardening: analytics expands model/wide-table field lineage down to
 * PHYSICAL_TABLE/PHYSICAL_VIEW columns only.
 *
 * <ul>
 *   <li>legacy edges that point at another logical-model field are expanded
 *       recursively, so a physical column DENY still applies to a dataset based
 *       on the downstream model;</li>
 *   <li>a lineage cycle (or a field without any source) never reaches a
 *       physical column and therefore fails closed (409) instead of bypassing
 *       physical column policies.</li>
 * </ul>
 */
class ModelPhysicalLineageIntegrationTest extends ModelDatasetTestBase {

    @Test
    void legacyModelToModelLineageExpandsToPhysicalColumnsForPolicies() {
        ModelFixture upstream = createCustomerLogicalModel();
        ModelFixture downstream = createCustomerLogicalModel();
        UUID upstreamEmail = upstream.fieldIds().get("email");
        UUID downstreamEmail = downstream.fieldIds().get("email");
        // Simulate a legacy edge: downstream email <- upstream email (a model
        // field, no longer accepted through the API).
        replaceModelLineage(downstreamEmail, upstreamEmail);

        Map<String, UUID> fields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "legacy_lineage_ds",
                "历史血缘数据集",
                downstream.assetId(),
                List.of(
                        field("id", downstream.fieldIds().get("id")),
                        field("email", downstreamEmail)),
                fields);

        RestrictedUser user = createRestrictedUser("analytics:dataset:read", "analytics:dataset:query");
        saveUserPolicy(user, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);

        // The physical email column two model levels up still denies the query.
        ResponseEntity<Map<String, Object>> denied = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf("fields", List.of(fields.get("id"), fields.get("email"))),
                user.token());
        assertError(denied, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) denied.getBody().get("message")).contains(downstreamEmail.toString());

        // Detail hides the field as well; the unaffected id field stays visible.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId, user.token());
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<String> visible = new ArrayList<>();
        for (Object entry : listOf(detail.getBody(), "fields")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> field = (Map<String, Object>) entry;
            visible.add((String) field.get("name"));
        }
        assertThat(visible).containsExactly("id");

        ResponseEntity<Map<String, Object>> allowed = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(fields.get("id")),
                        "sort", List.of(mapOf("fieldId", fields.get("id"), "direction", "ASC"))),
                user.token());
        assertThat(allowed.getStatusCode()).as("allowed legacy query: %s", allowed.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(listOf(allowed.getBody(), "rows")).hasSize(5);
        List<Map<String, Object>> policyAudits =
                AnalyticsTestSupport.auditRows(jdbcTemplate, user.username(), "POLICY_DENY", "denied");
        assertThat(policyAudits).hasSize(1);
        assertThat((String) policyAudits.get(0).get("detail")).contains(downstreamEmail.toString());
    }

    @Test
    void cyclicOrMissingPhysicalLineageFailsClosed() {
        ModelFixture first = createCustomerLogicalModel();
        ModelFixture second = createCustomerLogicalModel();
        UUID firstEmail = first.fieldIds().get("email");
        UUID secondEmail = second.fieldIds().get("email");
        // first.email <- second.email and second.email <- first.email: a cycle
        // that never reaches a physical column.
        replaceModelLineage(firstEmail, secondEmail);
        replaceModelLineage(secondEmail, firstEmail);
        // The id field has no lineage at all.
        jdbcTemplate.update(
                "delete from gov_lineage_edge where target_type = 'COLUMN' and target_id = ?",
                first.fieldIds().get("id"));

        Map<String, UUID> fields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "no_physical_ds",
                "无物理来源数据集",
                first.assetId(),
                List.of(
                        field("id", first.fieldIds().get("id")),
                        field("email", firstEmail)),
                fields);
        RestrictedUser user = createRestrictedUser("analytics:dataset:read", "analytics:dataset:query");

        ResponseEntity<Map<String, Object>> missing = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf("fields", List.of(fields.get("id"))),
                user.token());
        assertError(missing, HttpStatus.CONFLICT, "conflict");
        assertThat((String) missing.getBody().get("message")).contains("physical source");

        ResponseEntity<Map<String, Object>> cyclic = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf("fields", List.of(fields.get("email"))),
                user.token());
        assertError(cyclic, HttpStatus.CONFLICT, "conflict");
        assertThat((String) cyclic.getBody().get("message")).contains("physical source");

        // Metadata/detail listing still works; only execution is fail-closed.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(detail.getBody(), "fields")).hasSize(2);
    }

    private void replaceModelLineage(UUID targetFieldId, UUID sourceFieldId) {
        jdbcTemplate.update(
                "delete from gov_lineage_edge where target_type = 'COLUMN' and target_id = ?"
                        + " and origin = 'MODEL_MAPPING'",
                targetFieldId);
        jdbcTemplate.update(
                "insert into gov_lineage_edge"
                        + " (source_type, source_id, target_type, target_id, origin, created_by, created_at)"
                        + " values ('COLUMN', ?, 'COLUMN', ?, 'MODEL_MAPPING', 'legacy-fixture', current_timestamp)",
                sourceFieldId,
                targetFieldId);
    }
}
