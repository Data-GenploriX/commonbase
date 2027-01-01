package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.ADMIN_USERNAME;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.delete;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.get;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.idOf;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.items;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.post;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.put;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.resourceId;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@Phase2IntegrationTest
class RoleAndResourceIntegrationTest extends Phase2ApiTestBase {

    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @Test
    void roleCrudAndResourceAssignment() {
        String roleCode = unique("role").replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "Analyst", "enabled", true),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> createdBody = created.getBody();
        assertThat(createdBody).containsEntry("code", roleCode);
        assertThat(createdBody).containsEntry("name", "Analyst");
        assertThat(createdBody).containsEntry("enabled", true);
        assertThat((List<?>) createdBody.get("resourceIds")).isEmpty();
        assertThat(createdBody.get("createdAt")).isNotNull();
        assertThat(createdBody.get("updatedAt")).isNotNull();
        long roleId = idOf(created);

        ResponseEntity<Map<String, Object>> duplicate = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "Duplicate", "enabled", true),
                adminToken);
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicate.getBody()).containsEntry("error", "conflict");

        ResponseEntity<Map<String, Object>> list = get(restTemplate, "/api/v1/system/roles", adminToken);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> roles = items(list);
        assertThat(roles).anySatisfy(role ->
                assertThat(((Number) role.get("id")).longValue()).isEqualTo(roleId));
        assertThat(((Number) list.getBody().get("total")).longValue()).isEqualTo(roles.size());

        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/system/roles/" + roleId,
                Map.of("name", "Senior Analyst", "enabled", false),
                adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("name", "Senior Analyst");
        assertThat(updated.getBody()).containsEntry("enabled", false);
        put(restTemplate, "/api/v1/system/roles/" + roleId,
                Map.of("name", "Senior Analyst", "enabled", true), adminToken);

        long userReadId = resourceId(restTemplate, adminToken, "system:user:read");
        long auditReadId = resourceId(restTemplate, adminToken, "system:audit:read");
        ResponseEntity<Map<String, Object>> assigned = put(
                restTemplate,
                "/api/v1/system/roles/" + roleId + "/resources",
                Map.of("resourceIds", List.of(userReadId, auditReadId, userReadId)),
                adminToken);
        assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);
        @SuppressWarnings("unchecked")
        List<Number> assignedIds = (List<Number>) assigned.getBody().get("resourceIds");
        assertThat(assignedIds.stream().map(Number::longValue).toList())
                .containsExactlyInAnyOrder(userReadId, auditReadId);

        ResponseEntity<Map<String, Object>> unknownResource = put(
                restTemplate,
                "/api/v1/system/roles/" + roleId + "/resources",
                Map.of("resourceIds", List.of(999_999_999L)),
                adminToken);
        assertThat(unknownResource.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(unknownResource.getBody()).containsEntry("error", "bad_request");

        ResponseEntity<Map<String, Object>> updateMissing = put(
                restTemplate,
                "/api/v1/system/roles/999999999",
                Map.of("name", "Ghost", "enabled", true),
                adminToken);
        assertThat(updateMissing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(updateMissing.getBody()).containsEntry("error", "not_found");

        ResponseEntity<Map<String, Object>> assignMissing = put(
                restTemplate,
                "/api/v1/system/roles/999999999/resources",
                Map.of("resourceIds", List.of()),
                adminToken);
        assertThat(assignMissing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<Map<String, Object>> cleared = put(
                restTemplate,
                "/api/v1/system/roles/" + roleId + "/resources",
                Map.of("resourceIds", List.of()),
                adminToken);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((List<?>) cleared.getBody().get("resourceIds")).isEmpty();

        ResponseEntity<Map<String, Object>> blank = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", " ", "name", "X"),
                adminToken);
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(blank.getBody()).containsEntry("error", "bad_request");
    }

    @Test
    @SuppressWarnings("unchecked")
    void resourceTreeCreateUpdateDeleteAndConflicts() {
        ResponseEntity<Map<String, Object>> treeResponse = get(
                restTemplate, "/api/v1/system/resources/tree", adminToken);
        assertThat(treeResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> tree = items(treeResponse);
        assertThat(tree).anySatisfy(node -> assertThat(node).containsEntry("code", "menu:dashboard"));
        Map<String, Object> system = tree.stream()
                .filter(node -> "menu:system".equals(node.get("code")))
                .findFirst()
                .orElseThrow();
        List<Map<String, Object>> systemChildren = (List<Map<String, Object>>) system.get("children");
        assertThat(systemChildren).anySatisfy(child ->
                assertThat(child).containsEntry("code", "menu:system:users"));
        Map<String, Object> orgTrees = systemChildren.stream()
                .filter(child -> "menu:system:org-trees".equals(child.get("code")))
                .findFirst()
                .orElseThrow();
        assertThat(orgTrees).containsEntry("path", "/system/org-trees");
        assertThat(orgTrees).containsEntry("enabled", true);

        String parentCode = unique("menu:test");
        String childCode = parentCode + ":child";
        Map<String, Object> parentRequest = new HashMap<>();
        parentRequest.put("parentId", null);
        parentRequest.put("code", parentCode);
        parentRequest.put("name", "Test Menu");
        parentRequest.put("type", "MENU");
        parentRequest.put("path", "/test-menu");
        parentRequest.put("method", null);
        parentRequest.put("sortOrder", 7);
        parentRequest.put("enabled", true);

        ResponseEntity<Map<String, Object>> parentResponse = post(
                restTemplate, "/api/v1/system/resources", parentRequest, adminToken);
        assertThat(parentResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> parentBody = parentResponse.getBody();
        assertThat(parentBody).containsEntry("code", parentCode);
        assertThat(parentBody).containsEntry("type", "MENU");
        assertThat(parentBody).containsEntry("path", "/test-menu");
        assertThat(parentBody).containsEntry("sortOrder", 7);
        assertThat((List<?>) parentBody.get("children")).isEmpty();
        long parentId = idOf(parentResponse);

        Map<String, Object> childRequest = new HashMap<>();
        childRequest.put("parentId", parentId);
        childRequest.put("code", childCode);
        childRequest.put("name", "Child Button");
        childRequest.put("type", "BUTTON");
        childRequest.put("path", null);
        childRequest.put("method", null);
        childRequest.put("sortOrder", 1);
        childRequest.put("enabled", true);
        ResponseEntity<Map<String, Object>> childResponse = post(
                restTemplate, "/api/v1/system/resources", childRequest, adminToken);
        assertThat(childResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(((Number) childResponse.getBody().get("parentId")).longValue()).isEqualTo(parentId);
        assertThat(childResponse.getBody()).containsEntry("type", "BUTTON");
        long childId = idOf(childResponse);

        ResponseEntity<Map<String, Object>> duplicate = post(
                restTemplate, "/api/v1/system/resources", parentRequest, adminToken);
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicate.getBody()).containsEntry("error", "conflict");

        Map<String, Object> invalidType = new HashMap<>(parentRequest);
        invalidType.put("code", unique("menu:bad-type"));
        invalidType.put("type", "INVALID");
        ResponseEntity<Map<String, Object>> invalidTypeResponse = post(
                restTemplate, "/api/v1/system/resources", invalidType, adminToken);
        assertThat(invalidTypeResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(invalidTypeResponse.getBody()).containsEntry("error", "bad_request");

        Map<String, Object> missingParent = new HashMap<>(parentRequest);
        missingParent.put("code", unique("menu:bad-parent"));
        missingParent.put("parentId", 999_999_999L);
        ResponseEntity<Map<String, Object>> missingParentResponse = post(
                restTemplate, "/api/v1/system/resources", missingParent, adminToken);
        assertThat(missingParentResponse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<Map<String, Object>> treeAfter = get(
                restTemplate, "/api/v1/system/resources/tree", adminToken);
        List<Map<String, Object>> treeAfterItems = items(treeAfter);
        Map<String, Object> parentNode = treeAfterItems.stream()
                .filter(node -> parentCode.equals(node.get("code")))
                .findFirst()
                .orElseThrow();
        List<Map<String, Object>> parentChildren = (List<Map<String, Object>>) parentNode.get("children");
        assertThat(parentChildren).anySatisfy(child -> assertThat(child).containsEntry("code", childCode));

        Map<String, Object> childUpdate = new HashMap<>(childRequest);
        childUpdate.put("name", "Child Button Renamed");
        childUpdate.put("path", "/child");
        ResponseEntity<Map<String, Object>> childUpdated = put(
                restTemplate, "/api/v1/system/resources/" + childId, childUpdate, adminToken);
        assertThat(childUpdated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(childUpdated.getBody()).containsEntry("name", "Child Button Renamed");
        assertThat(childUpdated.getBody()).containsEntry("path", "/child");

        Map<String, Object> cycle = new HashMap<>(parentRequest);
        cycle.put("parentId", childId);
        ResponseEntity<Map<String, Object>> cycleResponse = put(
                restTemplate, "/api/v1/system/resources/" + parentId, cycle, adminToken);
        assertThat(cycleResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> selfParent = new HashMap<>(parentRequest);
        selfParent.put("parentId", parentId);
        ResponseEntity<Map<String, Object>> selfParentResponse = put(
                restTemplate, "/api/v1/system/resources/" + parentId, selfParent, adminToken);
        assertThat(selfParentResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<String> deleteParent = delete(
                restTemplate, "/api/v1/system/resources/" + parentId, adminToken);
        assertThat(deleteParent.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(deleteParent.getBody()).contains("\"error\":\"conflict\"");

        ResponseEntity<String> deleteChild = delete(
                restTemplate, "/api/v1/system/resources/" + childId, adminToken);
        assertThat(deleteChild.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<String> deleteParentOk = delete(
                restTemplate, "/api/v1/system/resources/" + parentId, adminToken);
        assertThat(deleteParentOk.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<String> deleteMissing = delete(
                restTemplate, "/api/v1/system/resources/" + parentId, adminToken);
        assertThat(deleteMissing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<Map<String, Object>> updateMissing = put(
                restTemplate, "/api/v1/system/resources/999999999", parentRequest, adminToken);
        assertThat(updateMissing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void roleAndResourceMutationsArePersistedInAuditLog() {
        String roleCode = unique("auditedrole").replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> role = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "Audited Role", "enabled", true),
                adminToken);
        assertThat(role.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long roleId = idOf(role);
        String roleIdText = String.valueOf(roleId);

        put(restTemplate, "/api/v1/system/roles/" + roleId,
                Map.of("name", "Audited Role Renamed", "enabled", true), adminToken);
        long auditReadId = resourceId(restTemplate, adminToken, "system:audit:read");
        put(restTemplate, "/api/v1/system/roles/" + roleId + "/resources",
                Map.of("resourceIds", List.of(auditReadId)), adminToken);

        String resourceCode = unique("audit:resource");
        Map<String, Object> resourceRequest = new HashMap<>();
        resourceRequest.put("parentId", null);
        resourceRequest.put("code", resourceCode);
        resourceRequest.put("name", "Audited Resource");
        resourceRequest.put("type", "API");
        resourceRequest.put("path", null);
        resourceRequest.put("method", "GET");
        resourceRequest.put("sortOrder", 0);
        resourceRequest.put("enabled", true);
        ResponseEntity<Map<String, Object>> resource = post(
                restTemplate, "/api/v1/system/resources", resourceRequest, adminToken);
        assertThat(resource.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long resourceId = idOf(resource);
        String resourceIdText = String.valueOf(resourceId);

        Map<String, Object> resourceUpdate = new HashMap<>(resourceRequest);
        resourceUpdate.put("name", "Audited Resource Renamed");
        put(restTemplate, "/api/v1/system/resources/" + resourceId, resourceUpdate, adminToken);
        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/system/resources/" + resourceId, adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        assertAuditEntry("ROLE_CREATE", "role", roleIdText, null);
        assertAuditEntry("ROLE_UPDATE", "role", roleIdText, null);
        assertAuditEntry("ROLE_ASSIGN_RESOURCE", "role", roleIdText, null);
        assertAuditEntry("RESOURCE_CREATE", "resource", resourceIdText, null);
        assertAuditEntry("RESOURCE_UPDATE", "resource", resourceIdText, null);
        assertAuditEntry("RESOURCE_DELETE", "resource", resourceIdText, null);
    }

    private void assertAuditEntry(String action, String resourceType, String resourceId, String detailPart) {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate,
                "/api/v1/system/audit-logs?actor=" + ADMIN_USERNAME + "&action=" + action + "&size=200",
                adminToken);
        List<Map<String, Object>> logs = items(response);
        assertThat(logs).anySatisfy(log -> {
            assertThat(log)
                    .containsEntry("actor", ADMIN_USERNAME)
                    .containsEntry("action", action)
                    .containsEntry("resourceType", resourceType)
                    .containsEntry("resourceId", resourceId)
                    .containsEntry("result", "success");
            if (detailPart != null) {
                assertThat(String.valueOf(log.get("detail"))).contains(detailPart);
            }
        });
    }
}
