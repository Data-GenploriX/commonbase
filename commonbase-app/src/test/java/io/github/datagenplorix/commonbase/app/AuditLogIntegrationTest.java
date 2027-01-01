package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.ADMIN_USERNAME;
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

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@Phase2IntegrationTest
class AuditLogIntegrationTest extends Phase2ApiTestBase {

    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @Test
    void filtersByActorActionAndTimeRangeWithPagination() {
        String username = unique("audit-filter");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", "passw0rd-123", "displayName", "Audit Filter User"),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String userIdText = String.valueOf(idOf(created));

        ResponseEntity<Map<String, Object>> filtered = get(
                restTemplate,
                "/api/v1/system/audit-logs?actor=" + ADMIN_USERNAME + "&action=USER_CREATE&page=1&size=200",
                adminToken);
        assertThat(filtered.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> filteredBody = filtered.getBody();
        assertThat(((Number) filteredBody.get("page")).intValue()).isEqualTo(1);
        assertThat(((Number) filteredBody.get("size")).intValue()).isEqualTo(200);
        assertThat(((Number) filteredBody.get("total")).longValue()).isGreaterThanOrEqualTo(1);
        List<Map<String, Object>> logs = items(filtered);
        Map<String, Object> createdLog = logs.stream()
                .filter(log -> userIdText.equals(log.get("resourceId")))
                .findFirst()
                .orElseThrow();
        assertThat(createdLog)
                .containsEntry("actor", ADMIN_USERNAME)
                .containsEntry("action", "USER_CREATE")
                .containsEntry("resourceType", "user")
                .containsEntry("result", "success");
        assertThat(String.valueOf(createdLog.get("detail"))).contains(username);
        assertThat(createdLog.get("ip")).isNotNull();
        List<String> createdAt = logs.stream().map(log -> (String) log.get("createdAt")).toList();
        assertThat(createdAt).isSortedAccordingTo(Comparator.reverseOrder());

        ResponseEntity<Map<String, Object>> fuzzyActor = get(
                restTemplate, "/api/v1/system/audit-logs?actor=TEST-AD&size=200", adminToken);
        assertThat(items(fuzzyActor)).isNotEmpty().allSatisfy(log ->
                assertThat(String.valueOf(log.get("actor")).toLowerCase(Locale.ROOT)).contains("test-ad"));

        ResponseEntity<Map<String, Object>> partialAction = get(
                restTemplate, "/api/v1/system/audit-logs?action=USER_CREAT&size=200", adminToken);
        assertThat(items(partialAction)).isEmpty();

        Instant now = Instant.now();
        String from = now.minusSeconds(3600).toString();
        String to = now.plusSeconds(3600).toString();
        ResponseEntity<Map<String, Object>> inRange = get(
                restTemplate,
                "/api/v1/system/audit-logs?actor=" + ADMIN_USERNAME + "&from=" + from + "&to=" + to + "&size=200",
                adminToken);
        assertThat(inRange.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(inRange)).anySatisfy(log -> assertThat(log).containsEntry("resourceId", userIdText));

        ResponseEntity<Map<String, Object>> future = get(
                restTemplate,
                "/api/v1/system/audit-logs?from=" + now.plusSeconds(3600) + "&size=20",
                adminToken);
        assertThat(items(future)).isEmpty();

        ResponseEntity<Map<String, Object>> past = get(
                restTemplate,
                "/api/v1/system/audit-logs?to=" + now.minusSeconds(3600) + "&size=20",
                adminToken);
        assertThat(items(past)).isEmpty();

        ResponseEntity<Map<String, Object>> page1 = get(
                restTemplate, "/api/v1/system/audit-logs?page=1&size=1", adminToken);
        assertThat(((Number) page1.getBody().get("size")).intValue()).isEqualTo(1);
        assertThat(items(page1)).hasSize(1);
        assertThat(((Number) page1.getBody().get("total")).longValue()).isGreaterThan(1);
        ResponseEntity<Map<String, Object>> page2 = get(
                restTemplate, "/api/v1/system/audit-logs?page=2&size=1", adminToken);
        assertThat(page2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(page2)).hasSize(1);
        assertThat(items(page2).get(0).get("id")).isNotEqualTo(items(page1).get(0).get("id"));

        assertThat(get(restTemplate, "/api/v1/system/audit-logs?page=0", adminToken).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/system/audit-logs?size=0", adminToken).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/system/audit-logs?size=201", adminToken).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        ResponseEntity<Map<String, Object>> badDate = get(
                restTemplate, "/api/v1/system/audit-logs?from=not-a-date", adminToken);
        assertThat(badDate.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badDate.getBody()).containsEntry("error", "bad_request");
        assertThat(get(restTemplate, "/api/v1/system/audit-logs?from=" + to + "&to=" + from, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void userWithoutAuditPermissionGets403() {
        long userReadId = resourceId(restTemplate, adminToken, "system:user:read");
        String roleCode = unique("role").replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> role = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "No Audit Role", "enabled", true),
                adminToken);
        long roleId = idOf(role);
        ResponseEntity<Map<String, Object>> assigned = put(
                restTemplate,
                "/api/v1/system/roles/" + roleId + "/resources",
                Map.of("resourceIds", List.of(userReadId)),
                adminToken);
        assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);

        String username = unique("noaudit");
        String password = "passw0rd-123";
        post(restTemplate, "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", "No Audit User", "roleIds",
                        List.of(roleId)),
                adminToken);
        String token = loginAndGetToken(restTemplate, username, password);

        assertThat(get(restTemplate, "/api/v1/system/users", token).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> forbidden = get(
                restTemplate, "/api/v1/system/audit-logs", token);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forbidden.getBody()).containsEntry("error", "forbidden");
    }

}
