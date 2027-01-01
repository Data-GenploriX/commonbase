package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.ADMIN_USERNAME;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.get;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.idOf;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.items;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.jsonEntity;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.login;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.post;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.put;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@Phase2IntegrationTest
class UserManagementIntegrationTest extends Phase2ApiTestBase {

    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @Test
    void createSearchUpdateAssignRolesAndResetPassword() {
        String username = unique("user");
        String initialPassword = "initial-pass-1";
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", initialPassword, "displayName", "User One", "enabled",
                        true, "roleIds", List.of()),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> createdBody = created.getBody();
        assertThat(createdBody).containsEntry("username", username);
        assertThat(createdBody).containsEntry("displayName", "User One");
        assertThat(createdBody).containsEntry("enabled", true);
        assertThat((List<?>) createdBody.get("roles")).isEmpty();
        assertThat(createdBody.get("createdAt")).isNotNull();
        assertThat(createdBody.get("updatedAt")).isNotNull();
        long userId = idOf(created);

        ResponseEntity<Map<String, Object>> list = get(
                restTemplate,
                "/api/v1/system/users?keyword=" + username + "&page=1&size=20",
                adminToken);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Number) list.getBody().get("page")).intValue()).isEqualTo(1);
        assertThat(((Number) list.getBody().get("size")).intValue()).isEqualTo(20);
        assertThat(((Number) list.getBody().get("total")).longValue()).isEqualTo(1L);
        List<Map<String, Object>> found = items(list);
        assertThat(found).hasSize(1);
        assertThat(found.get(0)).containsEntry("username", username);

        ResponseEntity<Map<String, Object>> duplicate = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", "another-pass", "displayName", "Duplicate"),
                adminToken);
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicate.getBody()).containsEntry("error", "conflict");

        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/system/users/" + userId,
                Map.of("displayName", "User Renamed", "enabled", false),
                adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("displayName", "User Renamed");
        assertThat(updated.getBody()).containsEntry("enabled", false);

        ResponseEntity<Map<String, Object>> reenabled = put(
                restTemplate,
                "/api/v1/system/users/" + userId,
                Map.of("displayName", "User Renamed", "enabled", true),
                adminToken);
        assertThat(reenabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reenabled.getBody()).containsEntry("enabled", true);

        String roleCode = unique("role").replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> role = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "Assigned Role", "enabled", true),
                adminToken);
        assertThat(role.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long roleId = idOf(role);

        ResponseEntity<Map<String, Object>> withRole = put(
                restTemplate,
                "/api/v1/system/users/" + userId + "/roles",
                Map.of("roleIds", List.of(roleId)),
                adminToken);
        assertThat(withRole.getStatusCode()).isEqualTo(HttpStatus.OK);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> roles = (List<Map<String, Object>>) withRole.getBody().get("roles");
        assertThat(roles).hasSize(1);
        assertThat(((Number) roles.get(0).get("id")).longValue()).isEqualTo(roleId);
        assertThat(roles.get(0)).containsEntry("code", roleCode);
        assertThat(roles.get(0)).containsEntry("name", "Assigned Role");

        ResponseEntity<String> reset = restTemplate.exchange(
                "/api/v1/system/users/" + userId + "/reset-password",
                HttpMethod.POST,
                jsonEntity(Map.of("password", "reset-pass-2"), adminToken),
                String.class);
        assertThat(reset.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(reset.getBody()).isNullOrEmpty();

        assertThat(login(restTemplate, username, initialPassword).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        String token = loginAndGetToken(restTemplate, username, "reset-pass-2");
        ResponseEntity<Map<String, Object>> me = get(restTemplate, "/api/v1/auth/me", token);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(me.getBody()).containsEntry("displayName", "User Renamed");
        @SuppressWarnings("unchecked")
        List<String> meRoles = (List<String>) me.getBody().get("roles");
        assertThat(meRoles).contains(roleCode);
    }

    @Test
    void invalidRequestsReturnExpectedStatusCodes() {
        String username = unique("invalid");

        ResponseEntity<Map<String, Object>> blankUsername = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", " ", "password", "valid-pass-1", "displayName", "X"),
                adminToken);
        assertThat(blankUsername.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(blankUsername.getBody()).containsEntry("error", "bad_request");

        ResponseEntity<Map<String, Object>> unknownRole = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", "valid-pass-1", "displayName", "X", "roleIds",
                        List.of(999_999_999L)),
                adminToken);
        assertThat(unknownRole.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(unknownRole.getBody()).containsEntry("error", "bad_request");

        ResponseEntity<Map<String, Object>> tooLongPassword = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", "x".repeat(80), "displayName", "X"),
                adminToken);
        assertThat(tooLongPassword.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<Map<String, Object>> unknownUser = put(
                restTemplate,
                "/api/v1/system/users/999999999",
                Map.of("displayName", "Ghost", "enabled", true),
                adminToken);
        assertThat(unknownUser.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknownUser.getBody()).containsEntry("error", "not_found");

        ResponseEntity<Map<String, Object>> unknownUserRoles = put(
                restTemplate,
                "/api/v1/system/users/999999999/roles",
                Map.of("roleIds", List.of()),
                adminToken);
        assertThat(unknownUserRoles.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> resetUnknown = restTemplate.exchange(
                "/api/v1/system/users/999999999/reset-password",
                HttpMethod.POST,
                jsonEntity(Map.of("password", "new-valid-pass-1"), adminToken),
                String.class);
        assertThat(resetUnknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<Map<String, Object>> badPage = get(
                restTemplate, "/api/v1/system/users?page=0&size=20", adminToken);
        assertThat(badPage.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badPage.getBody()).containsEntry("error", "bad_request");

        ResponseEntity<Map<String, Object>> badType = get(
                restTemplate, "/api/v1/system/users?page=abc", adminToken);
        assertThat(badType.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badType.getBody()).containsEntry("error", "bad_request");

        ResponseEntity<Map<String, Object>> emptyPage = get(
                restTemplate, "/api/v1/system/users?page=99999&size=20", adminToken);
        assertThat(emptyPage.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(emptyPage)).isEmpty();
    }

    @Test
    void disabledUserCannotLogin() {
        String username = unique("inactive");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", "passw0rd-123", "displayName", "Inactive User", "enabled",
                        false),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).containsEntry("enabled", false);

        ResponseEntity<Map<String, Object>> loginResponse = login(restTemplate, username, "passw0rd-123");
        assertThat(loginResponse.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(loginResponse.getBody()).containsEntry("error", "unauthorized");
    }

    @Test
    void userMutationsArePersistedInAuditLog() {
        String username = unique("audited");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", "secret-pass-1", "displayName", "Audited User", "enabled",
                        true),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long userId = idOf(created);
        String userIdText = String.valueOf(userId);

        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/system/users/" + userId,
                Map.of("displayName", "Audited User Renamed", "enabled", true),
                adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map<String, Object>> rolesCleared = put(
                restTemplate,
                "/api/v1/system/users/" + userId + "/roles",
                Map.of("roleIds", List.of()),
                adminToken);
        assertThat(rolesCleared.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> reset = restTemplate.exchange(
                "/api/v1/system/users/" + userId + "/reset-password",
                HttpMethod.POST,
                jsonEntity(Map.of("password", "secret-pass-2"), adminToken),
                String.class);
        assertThat(reset.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        assertAuditEntry("USER_CREATE", userIdText, "username=" + username, "secret-pass-1", "secret-pass-2");
        assertAuditEntry("USER_UPDATE", userIdText, "username=" + username, "secret-pass-1", "secret-pass-2");
        assertAuditEntry("USER_ASSIGN_ROLE", userIdText, "username=" + username, "secret-pass-1", "secret-pass-2");
        assertAuditEntry("USER_RESET_PASSWORD", userIdText, "username=" + username, "secret-pass-1",
                "secret-pass-2");
    }

    private void assertAuditEntry(String action, String resourceId, String detailPart, String... forbiddenText) {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate,
                "/api/v1/system/audit-logs?actor=" + ADMIN_USERNAME + "&action=" + action + "&size=200",
                adminToken);
        List<Map<String, Object>> logs = items(response);
        assertThat(logs).anySatisfy(log -> {
            assertThat(log)
                    .containsEntry("actor", ADMIN_USERNAME)
                    .containsEntry("action", action)
                    .containsEntry("resourceType", "user")
                    .containsEntry("resourceId", resourceId)
                    .containsEntry("result", "success");
            assertThat(log.get("ip")).isNotNull();
            assertThat(String.valueOf(log.get("detail"))).contains(detailPart);
            for (String forbidden : forbiddenText) {
                assertThat(String.valueOf(log.get("detail"))).doesNotContain(forbidden);
            }
        });
    }
}
