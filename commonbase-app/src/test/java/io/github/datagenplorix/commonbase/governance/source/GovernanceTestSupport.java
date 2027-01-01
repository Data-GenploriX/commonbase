package io.github.datagenplorix.commonbase.governance.source;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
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
 * HTTP, RBAC and cleanup helpers shared by the governance tests, in the same
 * spirit as the Phase 2/3 test support classes.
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

    public static String adminToken(TestRestTemplate rest) {
        return loginAndGetToken(rest, ADMIN_USERNAME, ADMIN_PASSWORD);
    }

    public static String loginAndGetToken(TestRestTemplate rest, String username, String password) {
        ResponseEntity<Map<String, Object>> response = login(rest, username, password);
        assertThat(response.getStatusCode()).as("login for %s", username).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        Object token = response.getBody().get("token");
        assertThat(token).isInstanceOf(String.class);
        return (String) token;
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

    public static long resourceId(TestRestTemplate rest, String adminToken, String code) {
        ResponseEntity<Map<String, Object>> response =
                get(rest, "/api/v1/system/resources/tree", adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        Long id = findResourceId((List<?>) response.getBody().get("items"), code);
        assertThat(id).as("resource with code %s", code).isNotNull();
        return id;
    }

    public static Long findResourceId(List<?> nodes, String code) {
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

    public static long createRole(
            TestRestTemplate rest, String adminToken, String prefix, List<Long> resourceIds) {
        String roleCode = unique(prefix).replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> roleResponse = post(
                rest,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "Governance " + roleCode, "enabled", true),
                adminToken);
        assertThat(roleResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long roleId = idOf(roleResponse);
        if (!resourceIds.isEmpty()) {
            ResponseEntity<Map<String, Object>> assigned = put(
                    rest,
                    "/api/v1/system/roles/" + roleId + "/resources",
                    Map.of("resourceIds", resourceIds),
                    adminToken);
            assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        return roleId;
    }

    public static long createUser(
            TestRestTemplate rest,
            String adminToken,
            String username,
            String password,
            List<Long> roleIds) {
        ResponseEntity<Map<String, Object>> userResponse = post(
                rest,
                "/api/v1/system/users",
                Map.of(
                        "username", username,
                        "password", password,
                        "displayName", "Governance Test User",
                        "enabled", true,
                        "roleIds", roleIds),
                adminToken);
        assertThat(userResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return idOf(userResponse);
    }

    /**
     * Removes only the users/roles created by a test (and their audit rows).
     */
    public static void cleanupUsersAndRoles(
            JdbcTemplate jdbcTemplate,
            List<Long> userIds,
            List<String> usernames,
            List<Long> roleIds) {
        for (String username : usernames) {
            jdbcTemplate.update("delete from audit_log where actor = ?", username);
        }
        for (Long userId : userIds) {
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'user' and resource_id = ?",
                    String.valueOf(userId));
            jdbcTemplate.update("delete from sys_user where id = ?", userId);
        }
        for (Long roleId : roleIds) {
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'role' and resource_id = ?",
                    String.valueOf(roleId));
            jdbcTemplate.update("delete from sys_role where id = ?", roleId);
        }
    }

    /**
     * Removes a data source created by a test together with its synced assets,
     * columns, indexes, assignments, sync runs and audit rows.
     */
    public static void cleanupSource(JdbcTemplate jdbcTemplate, long sourceId) {
        List<String> assetIds = jdbcTemplate.queryForList(
                "select id::text from gov_asset where source_id = ?", String.class, sourceId);
        List<String> columnIds = jdbcTemplate.queryForList(
                "select c.id::text from gov_column c join gov_asset a on a.id = c.asset_id "
                        + "where a.source_id = ?",
                String.class,
                sourceId);
        for (String assetId : assetIds) {
            jdbcTemplate.update(
                    "delete from gov_classification_assignment where target_type = 'ASSET' and target_id = ?::uuid",
                    assetId);
            jdbcTemplate.update(
                    "delete from gov_asset_index where asset_id = ?::uuid", assetId);
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'classification' and resource_id = ?",
                    assetId);
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'asset' and resource_id = ?", assetId);
        }
        for (String columnId : columnIds) {
            jdbcTemplate.update(
                    "delete from gov_classification_assignment where target_type = 'COLUMN' and target_id = ?::uuid",
                    columnId);
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'classification' and resource_id = ?",
                    columnId);
        }
        jdbcTemplate.update(
                "delete from gov_column where asset_id in (select id from gov_asset where source_id = ?)",
                sourceId);
        jdbcTemplate.update("delete from gov_asset where source_id = ?", sourceId);
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'data_source' and resource_id = ?",
                String.valueOf(sourceId));
        jdbcTemplate.update("delete from gov_metadata_sync_run where source_id = ?", sourceId);
        jdbcTemplate.update("delete from gov_data_source where id = ?", sourceId);
    }

    /**
     * Removes a classification created by a test together with any remaining
     * assignments and audit rows.
     */
    public static void cleanupClassification(JdbcTemplate jdbcTemplate, long classificationId) {
        jdbcTemplate.update(
                "delete from gov_classification_assignment where classification_id = ?", classificationId);
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'classification' and resource_id = ?",
                String.valueOf(classificationId));
        jdbcTemplate.update("delete from gov_classification where id = ?", classificationId);
    }
}
