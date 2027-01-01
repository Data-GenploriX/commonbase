package io.github.datagenplorix.commonbase.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * Tiny HTTP helpers shared by the Phase 2 integration tests. Tests always talk
 * to the real REST layer; no service is bypassed except in the focused
 * RBAC/audit persistence tests.
 */
final class ApiTestSupport {

    static final String ADMIN_USERNAME = "test-admin";
    static final String ADMIN_PASSWORD = "test-password";

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private ApiTestSupport() {
    }

    static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    static ResponseEntity<Map<String, Object>> login(TestRestTemplate rest, String username, String password) {
        return rest.exchange(
                "/api/v1/auth/login",
                HttpMethod.POST,
                jsonEntity(Map.of("username", username, "password", password), null),
                MAP_TYPE);
    }

    static String loginAndGetToken(TestRestTemplate rest, String username, String password) {
        ResponseEntity<Map<String, Object>> response = login(rest, username, password);
        assertThat(response.getStatusCode()).as("login for %s", username).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        Object token = response.getBody().get("token");
        assertThat(token).isInstanceOf(String.class);
        return (String) token;
    }

    static String adminToken(TestRestTemplate rest) {
        return loginAndGetToken(rest, ADMIN_USERNAME, ADMIN_PASSWORD);
    }

    static HttpHeaders authHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return headers;
    }

    static HttpEntity<Object> jsonEntity(Object body, String token) {
        HttpHeaders headers = authHeaders(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }

    static ResponseEntity<Map<String, Object>> get(TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<>(authHeaders(token)), MAP_TYPE);
    }

    static ResponseEntity<Map<String, Object>> post(TestRestTemplate rest, String url, Object body, String token) {
        return rest.exchange(url, HttpMethod.POST, jsonEntity(body, token), MAP_TYPE);
    }

    static ResponseEntity<Map<String, Object>> put(TestRestTemplate rest, String url, Object body, String token) {
        return rest.exchange(url, HttpMethod.PUT, jsonEntity(body, token), MAP_TYPE);
    }

    static ResponseEntity<String> delete(TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.DELETE, new HttpEntity<>(authHeaders(token)), String.class);
    }

    static ResponseEntity<String> getRaw(TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<>(authHeaders(token)), String.class);
    }

    static long resourceId(TestRestTemplate rest, String adminToken, String code) {
        ResponseEntity<Map<String, Object>> response = get(rest, "/api/v1/system/resources/tree", adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        Long id = findResourceId((List<?>) response.getBody().get("items"), code);
        assertThat(id).as("resource with code %s", code).isNotNull();
        return id;
    }

    static Long findResourceId(List<?> nodes, String code) {
        if (nodes == null) {
            return null;
        }
        for (Object node : nodes) {
            Map<?, ?> map = (Map<?, ?>) node;
            if (code.equals(map.get("code"))) {
                return ((Number) map.get("id")).longValue();
            }
            Object children = map.get("children");
            if (children instanceof List<?> list) {
                Long found = findResourceId(list, code);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> items(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return (List<Map<String, Object>>) response.getBody().get("items");
    }

    static long idOf(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getBody()).isNotNull();
        Object id = response.getBody().get("id");
        assertThat(id).isInstanceOf(Number.class);
        return ((Number) id).longValue();
    }
}
