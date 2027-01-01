package io.github.datagenplorix.commonbase.market;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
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
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * HTTP, JSON and JDBC cleanup helpers for the Phase 8 market tests. Tests
 * always talk to the real REST layer; fixtures only use JDBC for real
 * PostgreSQL source objects, data policies, grants' time travel and cleanup.
 */
public final class MarketTestSupport {

    public static final String ADMIN_USERNAME = "test-admin";
    public static final String ADMIN_PASSWORD = "test-password";
    public static final String USER_PASSWORD = "market-test-password";

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private MarketTestSupport() {
    }

    public static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    // ------------------------------------------------------------------
    // HTTP helpers
    // ------------------------------------------------------------------

    public static String loginAndGetToken(TestRestTemplate rest, String username, String password) {
        ResponseEntity<Map<String, Object>> response = rest.exchange(
                "/api/v1/auth/login",
                HttpMethod.POST,
                jsonEntity(Map.of("username", username, "password", password), null),
                MAP_TYPE);
        assertThat(response.getStatusCode()).as("login for %s", username).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        Object token = response.getBody().get("token");
        assertThat(token).isInstanceOf(String.class);
        return (String) token;
    }

    public static String adminToken(TestRestTemplate rest) {
        return loginAndGetToken(rest, ADMIN_USERNAME, ADMIN_PASSWORD);
    }

    public static HttpHeaders authHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return headers;
    }

    public static HttpEntity<Object> jsonEntity(Object body, String token) {
        HttpHeaders headers = authHeaders(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }

    public static ResponseEntity<Map<String, Object>> get(
            TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<>(authHeaders(token)), MAP_TYPE);
    }

    public static ResponseEntity<Map<String, Object>> post(
            TestRestTemplate rest, String url, Object body, String token) {
        return rest.exchange(url, HttpMethod.POST, jsonEntity(body, token), MAP_TYPE);
    }

    public static ResponseEntity<Map<String, Object>> put(
            TestRestTemplate rest, String url, Object body, String token) {
        return rest.exchange(url, HttpMethod.PUT, jsonEntity(body, token), MAP_TYPE);
    }

    public static ResponseEntity<byte[]> postForBytes(
            TestRestTemplate rest, String url, Object body, String token) {
        return rest.exchange(url, HttpMethod.POST, jsonEntity(body, token), byte[].class);
    }

    public static ResponseEntity<String> getRaw(TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<>(authHeaders(token)), String.class);
    }

    // ------------------------------------------------------------------
    // Response helpers
    // ------------------------------------------------------------------

    public static long idOf(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getBody()).isNotNull();
        Object id = response.getBody().get("id");
        assertThat(id).isInstanceOf(Number.class);
        return ((Number) id).longValue();
    }

    public static String stringOf(ResponseEntity<Map<String, Object>> response, String field) {
        assertThat(response.getBody()).isNotNull();
        Object value = response.getBody().get(field);
        assertThat(value).as("field %s", field).isInstanceOf(String.class);
        return (String) value;
    }

    public static UUID uuidOf(ResponseEntity<Map<String, Object>> response, String field) {
        return UUID.fromString(stringOf(response, field));
    }

    public static UUID nullableUuidOf(ResponseEntity<Map<String, Object>> response, String field) {
        assertThat(response.getBody()).isNotNull();
        Object value = response.getBody().get(field);
        if (value == null) {
            return null;
        }
        assertThat(value).isInstanceOf(String.class);
        return UUID.fromString((String) value);
    }

    public static List<Map<String, Object>> items(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) response.getBody().get("items");
        assertThat(items).isNotNull();
        return items;
    }

    public static long total(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getBody()).isNotNull();
        Object total = response.getBody().get("total");
        assertThat(total).isInstanceOf(Number.class);
        return ((Number) total).longValue();
    }

    public static List<?> listOf(Map<String, Object> body, String field) {
        Object value = body.get(field);
        assertThat(value).as("field %s", field).isInstanceOf(List.class);
        return (List<?>) value;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asMap(Object value) {
        assertThat(value).isInstanceOf(Map.class);
        return (Map<String, Object>) value;
    }

    public static void assertError(
            ResponseEntity<Map<String, Object>> response, HttpStatus status, String error) {
        assertThat(response.getStatusCode()).as("body: %s", response.getBody()).isEqualTo(status);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody())
                .containsEntry("error", error)
                .containsKey("message");
        Object message = response.getBody().get("message");
        assertThat(message).isInstanceOf(String.class);
        assertThat((String) message).isNotBlank();
    }

    public static List<Map<String, Object>> auditRows(JdbcTemplate jdbcTemplate, String actor) {
        return jdbcTemplate.queryForList(
                "select actor, action, result, resource_type, resource_id, detail"
                        + " from audit_log where actor = ? order by id",
                actor);
    }

    public static List<Map<String, Object>> auditRows(
            JdbcTemplate jdbcTemplate, String actor, String action, String result) {
        return auditRows(jdbcTemplate, actor).stream()
                .filter(row -> action.equals(row.get("action")) && result.equals(row.get("result")))
                .toList();
    }

    public static long count(JdbcTemplate jdbcTemplate, String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    public static Map<String, Object> mapOf(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < keyValues.length; index += 2) {
            map.put(String.valueOf(keyValues[index]), keyValues[index + 1]);
        }
        return map;
    }

    // ------------------------------------------------------------------
    // Cleanup
    // ------------------------------------------------------------------

    /**
     * Removes one product with all versions, applications, grants and their
     * audit rows. Only rows owned by the given product ID are touched.
     */
    public static void cleanupProduct(JdbcTemplate jdbcTemplate, UUID productId) {
        if (productId == null) {
            return;
        }
        List<String> grantIds = jdbcTemplate.queryForList(
                "select id::text from mkt_product_grant where product_id = ?", String.class, productId);
        List<String> applicationIds = jdbcTemplate.queryForList(
                "select id::text from mkt_product_application where product_id = ?", String.class, productId);
        jdbcTemplate.update("delete from mkt_product_grant where product_id = ?", productId);
        jdbcTemplate.update("delete from mkt_product_application where product_id = ?", productId);
        jdbcTemplate.update("delete from mkt_product_version where product_id = ?", productId);
        jdbcTemplate.update("delete from mkt_product where id = ?", productId);
        for (String grantId : grantIds) {
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'grant' and resource_id = ?", grantId);
        }
        for (String applicationId : applicationIds) {
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'application' and resource_id = ?",
                    applicationId);
        }
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'product' and resource_id = ?",
                productId.toString());
    }
}
