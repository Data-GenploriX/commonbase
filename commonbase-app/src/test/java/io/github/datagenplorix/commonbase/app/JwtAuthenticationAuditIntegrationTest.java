package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.get;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.idOf;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.items;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.login;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.post;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.put;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

/**
 * M2: unauthenticated and invalid/expired/tampered JWT requests return 401 and
 * leave exactly one AUTHENTICATION_FAILED denied audit row with a stable reason
 * code and no token/header material. A disabled account's verified token is
 * audited under the account name as user_unavailable. Login failures stay
 * LOGIN failed rows and are not duplicated as AUTHENTICATION_FAILED.
 */
@Phase2IntegrationTest
class JwtAuthenticationAuditIntegrationTest extends Phase2ApiTestBase {

    @Autowired
    private JwtEncoder jwtEncoder;

    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @Test
    void missingTokenIsAuditedAsMissingToken() {
        String path = "/api/v1/audit-probe/missing";

        ResponseEntity<String> response = probe(path, null, "jwt-missing-1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).contains("\"error\":\"unauthorized\"");
        List<Map<String, Object>> rows = authFailureRows("anonymous", path);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0))
                .containsEntry("actor", "anonymous")
                .containsEntry("action", "AUTHENTICATION_FAILED")
                .containsEntry("resourceType", "http")
                .containsEntry("resourceId", "GET " + path)
                .containsEntry("result", "denied")
                .containsEntry("detail", "missing_token")
                .containsEntry("requestId", "jwt-missing-1");
        assertThat(String.valueOf(rows.get(0).get("ip"))).isNotBlank();
    }

    @Test
    void malformedTokenIsAuditedAsInvalidWithoutRecordingTheToken() {
        String path = "/api/v1/audit-probe/malformed";
        String token = "not-a-jwt";

        ResponseEntity<String> response = probe(path, token, "jwt-malformed-1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        List<Map<String, Object>> rows = authFailureRows("anonymous", path);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0))
                .containsEntry("actor", "anonymous")
                .containsEntry("action", "AUTHENTICATION_FAILED")
                .containsEntry("result", "denied")
                .containsEntry("detail", "token_invalid")
                .containsEntry("requestId", "jwt-malformed-1");
        assertThat(String.valueOf(rows.get(0).get("detail"))).doesNotContain(token);
    }

    @Test
    void tamperedTokenIsAuditedAsInvalidWithoutRecordingTheToken() {
        String path = "/api/v1/audit-probe/tampered";
        String tampered = tamper(adminToken);

        ResponseEntity<String> response = probe(path, tampered, "jwt-tampered-1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        List<Map<String, Object>> rows = authFailureRows("anonymous", path);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0))
                .containsEntry("actor", "anonymous")
                .containsEntry("result", "denied")
                .containsEntry("detail", "token_invalid")
                .containsEntry("requestId", "jwt-tampered-1");
        assertThat(String.valueOf(rows.get(0).get("detail"))).doesNotContain(tampered);
    }

    @Test
    void expiredTokenIsAuditedAsExpired() {
        String path = "/api/v1/audit-probe/expired";
        String expired = expiredToken("test-admin");

        ResponseEntity<String> response = probe(path, expired, "jwt-expired-1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        List<Map<String, Object>> rows = authFailureRows("anonymous", path);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0))
                .containsEntry("actor", "anonymous")
                .containsEntry("result", "denied")
                .containsEntry("detail", "token_expired")
                .containsEntry("requestId", "jwt-expired-1");
    }

    @Test
    void disabledUsersVerifiedTokenIsAuditedUnderTheUsername() {
        String username = unique("jwt-disabled");
        String password = "jwt-user-pass-1";
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", "JWT Disabled User",
                        "enabled", true),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long userId = idOf(created);
        String token = loginAndGetToken(restTemplate, username, password);
        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate,
                "/api/v1/system/users/" + userId,
                Map.of("displayName", "JWT Disabled User", "enabled", false),
                adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        String path = "/api/v1/audit-probe/disabled";

        ResponseEntity<String> response = probe(path, token, "jwt-disabled-1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        List<Map<String, Object>> rows = authFailureRows(username, path);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0))
                .containsEntry("actor", username)
                .containsEntry("action", "AUTHENTICATION_FAILED")
                .containsEntry("result", "denied")
                .containsEntry("detail", "user_unavailable")
                .containsEntry("requestId", "jwt-disabled-1");
        assertThat(String.valueOf(rows.get(0).get("detail"))).doesNotContain(token);
    }

    @Test
    void invalidLoginIsAuditedAsLoginFailureOnlyAndNotAuthenticationFailed() {
        String username = unique("login-failure-only");

        ResponseEntity<Map<String, Object>> login = login(restTemplate, username, "wrong-password-1");

        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(login.getBody()).containsEntry("error", "unauthorized");
        assertThat(items(get(
                restTemplate,
                "/api/v1/system/audit-logs?actor=" + username + "&action=AUTHENTICATION_FAILED&size=100",
                adminToken))).isEmpty();
        assertThat(items(get(
                restTemplate,
                "/api/v1/system/audit-logs?actor=" + username + "&action=LOGIN&size=100",
                adminToken))).anySatisfy(log -> assertThat(log)
                        .containsEntry("actor", username)
                        .containsEntry("action", "LOGIN")
                        .containsEntry("result", "failed"));
    }

    private ResponseEntity<String> probe(String path, String token, String requestId) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        if (requestId != null) {
            headers.set("X-Request-Id", requestId);
        }
        return restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    private List<Map<String, Object>> authFailureRows(String actor, String path) {
        return items(get(
                restTemplate,
                "/api/v1/system/audit-logs?actor=" + actor + "&action=AUTHENTICATION_FAILED&size=200",
                adminToken)).stream()
                .filter(row -> ("GET " + path).equals(row.get("resourceId")))
                .toList();
    }

    private String expiredToken(String subject) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("commonbase-test")
                .subject(subject)
                .issuedAt(now.minus(Duration.ofHours(2)))
                .expiresAt(now.minus(Duration.ofHours(1)))
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private static String tamper(String token) {
        int signatureStart = token.lastIndexOf('.') + 1;
        char first = token.charAt(signatureStart);
        char replacement = first == 'A' ? 'B' : 'A';
        return token.substring(0, signatureStart) + replacement + token.substring(signatureStart + 1);
    }
}
