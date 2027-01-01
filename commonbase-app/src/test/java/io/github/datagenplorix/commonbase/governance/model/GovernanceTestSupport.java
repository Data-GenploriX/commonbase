package io.github.datagenplorix.commonbase.governance.model;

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
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * HTTP and JDBC fixtures shared by the Phase 4B integration tests. Fixtures are
 * plain rows in the shared V5 tables, so the tests do not depend on Phase 4A
 * Java classes; every fixture carries a random suffix and is removed again by
 * the tests that created it.
 */
public final class GovernanceTestSupport {

    public static final String ADMIN_USERNAME = "test-admin";
    public static final String ADMIN_PASSWORD = "test-password";

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private GovernanceTestSupport() {
    }

    public static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public static ResponseEntity<Map<String, Object>> login(
            TestRestTemplate rest, String username, String password) {
        return rest.exchange(
                "/api/v1/auth/login",
                HttpMethod.POST,
                jsonEntity(Map.of("username", username, "password", password), null),
                MAP_TYPE);
    }

    public static String loginAndGetToken(TestRestTemplate rest, String username, String password) {
        ResponseEntity<Map<String, Object>> response = login(rest, username, password);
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

    public static ResponseEntity<String> delete(
            TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.DELETE, new HttpEntity<>(authHeaders(token)), String.class);
    }

    public static ResponseEntity<String> getRaw(
            TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<>(authHeaders(token)), String.class);
    }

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

    // ------------------------------------------------------------------
    // JDBC fixtures for the shared V5 tables.
    // ------------------------------------------------------------------

    public static UUID insertPhysicalAsset(JdbcTemplate jdbcTemplate, String code, String name) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO gov_asset (id, asset_type, code, name, description, enabled, active,"
                        + " created_by, created_at, updated_by, updated_at)"
                        + " VALUES (?, 'PHYSICAL_TABLE', ?, ?, ?, TRUE, TRUE, 'test-fixture',"
                        + " CURRENT_TIMESTAMP, 'test-fixture', CURRENT_TIMESTAMP)",
                id,
                code,
                name,
                "Phase 4B test fixture");
        return id;
    }

    public static UUID insertColumn(
            JdbcTemplate jdbcTemplate, UUID assetId, String name, String physicalName, int ordinalPosition) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO gov_column (id, asset_id, name, physical_name, ordinal_position, data_type,"
                        + " nullable, active, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, 'BIGINT', TRUE, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                id,
                assetId,
                name,
                physicalName,
                ordinalPosition);
        return id;
    }

    public static long insertDataSource(JdbcTemplate jdbcTemplate, String code) {
        Long id = jdbcTemplate.queryForObject(
                "INSERT INTO gov_data_source (code, name, source_type, jdbc_url, username, password_cipher,"
                        + " enabled, created_by, created_at, updated_by, updated_at)"
                        + " VALUES (?, ?, 'POSTGRESQL', 'jdbc:postgresql://postgres:5432/commonbase',"
                        + " 'commonbase', 'v1:test-only-cipher', TRUE, 'test-fixture', CURRENT_TIMESTAMP,"
                        + " 'test-fixture', CURRENT_TIMESTAMP) RETURNING id",
                Long.class,
                code,
                "Fixture " + code);
        if (id == null) {
            throw new IllegalStateException("data source insert did not return an id");
        }
        return id;
    }

    public static void cleanupAsset(JdbcTemplate jdbcTemplate, UUID assetId) {
        jdbcTemplate.update(
                "DELETE FROM gov_quality_rule WHERE asset_id = ?"
                        + " OR column_id IN (SELECT id FROM gov_column WHERE asset_id = ?)",
                assetId,
                assetId);
        jdbcTemplate.update(
                "DELETE FROM gov_lineage_edge"
                        + " WHERE (source_type = 'ASSET' AND source_id = ?)"
                        + " OR (target_type = 'ASSET' AND target_id = ?)"
                        + " OR (source_type = 'COLUMN' AND source_id IN (SELECT id FROM gov_column WHERE asset_id = ?))"
                        + " OR (target_type = 'COLUMN' AND target_id IN (SELECT id FROM gov_column WHERE asset_id = ?))",
                assetId,
                assetId,
                assetId,
                assetId);
        jdbcTemplate.update(
                "DELETE FROM gov_classification_assignment"
                        + " WHERE (target_type = 'ASSET' AND target_id = ?)"
                        + " OR (target_type = 'COLUMN' AND target_id IN (SELECT id FROM gov_column WHERE asset_id = ?))",
                assetId,
                assetId);
        jdbcTemplate.update("DELETE FROM gov_column WHERE asset_id = ?", assetId);
        jdbcTemplate.update("DELETE FROM gov_asset WHERE id = ?", assetId);
    }

    public static void cleanupDataSource(JdbcTemplate jdbcTemplate, long id) {
        jdbcTemplate.update("DELETE FROM gov_data_source WHERE id = ?", id);
    }

    public static void cleanupAudit(JdbcTemplate jdbcTemplate, String resourceType, String resourceId) {
        jdbcTemplate.update(
                "DELETE FROM audit_log WHERE resource_type = ? AND resource_id = ?",
                resourceType,
                resourceId);
    }

    public static void cleanupAuditForActor(JdbcTemplate jdbcTemplate, String actor) {
        jdbcTemplate.update("DELETE FROM audit_log WHERE actor = ?", actor);
    }

    public static long count(JdbcTemplate jdbcTemplate, String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }
}
