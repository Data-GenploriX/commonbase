package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.get;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.idOf;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.items;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.jsonEntity;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.login;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.post;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * M1 HTTP coverage: password policy on user creation/reset and the in-memory
 * failed-login throttle (429 + Retry-After + audit; no BCrypt on throttled
 * attempts is covered by the unit tests around AuthService/LoginAttemptService).
 */
@Phase2IntegrationTest
class AccountSecurityIntegrationTest extends Phase2ApiTestBase {

    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @Test
    void weakPasswordsAreRejectedForCreateAndReset() {
        String username = unique("weak-user");

        ResponseEntity<Map<String, Object>> shortPassword = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", "short-pass1", "displayName", "Weak User"),
                adminToken);
        assertThat(shortPassword.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(shortPassword.getBody()).containsEntry("error", "bad_request");
        assertThat(String.valueOf(shortPassword.getBody().get("message"))).contains("at least 12 characters");

        ResponseEntity<Map<String, Object>> commonPassword = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", "password1234", "displayName", "Weak User"),
                adminToken);
        assertThat(commonPassword.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(String.valueOf(commonPassword.getBody().get("message"))).contains("too common");

        ResponseEntity<Map<String, Object>> usernamePassword = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", username, "displayName", "Weak User"),
                adminToken);
        assertThat(usernamePassword.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(String.valueOf(usernamePassword.getBody().get("message")))
                .contains("must not be the same as the username");

        String validPassword = "valid-pass-1";
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", validPassword, "displayName", "Weak User"),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long userId = idOf(created);

        ResponseEntity<String> resetShort = restTemplate.exchange(
                "/api/v1/system/users/" + userId + "/reset-password",
                HttpMethod.POST,
                jsonEntity(Map.of("password", "short-pass1"), adminToken),
                String.class);
        assertThat(resetShort.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resetShort.getBody()).contains("at least 12 characters");

        ResponseEntity<String> resetUsername = restTemplate.exchange(
                "/api/v1/system/users/" + userId + "/reset-password",
                HttpMethod.POST,
                jsonEntity(Map.of("password", username), adminToken),
                String.class);
        assertThat(resetUsername.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resetUsername.getBody()).contains("must not be the same as the username");

        ResponseEntity<String> resetValid = restTemplate.exchange(
                "/api/v1/system/users/" + userId + "/reset-password",
                HttpMethod.POST,
                jsonEntity(Map.of("password", "brand-new-pass-1"), adminToken),
                String.class);
        assertThat(resetValid.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(login(restTemplate, username, validPassword).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(login(restTemplate, username, "brand-new-pass-1").getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void repeatedFailedLoginsReturn429WithRetryAfterAuditAndNoSecretLeak() {
        String username = unique("throttle-user");
        String password = "throttle-pass-1";
        createUser(username, password);

        for (int attempt = 0; attempt < 5; attempt++) {
            ResponseEntity<Map<String, Object>> failed = login(restTemplate, username, "wrong-password-1");
            assertThat(failed.getStatusCode()).as("failed attempt %s", attempt + 1)
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }

        ResponseEntity<Map<String, Object>> blocked = login(restTemplate, username, password);
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(blocked.getBody()).containsEntry("error", "too_many_requests");
        assertThat(String.valueOf(blocked.getBody().get("message"))).contains("Too many failed login attempts");
        assertThat(blocked.getBody()).doesNotContainKey("token");
        String retryAfter = blocked.getHeaders().getFirst("Retry-After");
        assertThat(retryAfter).isNotNull();
        assertThat(Long.parseLong(retryAfter)).isBetween(1L, 900L);

        List<Map<String, Object>> auditRows = items(get(
                restTemplate,
                "/api/v1/system/audit-logs?actor=" + username + "&action=LOGIN&size=100",
                adminToken));
        assertThat(auditRows).anySatisfy(log -> assertThat(log)
                .containsEntry("actor", username)
                .containsEntry("action", "LOGIN")
                .containsEntry("result", "denied")
                .containsEntry("detail", "rate_limited"));
        assertThat(auditRows).allSatisfy(log ->
                assertThat(String.valueOf(log.get("detail")))
                        .doesNotContain("wrong-password-1")
                        .doesNotContain(password));
        // Throttled attempts are still persisted as audit rows, including the
        // denied attempt itself; none of the rows contain the submitted secret.
        assertThat(auditRows.size()).isGreaterThanOrEqualTo(6);

        // A successful login clears only the username+IP counter, not the
        // IP-wide counter. A second user can therefore still reach the limit.
        String secondUsername = unique("throttle-reset");
        createUser(secondUsername, password);
        for (int attempt = 0; attempt < 4; attempt++) {
            assertThat(login(restTemplate, secondUsername, "wrong-password-1").getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        assertThat(login(restTemplate, secondUsername, password).getStatusCode()).isEqualTo(HttpStatus.OK);
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(login(restTemplate, secondUsername, "wrong-password-1").getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        assertThat(login(restTemplate, secondUsername, password).getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    private void createUser(String username, String password) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", "Throttle User"),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }
}
