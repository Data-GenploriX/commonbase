package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.ADMIN_PASSWORD;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.ADMIN_USERNAME;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.get;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.idOf;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.items;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.jsonEntity;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.post;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.put;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.resourceId;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@Phase2IntegrationTest
class AdminProtectionIntegrationTest extends Phase2ApiTestBase {

    private String adminToken;

    @BeforeEach
    void loginAdmin() {
        adminToken = adminToken(restTemplate);
    }

    @Test
    void nonAdminCannotAssignRolesOrRoleResources() {
        Operator operator = createOperator();
        String targetUsername = unique("plain-target");
        ResponseEntity<Map<String, Object>> target = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", targetUsername, "password", "target-pass-1", "displayName", "Plain Target"),
                adminToken);
        assertThat(target.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long targetId = idOf(target);

        ResponseEntity<Map<String, Object>> assignRoles = put(
                restTemplate,
                "/api/v1/system/users/" + targetId + "/roles",
                Map.of("roleIds", List.of(operator.roleId())),
                operator.token());
        assertThat(assignRoles.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(assignRoles.getBody()).containsEntry("error", "forbidden");

        long dashboardId = resourceId(restTemplate, adminToken, "menu:dashboard");
        ResponseEntity<Map<String, Object>> assignResources = put(
                restTemplate,
                "/api/v1/system/roles/" + operator.roleId() + "/resources",
                Map.of("resourceIds", List.of(dashboardId)),
                operator.token());
        assertThat(assignResources.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(assignResources.getBody()).containsEntry("error", "forbidden");

        // A non-admin operator may still manage regular users and non-ADMIN roles.
        ResponseEntity<Map<String, Object>> updatedTarget = put(
                restTemplate,
                "/api/v1/system/users/" + targetId,
                Map.of("displayName", "Plain Target Renamed", "enabled", true),
                operator.token());
        assertThat(updatedTarget.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updatedTarget.getBody()).containsEntry("displayName", "Plain Target Renamed");

        ResponseEntity<Map<String, Object>> updatedRole = put(
                restTemplate,
                "/api/v1/system/roles/" + operator.roleId(),
                Map.of("name", "Operator Role Renamed", "enabled", true),
                operator.token());
        assertThat(updatedRole.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updatedRole.getBody()).containsEntry("name", "Operator Role Renamed");

        // Nobody may disable their own account, including non-admin operators.
        ResponseEntity<Map<String, Object>> selfDisable = put(
                restTemplate,
                "/api/v1/system/users/" + operator.userId(),
                Map.of("displayName", operator.displayName(), "enabled", false),
                operator.token());
        assertThat(selfDisable.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(selfDisable.getBody()).containsEntry("error", "bad_request");
    }

    @Test
    void nonAdminCannotGrantOrTouchAdmin() {
        Operator operator = createOperator();
        long adminRoleId = adminRoleId();
        long adminId = currentUserId(adminToken);

        ResponseEntity<Map<String, Object>> createWithAdmin = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", unique("escalate"), "password", "valid-pass-1", "displayName", "Escalation Attempt",
                        "roleIds", List.of(adminRoleId)),
                operator.token());
        assertThat(createWithAdmin.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(createWithAdmin.getBody()).containsEntry("error", "forbidden");

        ResponseEntity<Map<String, Object>> createAllowed = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", unique("allowed"), "password", "valid-pass-1", "displayName", "Allowed User"),
                operator.token());
        assertThat(createAllowed.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<Map<String, Object>> updateAdmin = put(
                restTemplate,
                "/api/v1/system/users/" + adminId,
                Map.of("displayName", "Hacked", "enabled", false),
                operator.token());
        assertThat(updateAdmin.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(updateAdmin.getBody()).containsEntry("error", "forbidden");

        ResponseEntity<String> resetAdmin = restTemplate.exchange(
                "/api/v1/system/users/" + adminId + "/reset-password",
                HttpMethod.POST,
                jsonEntity(Map.of("password", "hacked-pass-1"), operator.token()),
                String.class);
        assertThat(resetAdmin.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<Map<String, Object>> assignAdmin = put(
                restTemplate,
                "/api/v1/system/users/" + adminId + "/roles",
                Map.of("roleIds", List.of(operator.roleId())),
                operator.token());
        assertThat(assignAdmin.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<Map<String, Object>> updateAdminRole = put(
                restTemplate,
                "/api/v1/system/roles/" + adminRoleId,
                Map.of("name", "Hacked Admin Role", "enabled", false),
                operator.token());
        assertThat(updateAdminRole.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(updateAdminRole.getBody()).containsEntry("error", "forbidden");

        // The original administrator and the ADMIN role are untouched.
        Map<String, Object> adminRole = findRoleByCode("ADMIN");
        assertThat(adminRole).containsEntry("name", "系统管理员").containsEntry("enabled", true);

        String freshAdminToken = loginAndGetToken(restTemplate, ADMIN_USERNAME, ADMIN_PASSWORD);
        ResponseEntity<Map<String, Object>> me = get(restTemplate, "/api/v1/auth/me", freshAdminToken);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(me.getBody()).containsEntry("enabled", true);
        assertThat(me.getBody()).containsEntry("displayName", "Test Administrator");
        @SuppressWarnings("unchecked")
        List<String> roles = (List<String>) me.getBody().get("roles");
        assertThat(roles).contains("ADMIN");
    }

    @Test
    void adminRoleReportsAllEnabledResourcesAndCannotBeAssignedExplicitly() {
        long adminRoleId = adminRoleId();
        List<Long> expectedIds = enabledResourceIds();

        Map<String, Object> adminRole = findRoleByCode("ADMIN");
        @SuppressWarnings("unchecked")
        List<Number> resourceIds = (List<Number>) adminRole.get("resourceIds");
        List<Long> actualIds = resourceIds.stream().map(Number::longValue).sorted().toList();
        assertThat(actualIds).isEqualTo(expectedIds);
        assertThat(actualIds).contains(resourceId(restTemplate, adminToken, "system:user:read"));

        ResponseEntity<Map<String, Object>> assign = put(
                restTemplate,
                "/api/v1/system/roles/" + adminRoleId + "/resources",
                Map.of("resourceIds", List.of()),
                adminToken);
        assertThat(assign.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(assign.getBody()).containsEntry("error", "bad_request");
        assertThat(String.valueOf(assign.getBody().get("message"))).containsIgnoringCase("implicitly");

        ResponseEntity<Map<String, Object>> disableRole = put(
                restTemplate,
                "/api/v1/system/roles/" + adminRoleId,
                Map.of("name", "系统管理员", "enabled", false),
                adminToken);
        assertThat(disableRole.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(disableRole.getBody()).containsEntry("error", "bad_request");
        assertThat(String.valueOf(disableRole.getBody().get("message"))).containsIgnoringCase("cannot be disabled");

        Map<String, Object> after = findRoleByCode("ADMIN");
        assertThat(after).containsEntry("enabled", true);
        @SuppressWarnings("unchecked")
        List<Number> afterIds = (List<Number>) after.get("resourceIds");
        assertThat(afterIds.stream().map(Number::longValue).sorted().toList()).isEqualTo(expectedIds);
    }

    @Test
    void adminCannotDisableOrDemoteThemself() {
        long adminId = currentUserId(adminToken);

        ResponseEntity<Map<String, Object>> selfDisable = put(
                restTemplate,
                "/api/v1/system/users/" + adminId,
                Map.of("displayName", "Test Administrator", "enabled", false),
                adminToken);
        assertThat(selfDisable.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(selfDisable.getBody()).containsEntry("error", "bad_request");
        assertThat(String.valueOf(selfDisable.getBody().get("message"))).containsIgnoringCase("your own account");

        ResponseEntity<Map<String, Object>> selfDemote = put(
                restTemplate,
                "/api/v1/system/users/" + adminId + "/roles",
                Map.of("roleIds", List.of()),
                adminToken);
        assertThat(selfDemote.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(selfDemote.getBody()).containsEntry("error", "bad_request");
        assertThat(String.valueOf(selfDemote.getBody().get("message"))).containsIgnoringCase("yourself");

        long plainRoleId = createRole("DEMOTE_TARGET", "Demote Target Role", List.of());
        ResponseEntity<Map<String, Object>> selfDemoteToRole = put(
                restTemplate,
                "/api/v1/system/users/" + adminId + "/roles",
                Map.of("roleIds", List.of(plainRoleId)),
                adminToken);
        assertThat(selfDemoteToRole.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<Map<String, Object>> me = get(restTemplate, "/api/v1/auth/me", adminToken);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(me.getBody()).containsEntry("enabled", true);
        @SuppressWarnings("unchecked")
        List<String> roles = (List<String>) me.getBody().get("roles");
        assertThat(roles).contains("ADMIN");
    }

    @Test
    void adminCanDisableAnotherAdminWhileAnotherEnabledAdminRemains() {
        long adminRoleId = adminRoleId();
        String username = unique("second-admin");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", "second-admin-pass-1", "displayName", "Second Admin",
                        "roleIds", List.of(adminRoleId)),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long secondAdminId = idOf(created);

        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate,
                "/api/v1/system/users/" + secondAdminId,
                Map.of("displayName", "Second Admin", "enabled", false),
                adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(disabled.getBody()).containsEntry("enabled", false);
    }

    private record Operator(long userId, long roleId, String username, String displayName, String token) {
    }

    private Operator createOperator() {
        List<String> permissionCodes = List.of(
                "system:user:read",
                "system:user:create",
                "system:user:update",
                "system:user:assign-role",
                "system:user:reset-password",
                "system:role:read",
                "system:role:create",
                "system:role:update",
                "system:role:assign-resource",
                "system:resource:read");
        List<Long> resourceIds = permissionCodes.stream()
                .map(code -> resourceId(restTemplate, adminToken, code))
                .toList();
        long roleId = createRole("OPERATOR", "Operator Role", resourceIds);
        String username = unique("operator");
        String password = "operator-pass-1";
        String displayName = "Operator User";
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", displayName, "enabled", true,
                        "roleIds", List.of(roleId)),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long userId = idOf(created);
        String token = loginAndGetToken(restTemplate, username, password);
        return new Operator(userId, roleId, username, displayName, token);
    }

    private long createRole(String prefix, String name, List<Long> resourceIds) {
        String code = unique(prefix).replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> role = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", code, "name", name, "enabled", true),
                adminToken);
        assertThat(role.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long roleId = idOf(role);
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

    private long currentUserId(String token) {
        ResponseEntity<Map<String, Object>> me = get(restTemplate, "/api/v1/auth/me", token);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        return ((Number) me.getBody().get("id")).longValue();
    }

    private long adminRoleId() {
        return ((Number) findRoleByCode("ADMIN").get("id")).longValue();
    }

    private Map<String, Object> findRoleByCode(String code) {
        ResponseEntity<Map<String, Object>> response = get(restTemplate, "/api/v1/system/roles", adminToken);
        return items(response).stream()
                .filter(role -> code.equals(role.get("code")))
                .findFirst()
                .orElseThrow();
    }

    private List<Long> enabledResourceIds() {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate, "/api/v1/system/resources/tree", adminToken);
        List<Long> ids = new ArrayList<>();
        collectEnabledResourceIds(items(response), ids);
        return ids.stream().sorted().toList();
    }

    @SuppressWarnings("unchecked")
    private static void collectEnabledResourceIds(List<Map<String, Object>> nodes, List<Long> ids) {
        for (Map<String, Object> node : nodes) {
            if (Boolean.TRUE.equals(node.get("enabled"))) {
                ids.add(((Number) node.get("id")).longValue());
            }
            collectEnabledResourceIds((List<Map<String, Object>>) node.get("children"), ids);
        }
    }
}
