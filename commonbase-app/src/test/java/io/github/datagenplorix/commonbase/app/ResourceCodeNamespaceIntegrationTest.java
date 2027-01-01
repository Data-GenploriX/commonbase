package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.ADMIN_PASSWORD;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.ADMIN_USERNAME;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.delete;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.findResourceId;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * B1 regression: resource permission codes must never enter the Spring
 * Security {@code ROLE_} authority namespace.
 *
 * <p>Permission codes are emitted as authorities, so a non-ADMIN holding
 * {@code system:resource:update} and {@code system:user:assign-role} could
 * previously rename a resource already granted to their own role to
 * {@code ROLE_ADMIN}. The next request then carried a forged
 * {@code ROLE_ADMIN} authority, which satisfied
 * {@code hasAuthority('ROLE_ADMIN')} and {@code AuditContext.admin()}, opening
 * the role/resource delegation endpoints.</p>
 */
@Phase2IntegrationTest
class ResourceCodeNamespaceIntegrationTest extends Phase2ApiTestBase {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @Test
    void nonAdminCannotCreateOrRenameResourceIntoRoleAuthorityNamespace() {
        String disposableCode = unique("namespace:test");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/resources",
                resourceBody(disposableCode, "Disposable Resource"),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long disposableId = idOf(created);

        Operator operator = createOperator(disposableId);
        long adminRoleId = roleIdByCode("ADMIN");
        long dashboardId = resourceId(restTemplate, adminToken, "menu:dashboard");
        List<String> reservedCodes = List.of(
                "ROLE_ADMIN", "role_admin", "Role_Admin", "  ROLE_ADMIN  ", "\trole_admin\n");

        for (String reservedCode : reservedCodes) {
            ResponseEntity<Map<String, Object>> createAttempt = post(
                    restTemplate,
                    "/api/v1/system/resources",
                    resourceBody(reservedCode, "Forged Role Resource"),
                    operator.token());
            assertThat(createAttempt.getStatusCode())
                    .as("non-ADMIN create with code [%s]", reservedCode)
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(createAttempt.getBody()).containsEntry("error", "bad_request");
            assertThat(String.valueOf(createAttempt.getBody().get("message")))
                    .as("message for [%s]", reservedCode)
                    .contains("ROLE_")
                    .containsIgnoringCase("reserved");

            ResponseEntity<Map<String, Object>> renameAttempt = put(
                    restTemplate,
                    "/api/v1/system/resources/" + disposableId,
                    resourceBody(reservedCode, "Disposable Resource"),
                    operator.token());
            assertThat(renameAttempt.getStatusCode())
                    .as("non-ADMIN rename to [%s]", reservedCode)
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(renameAttempt.getBody()).containsEntry("error", "bad_request");
            assertThat(String.valueOf(renameAttempt.getBody().get("message")))
                    .as("message for [%s]", reservedCode)
                    .contains("ROLE_")
                    .containsIgnoringCase("reserved");
        }

        // No reserved resource was created and the already-granted resource keeps
        // its legitimate code, so the operator's permission set gained nothing.
        Map<String, Object> tree = resourceTree();
        List<?> nodes = (List<?>) tree.get("items");
        assertThat(findResourceId(nodes, disposableCode)).isEqualTo(disposableId);
        assertThat(findResourceId(nodes, "ROLE_ADMIN")).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_resource WHERE code ~* '^[[:space:]]*role_'", Long.class)).isZero();

        // Full escalation-chain regression: without a forged ROLE_ADMIN authority,
        // the operator cannot assign the ADMIN role or grant resources to a role.
        ResponseEntity<Map<String, Object>> me = get(restTemplate, "/api/v1/auth/me", operator.token());
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        @SuppressWarnings("unchecked")
        List<String> permissions = (List<String>) me.getBody().get("permissions");
        assertThat(permissions).noneMatch(code -> code.regionMatches(true, 0, "ROLE_", 0, 5));
        @SuppressWarnings("unchecked")
        List<String> roles = (List<String>) me.getBody().get("roles");
        assertThat(roles).doesNotContain("ADMIN");

        ResponseEntity<Map<String, Object>> assignRoles = put(
                restTemplate,
                "/api/v1/system/users/" + operator.userId() + "/roles",
                Map.of("roleIds", List.of(operator.roleId(), adminRoleId)),
                operator.token());
        assertThat(assignRoles.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(assignRoles.getBody()).containsEntry("error", "forbidden");

        ResponseEntity<Map<String, Object>> assignResources = put(
                restTemplate,
                "/api/v1/system/roles/" + operator.roleId() + "/resources",
                Map.of("resourceIds", List.of(disposableId, dashboardId)),
                operator.token());
        assertThat(assignResources.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(assignResources.getBody()).containsEntry("error", "forbidden");

        // A forged ROLE_ADMIN authority would also have unlocked the ADMIN role
        // and account maintenance paths guarded by AuditContext.admin().
        long adminUserId = currentUserId(adminToken);
        ResponseEntity<String> resetAdminPassword = restTemplate.exchange(
                "/api/v1/system/users/" + adminUserId + "/reset-password",
                HttpMethod.POST,
                jsonEntity(Map.of("password", "forged-admin-pass-1"), operator.token()),
                String.class);
        assertThat(resetAdminPassword.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resetAdminPassword.getBody()).contains("\"error\":\"forbidden\"");

        ResponseEntity<Map<String, Object>> updateAdminRole = put(
                restTemplate,
                "/api/v1/system/roles/" + adminRoleId,
                Map.of("name", "Hijacked Admin Role", "enabled", true),
                operator.token());
        assertThat(updateAdminRole.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(updateAdminRole.getBody()).containsEntry("error", "forbidden");

        // The built-in administrator account and role are untouched.
        ResponseEntity<Map<String, Object>> adminMe = get(
                restTemplate,
                "/api/v1/auth/me",
                loginAndGetToken(restTemplate, ADMIN_USERNAME, ADMIN_PASSWORD));
        assertThat(adminMe.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(adminMe.getBody()).containsEntry("enabled", true);

        // The rule is a prefix rule only: ROLE_ elsewhere in a code stays legal.
        String customCode = unique("custom:role_admin");
        ResponseEntity<Map<String, Object>> allowedRename = put(
                restTemplate,
                "/api/v1/system/resources/" + disposableId,
                resourceBody(customCode, "Disposable Resource"),
                operator.token());
        assertThat(allowedRename.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(allowedRename.getBody()).containsEntry("code", customCode);

        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/system/resources/" + disposableId, adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void databaseConstraintRejectsReservedRolePrefixEvenWhenServiceIsBypassed() {
        for (String code : List.of("ROLE_ADMIN", "role_admin", "Role_Admin", "  role_admin  ", "\tROLE_ADMIN\n")) {
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO sys_resource (parent_id, code, name, type, sort_order, enabled) "
                            + "VALUES (NULL, ?, 'Constraint Probe', 'API', 0, TRUE)",
                    code))
                    .as("direct insert with code [%s]", code)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_resource WHERE name = 'Constraint Probe'", Long.class)).isZero();

        String originalCode = unique("namespace:db");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/resources",
                resourceBody(originalCode, "DB Constraint Resource"),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = idOf(created);

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE sys_resource SET code = ? WHERE id = ?", " ROLE_ADMIN ", id))
                .isInstanceOf(DataIntegrityViolationException.class);

        List<?> nodes = (List<?>) resourceTree().get("items");
        assertThat(findResourceId(nodes, originalCode)).isEqualTo(id);
        assertThat(findResourceId(nodes, "ROLE_ADMIN")).isNull();
        ResponseEntity<String> deleted = delete(restTemplate, "/api/v1/system/resources/" + id, adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    private record Operator(long userId, long roleId, String token) {
    }

    private Operator createOperator(long disposableResourceId) {
        List<String> permissionCodes = List.of(
                "system:resource:read",
                "system:resource:create",
                "system:resource:update",
                "system:user:read",
                "system:user:update",
                "system:user:assign-role",
                "system:user:reset-password",
                "system:role:read",
                "system:role:update",
                "system:role:assign-resource");
        List<Long> resourceIds = new ArrayList<>(permissionCodes.stream()
                .map(code -> resourceId(restTemplate, adminToken, code))
                .toList());
        // The resource is already granted to the operator role, so renaming it to
        // ROLE_ADMIN would have taken effect on the operator's next request.
        resourceIds.add(disposableResourceId);

        String roleCode = unique("RESOURCE_NAMESPACE_OPERATOR").replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> role = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "Resource Namespace Operator", "enabled", true),
                adminToken);
        assertThat(role.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long roleId = idOf(role);
        ResponseEntity<Map<String, Object>> assigned = put(
                restTemplate,
                "/api/v1/system/roles/" + roleId + "/resources",
                Map.of("resourceIds", resourceIds),
                adminToken);
        assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);

        String username = unique("namespace-operator");
        String password = "operator-pass-1";
        ResponseEntity<Map<String, Object>> user = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", "Namespace Operator",
                        "enabled", true, "roleIds", List.of(roleId)),
                adminToken);
        assertThat(user.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long userId = idOf(user);
        String token = loginAndGetToken(restTemplate, username, password);
        return new Operator(userId, roleId, token);
    }

    private long roleIdByCode(String code) {
        ResponseEntity<Map<String, Object>> response = get(restTemplate, "/api/v1/system/roles", adminToken);
        return items(response).stream()
                .filter(role -> code.equals(role.get("code")))
                .map(role -> ((Number) role.get("id")).longValue())
                .findFirst()
                .orElseThrow();
    }

    private long currentUserId(String token) {
        ResponseEntity<Map<String, Object>> me = get(restTemplate, "/api/v1/auth/me", token);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(me.getBody()).isNotNull();
        return ((Number) me.getBody().get("id")).longValue();
    }

    private Map<String, Object> resourceTree() {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate, "/api/v1/system/resources/tree", adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private static Map<String, Object> resourceBody(String code, String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("parentId", null);
        body.put("code", code);
        body.put("name", name);
        body.put("type", "API");
        body.put("path", null);
        body.put("method", "GET");
        body.put("sortOrder", 0);
        body.put("enabled", true);
        return body;
    }
}
