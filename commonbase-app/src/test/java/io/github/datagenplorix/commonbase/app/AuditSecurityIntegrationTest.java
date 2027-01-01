package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.get;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.idOf;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.items;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.post;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.put;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.resourceId;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * M2 HTTP coverage: authorization denials (both Spring method security and
 * service-level ForbiddenException) are audited as ACCESS_DENIED in an
 * independent transaction without changing the 403 response, and spoofed
 * X-Forwarded-For headers are ignored unless the peer is a trusted proxy.
 */
@Phase2IntegrationTest
class AuditSecurityIntegrationTest extends Phase2ApiTestBase {

    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @Test
    void methodSecurityDenialIsAuditedAndSpoofedForwardedForIsIgnored() {
        String username = unique("denied-method");
        createUser(username, "denied-pass-1", List.of());
        String token = loginAndGetToken(restTemplate, username, "denied-pass-1");

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.add("X-Forwarded-For", "203.0.113.77");
        ResponseEntity<String> denied = restTemplate.exchange(
                "/api/v1/system/users", HttpMethod.GET, new HttpEntity<>(headers), String.class);
        assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(denied.getBody()).contains("\"error\":\"forbidden\"");

        List<Map<String, Object>> auditRows = accessDeniedRows(username);
        assertThat(auditRows).anySatisfy(log -> {
            assertThat(log)
                    .containsEntry("actor", username)
                    .containsEntry("action", "ACCESS_DENIED")
                    .containsEntry("resourceType", "http")
                    .containsEntry("resourceId", "GET /api/v1/system/users")
                    .containsEntry("result", "denied");
            assertThat(String.valueOf(log.get("ip")))
                    .isNotBlank()
                    .isNotEqualTo("203.0.113.77");
        });
    }

    @Test
    void serviceLevelForbiddenIsAuditedWithoutChanging403() {
        long roleId = createRole(List.of("system:role:read", "system:role:update"));
        String username = unique("denied-service");
        createUser(username, "denied-pass-1", List.of(roleId));
        String token = loginAndGetToken(restTemplate, username, "denied-pass-1");
        long adminRoleId = adminRoleId();

        ResponseEntity<Map<String, Object>> denied = put(
                restTemplate,
                "/api/v1/system/roles/" + adminRoleId,
                Map.of("name", "Hijacked Admin Role", "enabled", true),
                token);
        assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(denied.getBody()).containsEntry("error", "forbidden");

        List<Map<String, Object>> auditRows = accessDeniedRows(username);
        assertThat(auditRows).anySatisfy(log -> assertThat(log)
                .containsEntry("actor", username)
                .containsEntry("action", "ACCESS_DENIED")
                .containsEntry("resourceType", "http")
                .containsEntry("resourceId", "PUT /api/v1/system/roles/" + adminRoleId)
                .containsEntry("result", "denied"));
        assertThat(auditRows).allSatisfy(log -> assertThat(String.valueOf(log.get("ip"))).isNotBlank());
    }

    private List<Map<String, Object>> accessDeniedRows(String actor) {
        return items(get(
                restTemplate,
                "/api/v1/system/audit-logs?actor=" + actor + "&action=ACCESS_DENIED&size=100",
                adminToken));
    }

    private long adminRoleId() {
        return items(get(restTemplate, "/api/v1/system/roles", adminToken)).stream()
                .filter(role -> "ADMIN".equals(role.get("code")))
                .map(role -> ((Number) role.get("id")).longValue())
                .findFirst()
                .orElseThrow();
    }

    private long createRole(List<String> permissionCodes) {
        String roleCode = unique("audit-denied-role").replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> role = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "Audit Denied Role", "enabled", true),
                adminToken);
        assertThat(role.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long roleId = idOf(role);
        List<Long> resourceIds = permissionCodes.stream()
                .map(code -> resourceId(restTemplate, adminToken, code))
                .toList();
        ResponseEntity<Map<String, Object>> assigned = put(
                restTemplate,
                "/api/v1/system/roles/" + roleId + "/resources",
                Map.of("resourceIds", resourceIds),
                adminToken);
        assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);
        return roleId;
    }

    private void createUser(String username, String password, List<Long> roleIds) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", "Audit Denied User",
                        "enabled", true, "roleIds", roleIds),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }
}
