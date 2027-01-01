package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.ADMIN_PASSWORD;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.ADMIN_USERNAME;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.get;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.getRaw;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.idOf;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.items;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.login;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.post;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.put;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.resourceId;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.audit.DbAuditService;
import io.github.datagenplorix.commonbase.system.user.SysUserRepository;

@Phase2IntegrationTest
class AuthSecurityIntegrationTest extends Phase2ApiTestBase {

    @Autowired
    private AuditService auditService;

    @Autowired
    private SysUserRepository userRepository;

    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @Test
    void healthEndpointIsPublic() {
        ResponseEntity<String> response = getRaw(restTemplate, "/actuator/health", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void infoEndpointIsPublic() {
        ResponseEntity<String> response = getRaw(restTemplate, "/actuator/info", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void protectedEndpointsReturn401WithoutToken() {
        for (String url : List.of(
                "/api/v1/auth/me",
                "/api/v1/system/users",
                "/api/v1/system/roles",
                "/api/v1/system/resources/tree",
                "/api/v1/system/audit-logs")) {
            ResponseEntity<Map<String, Object>> response = get(restTemplate, url, null);

            assertThat(response.getStatusCode()).as(url).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(response.getBody()).as(url).containsEntry("error", "unauthorized");
        }
    }

    @Test
    void invalidTokenReturns401() {
        ResponseEntity<Map<String, Object>> response = get(restTemplate, "/api/v1/auth/me", "not-a-valid-jwt");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).containsEntry("error", "unauthorized");
    }

    @Test
    void tokenOfDeletedUserReturns401() {
        String username = unique("deleted");
        String password = "passw0rd-123";
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", "Deleted User", "enabled", true),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String token = loginAndGetToken(restTemplate, username, password);

        // There is no delete-user API in Phase 2; remove the row directly to prove
        // that a token is rejected as soon as the database row no longer exists.
        userRepository.deleteById(idOf(created));

        ResponseEntity<Map<String, Object>> response = get(restTemplate, "/api/v1/auth/me", token);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).containsEntry("error", "unauthorized");
    }

    @Test
    void loginReturnsTokenAndMeReturnsRolesPermissionsAndMenus() {
        ResponseEntity<Map<String, Object>> loginResponse = login(restTemplate, ADMIN_USERNAME, ADMIN_PASSWORD);

        assertThat(loginResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> loginBody = loginResponse.getBody();
        assertThat(loginBody).isNotNull();
        assertThat(loginBody.get("token")).isInstanceOf(String.class);
        assertThat((String) loginBody.get("token")).isNotBlank();
        assertThat(loginBody).containsEntry("tokenType", "Bearer");
        assertThat(loginBody).containsEntry("username", ADMIN_USERNAME);
        assertThat(((Number) loginBody.get("expiresIn")).longValue()).isEqualTo(1800L);

        String token = (String) loginBody.get("token");
        ResponseEntity<Map<String, Object>> meResponse = get(restTemplate, "/api/v1/auth/me", token);

        assertThat(meResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> me = meResponse.getBody();
        assertThat(me).isNotNull();
        assertThat(((Number) me.get("id")).longValue()).isPositive();
        assertThat(me).containsEntry("username", ADMIN_USERNAME);
        assertThat(me).containsEntry("displayName", "Test Administrator");
        assertThat(me).containsEntry("enabled", true);

        @SuppressWarnings("unchecked")
        List<String> roles = (List<String>) me.get("roles");
        assertThat(roles).contains("ADMIN");

        @SuppressWarnings("unchecked")
        List<String> permissions = (List<String>) me.get("permissions");
        assertThat(permissions).contains(
                "menu:dashboard",
                "menu:system",
                "menu:system:users",
                "menu:system:roles",
                "menu:system:resources",
                "menu:system:audit",
                "menu:system:org-trees",
                "system:user:read",
                "system:user:create",
                "system:user:update",
                "system:user:assign-role",
                "system:user:reset-password",
                "system:role:read",
                "system:role:create",
                "system:role:update",
                "system:role:assign-resource",
                "system:resource:read",
                "system:resource:create",
                "system:resource:update",
                "system:resource:delete",
                "system:audit:read",
                "system:policy:read",
                "system:org:read");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> menus = (List<Map<String, Object>>) me.get("menus");
        Map<String, Object> dashboard = menus.stream()
                .filter(menu -> "menu:dashboard".equals(menu.get("code")))
                .findFirst()
                .orElseThrow();
        assertThat(dashboard).containsEntry("type", "MENU");
        assertThat(dashboard).containsEntry("path", "/dashboard");
        assertThat(dashboard.get("parentId")).isNull();
        assertThat((List<?>) dashboard.get("children")).isEmpty();

        Map<String, Object> system = menus.stream()
                .filter(menu -> "menu:system".equals(menu.get("code")))
                .findFirst()
                .orElseThrow();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> children = (List<Map<String, Object>>) system.get("children");
        assertThat(children)
                .extracting(child -> child.get("code"))
                .contains(
                        "menu:system:users",
                        "menu:system:roles",
                        "menu:system:resources",
                        "menu:system:audit",
                        "menu:system:org-trees");
        long systemId = ((Number) system.get("id")).longValue();
        assertThat(children).allSatisfy(child ->
                assertThat(((Number) child.get("parentId")).longValue()).isEqualTo(systemId));
    }

    @Test
    void loginWithWrongPasswordReturns401() {
        ResponseEntity<Map<String, Object>> response = login(restTemplate, ADMIN_USERNAME, "wrong-password");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).containsEntry("error", "unauthorized");
        assertThat(response.getBody()).containsEntry("message", "invalid credentials");
        assertThat(response.getBody()).doesNotContainKey("token");
    }

    @Test
    void loginWithUnknownUserReturns401() {
        ResponseEntity<Map<String, Object>> response = login(restTemplate, unique("unknown-user"), ADMIN_PASSWORD);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).containsEntry("error", "unauthorized");
    }

    @Test
    void loginWithBlankCredentialsReturns400() {
        ResponseEntity<Map<String, Object>> response = login(restTemplate, " ", " ");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).containsEntry("error", "bad_request");
    }

    @Test
    void loginSuccessAndFailureArePersistedInAuditLog() {
        login(restTemplate, ADMIN_USERNAME, "wrong-password");
        login(restTemplate, ADMIN_USERNAME, ADMIN_PASSWORD);

        ResponseEntity<Map<String, Object>> auditResponse = get(
                restTemplate,
                "/api/v1/system/audit-logs?actor=" + ADMIN_USERNAME + "&action=LOGIN&size=100",
                adminToken);
        List<Map<String, Object>> logs = items(auditResponse);

        assertThat(logs).anySatisfy(log -> assertThat(log)
                .containsEntry("actor", ADMIN_USERNAME)
                .containsEntry("action", "LOGIN")
                .containsEntry("result", "failed"));
        assertThat(logs).anySatisfy(log -> assertThat(log)
                .containsEntry("actor", ADMIN_USERNAME)
                .containsEntry("action", "LOGIN")
                .containsEntry("result", "success"));
        assertThat(logs).allSatisfy(log ->
                assertThat(String.valueOf(log.get("detail")))
                        .doesNotContain("wrong-password")
                        .doesNotContain(ADMIN_PASSWORD));
        assertThat(((Number) auditResponse.getBody().get("total")).longValue()).isGreaterThanOrEqualTo(2);
        List<String> createdAt = logs.stream().map(log -> (String) log.get("createdAt")).toList();
        assertThat(createdAt).isSortedAccordingTo(Comparator.reverseOrder());

        // The default audit bean is the database implementation.
        assertThat(auditService).isInstanceOf(DbAuditService.class);
    }

    @Test
    void disabledUserIsRejectedOnNextRequestAndLogin() {
        String username = unique("disabled");
        String password = "passw0rd-123";
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", "Disabled User", "enabled", true,
                        "roleIds", List.of()),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long userId = idOf(created);

        String token = loginAndGetToken(restTemplate, username, password);
        assertThat(get(restTemplate, "/api/v1/auth/me", token).getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate,
                "/api/v1/system/users/" + userId,
                Map.of("displayName", "Disabled User", "enabled", false),
                adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map<String, Object>> meAfterDisable = get(restTemplate, "/api/v1/auth/me", token);
        assertThat(meAfterDisable.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(meAfterDisable.getBody()).containsEntry("error", "unauthorized");

        ResponseEntity<Map<String, Object>> relogin = login(restTemplate, username, password);
        assertThat(relogin.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(relogin.getBody()).containsEntry("error", "unauthorized");
    }

    @Test
    void roleAndResourceChangesTakeEffectOnNextRequest() {
        long userReadId = resourceId(restTemplate, adminToken, "system:user:read");
        long roleReadId = resourceId(restTemplate, adminToken, "system:role:read");
        String roleCode = unique("role").replace('-', '_').toUpperCase(Locale.ROOT);

        ResponseEntity<Map<String, Object>> roleResponse = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "User Reader Role", "enabled", true),
                adminToken);
        assertThat(roleResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long roleId = idOf(roleResponse);

        ResponseEntity<Map<String, Object>> assigned = put(
                restTemplate,
                "/api/v1/system/roles/" + roleId + "/resources",
                Map.of("resourceIds", List.of(userReadId)),
                adminToken);
        assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);

        String username = unique("reader");
        String password = "passw0rd-123";
        ResponseEntity<Map<String, Object>> userResponse = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", "Reader User", "enabled", true,
                        "roleIds", List.of(roleId)),
                adminToken);
        assertThat(userResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long userId = idOf(userResponse);
        String userToken = loginAndGetToken(restTemplate, username, password);

        assertThat(get(restTemplate, "/api/v1/system/users", userToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> forbiddenRoles = get(restTemplate, "/api/v1/system/roles", userToken);
        assertThat(forbiddenRoles.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forbiddenRoles.getBody()).containsEntry("error", "forbidden");

        // Grant another resource to the role: the existing token sees it immediately.
        ResponseEntity<Map<String, Object>> regranted = put(
                restTemplate,
                "/api/v1/system/roles/" + roleId + "/resources",
                Map.of("resourceIds", List.of(userReadId, roleReadId)),
                adminToken);
        assertThat(regranted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/system/roles", userToken).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Remove the role from the user: access disappears on the next request.
        ResponseEntity<Map<String, Object>> cleared = put(
                restTemplate,
                "/api/v1/system/users/" + userId + "/roles",
                Map.of("roleIds", List.of()),
                adminToken);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/system/users", userToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // Assign the role again, then disable it: access disappears but /me still works.
        put(restTemplate, "/api/v1/system/users/" + userId + "/roles", Map.of("roleIds", List.of(roleId)), adminToken);
        assertThat(get(restTemplate, "/api/v1/system/users", userToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> disabledRole = put(
                restTemplate,
                "/api/v1/system/roles/" + roleId,
                Map.of("name", "User Reader Role", "enabled", false),
                adminToken);
        assertThat(disabledRole.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/system/users", userToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<Map<String, Object>> me = get(restTemplate, "/api/v1/auth/me", userToken);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((List<?>) me.getBody().get("roles")).isEmpty();
        assertThat((List<?>) me.getBody().get("permissions")).isEmpty();
        assertThat((List<?>) me.getBody().get("menus")).isEmpty();
    }

    @Test
    void authenticatedUserWithoutPermissionsGets403() {
        String username = unique("noperm");
        String password = "passw0rd-123";
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", "No Permission User", "enabled",
                        true),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        String token = loginAndGetToken(restTemplate, username, password);
        ResponseEntity<Map<String, Object>> forbidden = get(restTemplate, "/api/v1/system/users", token);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forbidden.getBody()).containsEntry("error", "forbidden");

        ResponseEntity<Map<String, Object>> me = get(restTemplate, "/api/v1/auth/me", token);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((List<?>) me.getBody().get("roles")).isEmpty();
        assertThat((List<?>) me.getBody().get("permissions")).isEmpty();
    }
}
