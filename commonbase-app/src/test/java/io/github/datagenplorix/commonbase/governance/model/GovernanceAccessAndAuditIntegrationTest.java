package io.github.datagenplorix.commonbase.governance.model;

import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.ADMIN_USERNAME;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAudit;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAuditForActor;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.count;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.delete;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertColumn;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertPhysicalAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.unique;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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

/**
 * Phase 4B access control (401/403 by permission code) and audit trail for
 * models, fields, manual lineage edges and quality rules.
 */
@GovernanceIntegrationTest
class GovernanceAccessAndAuditIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String adminToken;
    private final List<UUID> modelIds = new ArrayList<>();
    private final List<UUID> fixtureAssets = new ArrayList<>();
    private final List<Long> ruleIds = new ArrayList<>();
    private final List<Long> manualEdgeIds = new ArrayList<>();
    private final List<Long> roleIds = new ArrayList<>();
    private final List<Long> userIds = new ArrayList<>();
    private final List<String> usernames = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @AfterEach
    void cleanup() {
        for (UUID modelId : modelIds) {
            cleanupAsset(jdbcTemplate, modelId);
            cleanupAudit(jdbcTemplate, "model", modelId.toString());
        }
        for (Long ruleId : ruleIds) {
            jdbcTemplate.update("DELETE FROM gov_quality_rule WHERE id = ?", ruleId);
            cleanupAudit(jdbcTemplate, "quality_rule", String.valueOf(ruleId));
        }
        for (Long edgeId : manualEdgeIds) {
            jdbcTemplate.update("DELETE FROM gov_lineage_edge WHERE id = ?", edgeId);
            cleanupAudit(jdbcTemplate, "lineage_edge", String.valueOf(edgeId));
        }
        for (UUID fixture : fixtureAssets) {
            cleanupAsset(jdbcTemplate, fixture);
        }
        for (String username : usernames) {
            cleanupAuditForActor(jdbcTemplate, username);
        }
        for (Long userId : userIds) {
            jdbcTemplate.update(
                    "DELETE FROM audit_log WHERE resource_type = 'user' AND resource_id = ?",
                    String.valueOf(userId));
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        for (Long roleId : roleIds) {
            jdbcTemplate.update(
                    "DELETE FROM audit_log WHERE resource_type = 'role' AND resource_id = ?",
                    String.valueOf(roleId));
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", roleId);
        }
    }

    @Test
    void unauthenticatedRequestsReturn401() {
        for (String url : List.of(
                "/api/v1/governance/models",
                "/api/v1/governance/models/" + UUID.randomUUID(),
                "/api/v1/governance/lineage/assets/" + UUID.randomUUID(),
                "/api/v1/governance/lineage/columns/" + UUID.randomUUID(),
                "/api/v1/governance/quality/rules",
                "/api/v1/governance/quality/results")) {
            ResponseEntity<Map<String, Object>> response = get(restTemplate, url, null);
            assertThat(response.getStatusCode()).as("unauthenticated GET %s", url)
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(response.getBody()).containsEntry("error", "unauthorized");
        }
        assertThat(post(
                restTemplate,
                "/api/v1/governance/models",
                modelPayload(unique("no-auth"), "x", "LOGICAL_MODEL"),
                null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/lineage/edges",
                Map.of(
                        "sourceType", "ASSET",
                        "sourceId", UUID.randomUUID(),
                        "targetType", "ASSET",
                        "targetId", UUID.randomUUID()),
                null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                Map.of(
                        "assetId", UUID.randomUUID(),
                        "name", "x",
                        "ruleType", "ROW_COUNT"),
                null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void permissionsAreEnforcedByResourceCode() {
        long modelReadId = resourceId("governance:model:read");
        long roleId = createRole("GOV_MODEL_READ", List.of(modelReadId));
        String username = unique("gov-model-reader");
        String password = "reader-pass-123";
        createUser(username, password, List.of(roleId));
        String readerToken = loginAndGetToken(restTemplate, username, password);

        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/models",
                modelPayload(unique("orders_model"), "订单模型", "LOGICAL_MODEL"),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID modelId = uuidOf(created, "id");
        modelIds.add(modelId);

        // The read permission grants model reads only.
        assertThat(get(restTemplate, "/api/v1/governance/models", readerToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get(
                restTemplate, "/api/v1/governance/models/" + modelId, readerToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        assertThat(post(
                restTemplate,
                "/api/v1/governance/models",
                modelPayload(unique("denied_model"), "x", "LOGICAL_MODEL"),
                readerToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(put(
                restTemplate,
                "/api/v1/governance/models/" + modelId,
                Map.of("name", "changed"),
                readerToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(delete(
                restTemplate, "/api/v1/governance/models/" + modelId, readerToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/models/" + modelId + "/fields",
                Map.of("name", "field_x"),
                readerToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + modelId,
                readerToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/lineage/edges",
                Map.of(
                        "sourceType", "ASSET",
                        "sourceId", modelId,
                        "targetType", "ASSET",
                        "targetId", modelId),
                readerToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get(restTemplate, "/api/v1/governance/quality/rules", readerToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get(restTemplate, "/api/v1/governance/quality/results", readerToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(
                restTemplate,
                "/api/v1/governance/quality/rules",
                Map.of(
                        "assetId", modelId,
                        "name", "x",
                        "ruleType", "ROW_COUNT"),
                readerToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // A user without any governance permission is denied even for reads.
        long noPermissionRole = createRole("GOV_NONE", List.of());
        String noPermissionUser = unique("gov-noperm");
        String noPermissionPassword = "noperm-pass-123";
        createUser(noPermissionUser, noPermissionPassword, List.of(noPermissionRole));
        String noPermissionToken = loginAndGetToken(
                restTemplate, noPermissionUser, noPermissionPassword);
        for (String url : List.of(
                "/api/v1/governance/models",
                "/api/v1/governance/models/" + modelId,
                "/api/v1/governance/lineage/assets/" + modelId,
                "/api/v1/governance/quality/rules",
                "/api/v1/governance/quality/results")) {
            ResponseEntity<Map<String, Object>> denied = get(restTemplate, url, noPermissionToken);
            assertThat(denied.getStatusCode()).as("GET %s without permission", url)
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(denied.getBody()).containsEntry("error", "forbidden");
        }
    }

    @Test
    void auditsModelFieldLineageAndQualityRuleMutations() {
        UUID physicalAsset = insertPhysicalAsset(jdbcTemplate, unique("phys-audit"), "orders");
        fixtureAssets.add(physicalAsset);
        UUID sourceColumn = insertColumn(jdbcTemplate, physicalAsset, "id", "id", 1);

        Map<String, Object> createBody = modelPayload(unique("audit_model"), "审计模型", "LOGICAL_MODEL");
        createBody.put("fields", List.of(Map.of(
                "name", "order_id",
                "dataType", "BIGINT",
                "sourceColumnIds", List.of(sourceColumn))));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", createBody, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID modelId = uuidOf(created, "id");
        modelIds.add(modelId);
        UUID firstFieldId = fieldIdByName(modelId, "order_id");
        assertAudited("GOV_MODEL_CREATE", "model", modelId.toString());

        Map<String, Object> update = new LinkedHashMap<>();
        update.put("description", "更新后的描述");
        assertThat(put(
                restTemplate,
                "/api/v1/governance/models/" + modelId,
                update,
                adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertAudited("GOV_MODEL_UPDATE", "model", modelId.toString());

        ResponseEntity<Map<String, Object>> fieldCreated = post(
                restTemplate,
                "/api/v1/governance/models/" + modelId + "/fields",
                Map.of("name", "amount", "dataType", "DECIMAL(18,2)"),
                adminToken);
        assertThat(fieldCreated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID secondFieldId = UUID.fromString((String) fieldCreated.getBody().get("id"));
        assertAudited("GOV_MODEL_FIELD_CREATE", "model", modelId.toString());

        assertThat(put(
                restTemplate,
                "/api/v1/governance/models/" + modelId + "/fields/" + secondFieldId,
                Map.of("description", "金额"),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertAudited("GOV_MODEL_FIELD_UPDATE", "model", modelId.toString());

        Map<String, Object> edgeBody = new LinkedHashMap<>();
        edgeBody.put("sourceType", "ASSET");
        edgeBody.put("sourceId", physicalAsset);
        edgeBody.put("targetType", "ASSET");
        edgeBody.put("targetId", modelId);
        ResponseEntity<Map<String, Object>> edge = post(
                restTemplate, "/api/v1/governance/lineage/edges", edgeBody, adminToken);
        assertThat(edge.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long edgeId = idOf(edge);
        manualEdgeIds.add(edgeId);
        assertAudited("GOV_LINEAGE_MANUAL_ADD", "lineage_edge", String.valueOf(edgeId));

        assertThat(delete(
                restTemplate, "/api/v1/governance/lineage/edges/" + edgeId, adminToken).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertAudited("GOV_LINEAGE_MANUAL_DELETE", "lineage_edge", String.valueOf(edgeId));

        Map<String, Object> ruleBody = new LinkedHashMap<>();
        ruleBody.put("assetId", modelId);
        ruleBody.put("name", "行数检查");
        ruleBody.put("ruleType", "ROW_COUNT");
        ruleBody.put("params", Map.of("minRows", 1));
        ResponseEntity<Map<String, Object>> rule = post(
                restTemplate, "/api/v1/governance/quality/rules", ruleBody, adminToken);
        assertThat(rule.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long ruleId = idOf(rule);
        ruleIds.add(ruleId);
        assertAudited("GOV_QUALITY_RULE_CREATE", "quality_rule", String.valueOf(ruleId));

        assertThat(put(
                restTemplate,
                "/api/v1/governance/quality/rules/" + ruleId,
                Map.of("name", "行数检查2"),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertAudited("GOV_QUALITY_RULE_UPDATE", "quality_rule", String.valueOf(ruleId));

        assertThat(delete(
                restTemplate,
                "/api/v1/governance/models/" + modelId + "/fields/" + firstFieldId,
                adminToken).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertAudited("GOV_MODEL_FIELD_DELETE", "model", modelId.toString());

        assertThat(delete(
                restTemplate, "/api/v1/governance/quality/rules/" + ruleId, adminToken).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertAudited("GOV_QUALITY_RULE_DELETE", "quality_rule", String.valueOf(ruleId));

        assertThat(delete(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertAudited("GOV_MODEL_DELETE", "model", modelId.toString());
    }

    private void assertAudited(String action, String resourceType, String resourceId) {
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM audit_log WHERE action = ? AND resource_type = ? AND resource_id = ?"
                        + " AND actor = ? AND result = 'success'",
                action,
                resourceType,
                resourceId,
                ADMIN_USERNAME))
                .as("audit row for %s %s %s", action, resourceType, resourceId)
                .isEqualTo(1L);
    }

    private UUID fieldIdByName(UUID modelId, String name) {
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) detail.getBody().get("fields");
        return fields.stream()
                .filter(field -> name.equals(field.get("name")))
                .map(field -> UUID.fromString((String) field.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("field not found: " + name));
    }

    private long resourceId(String code) {
        Long id = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_resource WHERE code = ?", Long.class, code);
        assertThat(id).as("resource %s", code).isNotNull();
        return id;
    }

    private long createRole(String prefix, List<Long> resourceIds) {
        String roleCode = unique(prefix).replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> roleResponse = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "Governance " + roleCode, "enabled", true),
                adminToken);
        assertThat(roleResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long roleId = idOf(roleResponse);
        roleIds.add(roleId);
        if (!resourceIds.isEmpty()) {
            ResponseEntity<Map<String, Object>> assigned = put(
                    restTemplate,
                    "/api/v1/system/roles/" + roleId + "/resources",
                    Map.of("resourceIds", resourceIds),
                    adminToken);
            assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        return roleId;
    }

    private void createUser(String username, String password, List<Long> roleIds) {
        ResponseEntity<Map<String, Object>> userResponse = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of(
                        "username", username,
                        "password", password,
                        "displayName", "Governance Test User",
                        "enabled", true,
                        "roleIds", roleIds),
                adminToken);
        assertThat(userResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        userIds.add(idOf(userResponse));
        usernames.add(username);
    }

    private static Map<String, Object> modelPayload(String code, String name, String assetType) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", name);
        body.put("assetType", assetType);
        body.put("enabled", true);
        return body;
    }
}
