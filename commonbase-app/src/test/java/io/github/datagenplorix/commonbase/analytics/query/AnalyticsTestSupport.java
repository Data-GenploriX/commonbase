package io.github.datagenplorix.commonbase.analytics.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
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

import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;

/**
 * HTTP, RBAC, JDBC fixture and cleanup helpers shared by the Phase 6A
 * analytics tests. Every helper creates rows with unique codes/usernames and
 * only removes rows owned by the test; shared infrastructure is never deleted.
 */
public final class AnalyticsTestSupport {

    public static final String ADMIN_USERNAME = "test-admin";
    public static final String ADMIN_PASSWORD = "test-password";
    public static final String USER_PASSWORD = "analytics-test-password";

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private AnalyticsTestSupport() {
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

    public static ResponseEntity<String> delete(
            TestRestTemplate rest, String url, String token) {
        return rest.exchange(url, HttpMethod.DELETE, new HttpEntity<>(authHeaders(token)), String.class);
    }

    public static ResponseEntity<byte[]> postForBytes(
            TestRestTemplate rest, String url, Object body, String token) {
        return rest.exchange(url, HttpMethod.POST, jsonEntity(body, token), byte[].class);
    }

    public static ResponseEntity<String> getRaw(
            TestRestTemplate rest, String url, String token) {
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

    public static void assertError(ResponseEntity<Map<String, Object>> response, HttpStatus status, String error) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody())
                .containsEntry("error", error)
                .containsKey("message");
        Object message = response.getBody().get("message");
        assertThat(message).isInstanceOf(String.class);
        assertThat((String) message).isNotBlank();
    }

    // ------------------------------------------------------------------
    // JDBC fixtures for governance/analytics tables
    // ------------------------------------------------------------------

    public static long insertDataSource(
            JdbcTemplate jdbcTemplate,
            PasswordCipher passwordCipher,
            String jdbcUrl,
            String username,
            String password) {
        String code = unique("ana-src");
        Long id = jdbcTemplate.queryForObject(
                "insert into gov_data_source "
                        + "(code, name, source_type, jdbc_url, username, password_cipher, description, enabled, "
                        + "created_by, updated_by) "
                        + "values (?, ?, 'POSTGRESQL', ?, ?, ?, ?, true, 'analytics-test', 'analytics-test') "
                        + "returning id",
                Long.class,
                code,
                "Analytics test source " + code,
                jdbcUrl,
                username,
                passwordCipher.encrypt(password),
                "Phase 6 analytics test data source");
        if (id == null) {
            throw new IllegalStateException("failed to create analytics test data source");
        }
        return id;
    }

    public static UUID insertPhysicalAsset(
            JdbcTemplate jdbcTemplate,
            long sourceId,
            String assetType,
            String codePrefix,
            String schemaName,
            String physicalName) {
        UUID id = UUID.randomUUID();
        String code = unique(codePrefix);
        jdbcTemplate.update(
                "insert into gov_asset (id, asset_type, code, name, description, source_id, schema_name, "
                        + "physical_name, enabled, active, version, created_by, created_at, updated_by, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, true, true, 0, 'analytics-test', current_timestamp, "
                        + "'analytics-test', current_timestamp)",
                id,
                assetType,
                code,
                physicalName,
                "Phase 6 analytics test asset",
                sourceId,
                schemaName,
                physicalName);
        return id;
    }

    public static UUID insertLogicalAsset(
            JdbcTemplate jdbcTemplate, String assetType, String codePrefix, String name) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into gov_asset (id, asset_type, code, name, description, enabled, active, version, "
                        + "created_by, created_at, updated_by, updated_at) "
                        + "values (?, ?, ?, ?, ?, true, true, 0, 'analytics-test', current_timestamp, "
                        + "'analytics-test', current_timestamp)",
                id,
                assetType,
                unique(codePrefix),
                name,
                "Phase 6 analytics test governance definition");
        return id;
    }

    public static UUID insertColumn(
            JdbcTemplate jdbcTemplate,
            UUID assetId,
            String name,
            String physicalName,
            String dataType,
            int ordinalPosition,
            boolean active) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into gov_column (id, asset_id, name, physical_name, ordinal_position, data_type, "
                        + "nullable, active, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, true, ?, current_timestamp, current_timestamp)",
                id,
                assetId,
                name,
                physicalName,
                ordinalPosition,
                dataType,
                active);
        return id;
    }

    public static long insertPolicy(
            JdbcTemplate jdbcTemplate,
            String subjectType,
            String subjectId,
            String resourceType,
            String resourceId,
            String action,
            String effect,
            String maskType) {
        Long id = jdbcTemplate.queryForObject(
                "insert into data_permission_policy "
                        + "(subject_type, subject_id, resource_type, resource_id, action, effect, mask_type, "
                        + "enabled, created_by, updated_by) "
                        + "values (?, ?, ?, ?, ?, ?, ?, true, 'analytics-test', 'analytics-test') returning id",
                Long.class,
                subjectType,
                subjectId,
                resourceType,
                resourceId,
                action,
                effect,
                maskType);
        if (id == null) {
            throw new IllegalStateException("failed to create analytics test policy");
        }
        return id;
    }

    public static void deletePolicy(JdbcTemplate jdbcTemplate, long policyId) {
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'data_policy' and resource_id = ?",
                String.valueOf(policyId));
        jdbcTemplate.update("delete from data_permission_policy where id = ?", policyId);
    }

    // ------------------------------------------------------------------
    // RBAC helpers (real system APIs, real JWT login)
    // ------------------------------------------------------------------

    public static long resourceId(TestRestTemplate rest, String adminToken, String code) {
        ResponseEntity<Map<String, Object>> response =
                get(rest, "/api/v1/system/resources/tree", adminToken);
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

    /**
     * Creates a role holding exactly the given API permission codes (and
     * assigns them through the real role resource endpoint).
     */
    public static long createRole(
            TestRestTemplate rest, String adminToken, String... resourceCodes) {
        List<Long> resourceIds = new ArrayList<>();
        for (String code : resourceCodes) {
            resourceIds.add(resourceId(rest, adminToken, code));
        }
        String roleCode = unique("ANA_ROLE").replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> created = post(
                rest,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "Analytics " + roleCode, "enabled", true),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long roleId = idOf(created);
        ResponseEntity<Map<String, Object>> assigned = put(
                rest,
                "/api/v1/system/roles/" + roleId + "/resources",
                Map.of("resourceIds", resourceIds),
                adminToken);
        assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);
        return roleId;
    }

    public static long createUser(
            TestRestTemplate rest,
            String adminToken,
            String username,
            String password,
            long roleId) {
        ResponseEntity<Map<String, Object>> created = post(
                rest,
                "/api/v1/system/users",
                Map.of(
                        "username", username,
                        "password", password,
                        "displayName", "Analytics Test User",
                        "enabled", true,
                        "roleIds", List.of(roleId)),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return idOf(created);
    }

    // ------------------------------------------------------------------
    // Cleanup
    // ------------------------------------------------------------------

    /**
     * Removes one analytics dataset and its fields/templates, widgets/cubes
     * referencing it (only test data) and the related audit rows.
     */
    public static void cleanupDataset(JdbcTemplate jdbcTemplate, UUID datasetId) {
        String datasetText = datasetId.toString();
        List<String> templateIds = jdbcTemplate.queryForList(
                "select id::text from ana_query_template where dataset_id = ?",
                String.class,
                datasetId);
        List<String> cubeIds = jdbcTemplate.queryForList(
                "select id::text from ana_cube where dataset_id = ?",
                String.class,
                datasetId);
        for (String cubeId : cubeIds) {
            jdbcTemplate.update("delete from ana_widget where cube_id = ?::uuid", cubeId);
            jdbcTemplate.update("delete from ana_cube_dimension where cube_id = ?::uuid", cubeId);
            jdbcTemplate.update("delete from ana_cube_measure where cube_id = ?::uuid", cubeId);
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'cube' and resource_id = ?", cubeId);
            jdbcTemplate.update("delete from ana_cube where id = ?::uuid", cubeId);
        }
        jdbcTemplate.update("delete from ana_query_template where dataset_id = ?", datasetId);
        jdbcTemplate.update("delete from ana_dataset_field where dataset_id = ?", datasetId);
        jdbcTemplate.update("delete from ana_dataset where id = ?", datasetId);
        for (String templateId : templateIds) {
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'query_template' and resource_id = ?",
                    templateId);
        }
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'dataset' and resource_id = ?", datasetText);
    }

    /**
     * Removes a test data source together with synced assets/columns, any
     * analytics datasets that still reference those assets, sync runs and
     * related audit rows.
     */
    public static void cleanupSource(JdbcTemplate jdbcTemplate, long sourceId) {
        List<String> datasetIds = jdbcTemplate.queryForList(
                "select distinct d.id::text from ana_dataset d join gov_asset a on a.id = d.asset_id "
                        + "where a.source_id = ?",
                String.class,
                sourceId);
        for (String datasetId : datasetIds) {
            cleanupDataset(jdbcTemplate, UUID.fromString(datasetId));
        }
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
            jdbcTemplate.update("delete from gov_asset_index where asset_id = ?::uuid", assetId);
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
     * Removes test-created users/roles and their audit rows. Created roles are
     * only attached to the test users, so deleting the user/role is safe.
     */
    public static void cleanupUserAndRole(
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

    public static long count(JdbcTemplate jdbcTemplate, String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    public static List<Map<String, Object>> auditRows(JdbcTemplate jdbcTemplate, String actor) {
        return jdbcTemplate.queryForList(
                "select actor, action, result, resource_type, resource_id, detail "
                        + "from audit_log where actor = ? order by id",
                actor);
    }

    public static Map<String, Object> singleAudit(
            JdbcTemplate jdbcTemplate, String actor, String action, String result) {
        List<Map<String, Object>> rows = auditRows(jdbcTemplate, actor).stream()
                .filter(row -> action.equals(row.get("action")) && result.equals(row.get("result")))
                .toList();
        assertThat(rows).as("audit %s/%s for %s", action, result, actor).hasSize(1);
        return rows.get(0);
    }

    public static List<Map<String, Object>> auditRows(
            JdbcTemplate jdbcTemplate, String actor, String action, String result) {
        return auditRows(jdbcTemplate, actor).stream()
                .filter(row -> action.equals(row.get("action")) && result.equals(row.get("result")))
                .toList();
    }

    public static Map<String, Object> mapOf(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < keyValues.length; index += 2) {
            map.put(String.valueOf(keyValues[index]), keyValues[index + 1]);
        }
        return map;
    }
}
