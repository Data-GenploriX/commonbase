package io.github.datagenplorix.commonbase.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * Small HTTP/polling helpers shared by the scheduler integration tests, in
 * the same spirit as Phase 2's ApiTestSupport.
 */
final class SchedulerTestSupport {

    static final String ADMIN_USERNAME = "test-admin";
    static final String ADMIN_PASSWORD = "test-password";

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private SchedulerTestSupport() {
    }

    static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    static ResponseEntity<Map<String, Object>> login(
            TestRestTemplate rest, String username, String password) {
        return rest.exchange(
                "/api/v1/auth/login",
                HttpMethod.POST,
                jsonEntity(Map.of("username", username, "password", password), null),
                MAP_TYPE);
    }

    static String adminToken(TestRestTemplate rest) {
        return loginAndGetToken(rest, ADMIN_USERNAME, ADMIN_PASSWORD);
    }

    static String loginAndGetToken(TestRestTemplate rest, String username, String password) {
        ResponseEntity<Map<String, Object>> response = login(rest, username, password);
        assertThat(response.getStatusCode()).as("login for %s", username).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        Object token = response.getBody().get("token");
        assertThat(token).isInstanceOf(String.class);
        return (String) token;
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

    static ResponseEntity<Map<String, Object>> get(
            TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<>(authHeaders(token)), MAP_TYPE);
    }

    static ResponseEntity<Map<String, Object>> post(
            TestRestTemplate rest, String url, Object body, String token) {
        return rest.exchange(url, HttpMethod.POST, jsonEntity(body, token), MAP_TYPE);
    }

    static ResponseEntity<Map<String, Object>> put(
            TestRestTemplate rest, String url, Object body, String token) {
        return rest.exchange(url, HttpMethod.PUT, jsonEntity(body, token), MAP_TYPE);
    }

    static ResponseEntity<String> delete(
            TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.DELETE, new HttpEntity<>(authHeaders(token)), String.class);
    }

    static ResponseEntity<String> getRaw(
            TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<>(authHeaders(token)), String.class);
    }

    static Map<String, Object> taskPayload(String code, String handlerType, String cronExpression) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", "Task " + code);
        body.put("handlerType", handlerType);
        body.put("cronExpression", cronExpression);
        body.put("timezone", "Asia/Shanghai");
        body.put("params", new LinkedHashMap<>(Map.of("message", "hello")));
        body.put("enabled", true);
        body.put("timeoutSeconds", null);
        body.put("retryMaxAttempts", 1);
        body.put("retryBackoffSeconds", 60);
        body.put("concurrencyPolicy", "DISALLOW");
        body.put("misfirePolicy", "DO_NOTHING");
        return body;
    }

    /** Far-future cron used by tests that only need a valid enabled schedule. */
    static String farFutureCron() {
        return "0 15 10 1 1 ? 2099";
    }

    static long idOf(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getBody()).isNotNull();
        Object id = response.getBody().get("id");
        assertThat(id).isInstanceOf(Number.class);
        return ((Number) id).longValue();
    }

    static List<Map<String, Object>> items(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) response.getBody().get("items");
        assertThat(items).isNotNull();
        return items;
    }

    static long total(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getBody()).isNotNull();
        return ((Number) response.getBody().get("total")).longValue();
    }

    static String runId(Map<String, Object> run) {
        Object value = run.get("runId");
        assertThat(value).isInstanceOf(String.class);
        return (String) value;
    }

    static void await(String description, Duration timeout, Supplier<Boolean> condition) {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            if (Boolean.TRUE.equals(condition.get())) {
                return;
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for " + description, exception);
            }
        }
        throw new AssertionError("timed out waiting for " + description);
    }

    static long resourceId(TestRestTemplate rest, String adminToken, String code) {
        ResponseEntity<Map<String, Object>> response = get(
                rest, "/api/v1/system/resources/tree", adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        Long id = findResourceId((List<?>) response.getBody().get("items"), code);
        assertThat(id).as("resource with code %s", code).isNotNull();
        return id;
    }

    private static Long findResourceId(List<?> nodes, String code) {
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
}
