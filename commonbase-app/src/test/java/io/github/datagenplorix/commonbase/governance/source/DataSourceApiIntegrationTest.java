package io.github.datagenplorix.commonbase.governance.source;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupUsersAndRoles;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.createRole;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.createUser;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.delete;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.getRaw;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.resourceId;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.governance.metadata.SampleMetadataSchema;

/**
 * Data source API coverage: CRUD, AES-GCM password storage (never echoed),
 * validation, connection test, schema discovery, sync failure recording,
 * delete protection, permissions and audit.
 */
@GovernanceIntegrationTest
class DataSourceApiIntegrationTest extends GovernanceApiTestBase {

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    @Autowired
    private PasswordCipher passwordCipher;

    private final List<Long> createdSourceIds = new ArrayList<>();
    private final List<Long> createdRoleIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<String> createdUsernames = new ArrayList<>();
    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        SampleMetadataSchema.create(jdbcTemplate);
    }

    @AfterEach
    void tearDown() {
        for (Long sourceId : createdSourceIds) {
            cleanupSource(jdbcTemplate, sourceId);
        }
        createdSourceIds.clear();
        SampleMetadataSchema.drop(jdbcTemplate);
        cleanupUsersAndRoles(jdbcTemplate, createdUserIds, createdUsernames, createdRoleIds);
        createdSourceIds.clear();
        createdRoleIds.clear();
        createdUserIds.clear();
        createdUsernames.clear();
    }

    @Test
    void unauthenticatedRequestsReturn401AndPermissionlessUsersGet403() {
        for (String url : List.of(
                "/api/v1/governance/source-types",
                "/api/v1/governance/data-sources",
                "/api/v1/governance/data-sources/1",
                "/api/v1/governance/assets",
                "/api/v1/governance/classifications")) {
            ResponseEntity<Map<String, Object>> response = get(restTemplate, url, null);
            assertThat(response.getStatusCode()).as("unauthenticated GET %s", url)
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(response.getBody()).containsEntry("error", "unauthorized");
        }
        long sourceId = createSource(unique("gov-src"), testJdbcUrl, testDbPassword);
        long readResourceId = resourceId(restTemplate, adminToken, "governance:source:read");
        long roleId = createRole(restTemplate, adminToken, "GOV_READ", List.of(readResourceId));
        createdRoleIds.add(roleId);
        String username = unique("gov-reader");
        String password = "reader-pass-123";
        createdUserIds.add(createUser(restTemplate, adminToken, username, password, List.of(roleId)));
        createdUsernames.add(username);
        String readerToken = loginAndGetToken(restTemplate, username, password);

        assertThat(get(restTemplate, "/api/v1/governance/source-types", readerToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/governance/data-sources", readerToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/governance/data-sources/" + sourceId, readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/governance/data-sources/" + sourceId + "/schemas", readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/governance/data-sources/" + sourceId + "/sync-runs", readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(post(restTemplate, "/api/v1/governance/data-sources",
                sourcePayload(unique("gov-denied"), testJdbcUrl, "x-pass-123"), readerToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(put(restTemplate, "/api/v1/governance/data-sources/" + sourceId,
                updatePayload(testJdbcUrl, null, true), readerToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(delete(restTemplate, "/api/v1/governance/data-sources/" + sourceId, readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(restTemplate, "/api/v1/governance/data-sources/" + sourceId + "/test", Map.of(), readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(restTemplate, "/api/v1/governance/data-sources/" + sourceId + "/sync", Map.of(), readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        long noPermRoleId = createRole(restTemplate, adminToken, "GOV_NONE", List.of());
        createdRoleIds.add(noPermRoleId);
        String noPermUsername = unique("gov-noperm");
        String noPermPassword = "noperm-pass-123";
        createdUserIds.add(createUser(
                restTemplate, adminToken, noPermUsername, noPermPassword, List.of(noPermRoleId)));
        createdUsernames.add(noPermUsername);
        String noPermToken = loginAndGetToken(restTemplate, noPermUsername, noPermPassword);
        for (String url : List.of(
                "/api/v1/governance/source-types",
                "/api/v1/governance/data-sources",
                "/api/v1/governance/assets",
                "/api/v1/governance/classifications")) {
            ResponseEntity<Map<String, Object>> response = get(restTemplate, url, noPermToken);
            assertThat(response.getStatusCode()).as("GET %s without permission", url)
                    .isEqualTo(HttpStatus.FORBIDDEN);
        }
    }

    @Test
    void crudEncryptsPasswordNeverEchoesItAndAudits() {
        String code = unique("gov-src");
        String plaintext = "S3cret-Passw0rd-XYZ";
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/data-sources",
                sourcePayload(code, testJdbcUrl, plaintext),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = idOf(created);
        createdSourceIds.add(id);
        Map<String, Object> body = created.getBody();
        assertThat(body).containsEntry("code", code)
                .containsEntry("sourceType", "POSTGRESQL")
                .containsEntry("jdbcUrl", testJdbcUrl)
                .containsEntry("username", testDbUsername)
                .containsEntry("hasPassword", true)
                .containsEntry("description", "演示数据源")
                .containsEntry("enabled", true);
        assertThat(body.get("lastSyncAt")).isNull();
        assertThat(body.get("lastSyncStatus")).isNull();
        assertThat(body.get("lastSyncMessage")).isNull();
        assertThat(body.get("createdAt")).isNotNull();
        assertThat(body.get("updatedAt")).isNotNull();
        assertThat(body).doesNotContainKey("password");
        assertThat(body).doesNotContainKey("passwordCipher");
        assertThat(body).doesNotContainKey("password_cipher");

        String raw = getRaw(restTemplate, "/api/v1/governance/data-sources/" + id, adminToken).getBody();
        assertThat(raw).doesNotContain(plaintext).doesNotContain("password_cipher").doesNotContain("v1:");

        String cipher = jdbcTemplate.queryForObject(
                "select password_cipher from gov_data_source where id = ?", String.class, id);
        assertThat(cipher).startsWith("v1:").doesNotContain(plaintext);
        assertThat(passwordCipher.decrypt(cipher)).isEqualTo(plaintext);

        ResponseEntity<Map<String, Object>> filtered = get(
                restTemplate,
                "/api/v1/governance/data-sources?keyword=" + code
                        + "&sourceType=POSTGRESQL&enabled=true&page=1&size=10",
                adminToken);
        assertThat(filtered.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(filtered.getBody()).containsEntry("page", 1).containsEntry("size", 10);
        List<Map<String, Object>> items = items(filtered);
        assertThat(items).anySatisfy(item -> assertThat(((Number) item.get("id")).longValue()).isEqualTo(id));

        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/governance/data-sources/" + id,
                updatePayload(testJdbcUrl, null, false),
                adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("name", "更新后的名称")
                .containsEntry("description", "更新后的描述")
                .containsEntry("enabled", false)
                .containsEntry("hasPassword", true)
                .containsEntry("code", code);
        String unchangedCipher = jdbcTemplate.queryForObject(
                "select password_cipher from gov_data_source where id = ?", String.class, id);
        assertThat(unchangedCipher).isEqualTo(cipher);

        // Must be distinct from both the database username and the real test
        // database password so the "never echoed" assertion remains meaningful
        // even when CI configures equal username/password values.
        String newPassword = "changed-test-password-123";
        ResponseEntity<Map<String, Object>> updatedWithPassword = put(
                restTemplate,
                "/api/v1/governance/data-sources/" + id,
                updatePayload(testJdbcUrl, newPassword, true),
                adminToken);
        assertThat(updatedWithPassword.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updatedWithPassword.getBody()).containsEntry("enabled", true);
        String newCipher = jdbcTemplate.queryForObject(
                "select password_cipher from gov_data_source where id = ?", String.class, id);
        assertThat(newCipher).isNotEqualTo(cipher).doesNotContain(newPassword);
        assertThat(passwordCipher.decrypt(newCipher)).isEqualTo(newPassword);
        assertThat(getRaw(restTemplate, "/api/v1/governance/data-sources/" + id, adminToken).getBody())
                .doesNotContain(newPassword);

        ResponseEntity<Map<String, Object>> restoredPassword = put(
                restTemplate,
                "/api/v1/governance/data-sources/" + id,
                updatePayload(testJdbcUrl, testDbPassword, true),
                adminToken);
        assertThat(restoredPassword.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map<String, Object>> tested = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + id + "/test",
                Map.of(),
                adminToken);
        assertThat(tested.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(tested.getBody()).containsEntry("success", true);
        assertThat(tested.getBody().get("latencyMs")).isInstanceOf(Number.class);
        assertThat(((Number) tested.getBody().get("latencyMs")).longValue()).isGreaterThanOrEqualTo(0L);
        assertThat(tested.getBody().get("message")).isInstanceOf(String.class);

        ResponseEntity<Map<String, Object>> sourceTypes =
                get(restTemplate, "/api/v1/governance/source-types", adminToken);
        assertThat(sourceTypes.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> types = items(sourceTypes);
        assertThat(types).anySatisfy(type -> {
            assertThat(type).containsEntry("sourceType", "POSTGRESQL");
            assertThat(type).containsEntry("label", "PostgreSQL");
            assertThat(castList(type.get("capabilities"))).contains("TABLES", "COLUMNS", "COMMENTS");
        });
        assertThat(types).anySatisfy(type -> assertThat(type).containsEntry("sourceType", "MYSQL"));

        ResponseEntity<Map<String, Object>> schemas = get(
                restTemplate,
                "/api/v1/governance/data-sources/" + id + "/schemas",
                adminToken);
        assertThat(schemas.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<String> schemaItems = castList(schemas.getBody().get("items"));
        assertThat(schemaItems).contains(SampleMetadataSchema.SCHEMA)
                .doesNotContain("pg_catalog", "information_schema");

        List<Map<String, Object>> audits = jdbcTemplate.queryForList(
                "select action, result, detail from audit_log "
                        + "where actor = ? and resource_type = 'data_source' and resource_id = ?",
                GovernanceTestSupport.ADMIN_USERNAME,
                String.valueOf(id));
        List<String> actions = audits.stream().map(row -> (String) row.get("action")).toList();
        assertThat(actions).contains(
                "GOV_DATA_SOURCE_CREATE", "GOV_DATA_SOURCE_UPDATE", "GOV_DATA_SOURCE_TEST");
        for (Map<String, Object> audit : audits) {
            String detail = audit.get("detail") == null ? "" : audit.get("detail").toString();
            assertThat(detail).doesNotContain(plaintext).doesNotContain(newPassword).doesNotContain("v1:");
        }
        Long leaked = jdbcTemplate.queryForObject(
                "select count(*) from audit_log where detail like ?",
                Long.class,
                "%" + plaintext + "%");
        assertThat(leaked).isZero();

        assertThat(delete(restTemplate, "/api/v1/governance/data-sources/" + id, adminToken).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(get(restTemplate, "/api/v1/governance/data-sources/" + id, adminToken).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        Long deleteAudits = jdbcTemplate.queryForObject(
                "select count(*) from audit_log where resource_type = 'data_source' and resource_id = ? "
                        + "and action = 'GOV_DATA_SOURCE_DELETE' and actor = ?",
                Long.class,
                String.valueOf(id),
                GovernanceTestSupport.ADMIN_USERNAME);
        assertThat(deleteAudits).isEqualTo(1L);
    }

    @Test
    void validationRejectsMalformedRequests() {
        String code = unique("gov-src");
        long id = createSource(code, testJdbcUrl, "valid-pass-123");

        Map<String, Object> duplicate = post(
                restTemplate,
                "/api/v1/governance/data-sources",
                sourcePayload(code, testJdbcUrl, "other-pass-123"),
                adminToken).getBody();
        assertThat(duplicate).containsEntry("error", "conflict");

        ResponseEntity<Map<String, Object>> wrongScheme = post(
                restTemplate,
                "/api/v1/governance/data-sources",
                sourcePayload(unique("gov-bad"), "jdbc:mysql://postgres:3306/commonbase", "x-pass-123"),
                adminToken);
        assertThat(wrongScheme.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(wrongScheme.getBody()).containsEntry("error", "bad_request");

        ResponseEntity<Map<String, Object>> uppercaseScheme = post(
                restTemplate,
                "/api/v1/governance/data-sources",
                sourcePayload(
                        unique("gov-bad"),
                        "JDBC:POSTGRESQL://postgres:5432/commonbase_gov_a_test",
                        "x-pass-123"),
                adminToken);
        assertThat(uppercaseScheme.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<Map<String, Object>> passwordInUrl = post(
                restTemplate,
                "/api/v1/governance/data-sources",
                sourcePayload(
                        unique("gov-bad"),
                        "jdbc:postgresql://postgres:5432/commonbase_gov_a_test?password=secret",
                        "x-pass-123"),
                adminToken);
        assertThat(passwordInUrl.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<Map<String, Object>> credentialsInUrl = post(
                restTemplate,
                "/api/v1/governance/data-sources",
                sourcePayload(
                        unique("gov-bad"),
                        "jdbc:postgresql://user:secret@postgres:5432/commonbase_gov_a_test",
                        "x-pass-123"),
                adminToken);
        assertThat(credentialsInUrl.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> unsupported = sourcePayload(unique("gov-bad"), testJdbcUrl, "x-pass-123");
        unsupported.put("sourceType", "ORACLE");
        ResponseEntity<Map<String, Object>> unsupportedResponse =
                post(restTemplate, "/api/v1/governance/data-sources", unsupported, adminToken);
        assertThat(unsupportedResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> blankName = sourcePayload(unique("gov-bad"), testJdbcUrl, "x-pass-123");
        blankName.put("name", "  ");
        assertThat(post(restTemplate, "/api/v1/governance/data-sources", blankName, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(get(restTemplate, "/api/v1/governance/data-sources?page=0", adminToken).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/governance/data-sources?sourceType=ORACLE", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/governance/data-sources/999999", adminToken).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get(restTemplate, "/api/v1/governance/data-sources/999999/schemas", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        Map<String, Object> badUpdate = updatePayload("jdbc:mysql://postgres:3306/x", null, true);
        assertThat(put(restTemplate, "/api/v1/governance/data-sources/" + id, badUpdate, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void deleteBlockedByAssetsAndSyncFailuresAreRecorded() {
        long sourceId = createSource(unique("gov-src"), testJdbcUrl, testDbPassword);
        ResponseEntity<Map<String, Object>> synced = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId + "/sync",
                Map.of("schemas", List.of(SampleMetadataSchema.SCHEMA)),
                adminToken);
        assertThat(synced.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(synced.getBody()).containsEntry("status", "SUCCEEDED");
        ResponseEntity<String> blocked =
                delete(restTemplate, "/api/v1/governance/data-sources/" + sourceId, adminToken);
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        ResponseEntity<Map<String, Object>> unknownSchema = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId + "/sync",
                Map.of("schemas", List.of("no_such_schema")),
                adminToken);
        assertThat(unknownSchema.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(unknownSchema.getBody()).containsEntry("status", "FAILED");
        assertThat(unknownSchema.getBody().get("errorMessage").toString()).contains("unknown schemas");

        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId,
                updatePayload(testJdbcUrl, null, false),
                adminToken);
        assertThat(disabled.getBody()).containsEntry("enabled", false);
        ResponseEntity<Map<String, Object>> syncDisabled = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId + "/sync",
                Map.of(),
                adminToken);
        assertThat(syncDisabled.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(syncDisabled.getBody()).containsEntry("error", "conflict");

        String badUrl = "jdbc:postgresql://postgres:5432/commonbase_gov_a_missing";
        String badPassword = "Bad-Db-Passw0rd";
        long badSourceId = createSource(unique("gov-bad"), badUrl, badPassword);
        ResponseEntity<Map<String, Object>> failedSync = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + badSourceId + "/sync",
                Map.of(),
                adminToken);
        assertThat(failedSync.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(failedSync.getBody()).containsEntry("status", "FAILED")
                .containsEntry("tableCount", 0)
                .containsEntry("columnCount", 0)
                .containsEntry("requestedBy", GovernanceTestSupport.ADMIN_USERNAME);
        assertThat(failedSync.getBody().get("errorMessage")).isInstanceOf(String.class);
        assertThat(failedSync.getBody().get("finishedAt")).isNotNull();
        assertThat(failedSync.getBody().get("errorMessage").toString()).doesNotContain(badPassword);

        ResponseEntity<Map<String, Object>> failedSource =
                get(restTemplate, "/api/v1/governance/data-sources/" + badSourceId, adminToken);
        assertThat(failedSource.getBody()).containsEntry("lastSyncStatus", "FAILED");
        assertThat(failedSource.getBody().get("lastSyncMessage")).isInstanceOf(String.class);
        assertThat(failedSource.getBody().get("lastSyncAt")).isNotNull();

        ResponseEntity<Map<String, Object>> runs = get(
                restTemplate,
                "/api/v1/governance/data-sources/" + badSourceId + "/sync-runs?page=1&size=10",
                adminToken);
        assertThat(runs.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> runItems = items(runs);
        assertThat(runItems).isNotEmpty();
        assertThat(runItems.get(0)).containsEntry("status", "FAILED");
        assertThat(((Number) runs.getBody().get("total")).longValue()).isGreaterThanOrEqualTo(1L);

        ResponseEntity<Map<String, Object>> badTest = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + badSourceId + "/test",
                Map.of(),
                adminToken);
        assertThat(badTest.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(badTest.getBody()).containsEntry("success", false);
        assertThat(badTest.getBody().get("message").toString()).doesNotContain(badPassword);
        String testResult = jdbcTemplate.queryForObject(
                "select result from audit_log where resource_type = 'data_source' and resource_id = ? "
                        + "and action = 'GOV_DATA_SOURCE_TEST' order by id desc limit 1",
                String.class,
                String.valueOf(badSourceId));
        assertThat(testResult).isEqualTo("failed");

        assertThat(get(restTemplate, "/api/v1/governance/data-sources/999999/sync-runs", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private long createSource(String code, String jdbcUrl, String password) {
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate,
                "/api/v1/governance/data-sources",
                sourcePayload(code, jdbcUrl, password),
                adminToken);
        assertThat(response.getStatusCode()).as("create data source %s", code)
                .isEqualTo(HttpStatus.CREATED);
        long id = idOf(response);
        createdSourceIds.add(id);
        return id;
    }

    private Map<String, Object> sourcePayload(String code, String jdbcUrl, String password) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        payload.put("name", "演示数据源");
        payload.put("sourceType", "POSTGRESQL");
        payload.put("jdbcUrl", jdbcUrl);
        payload.put("username", testDbUsername);
        payload.put("password", password);
        payload.put("description", "演示数据源");
        payload.put("enabled", true);
        return payload;
    }

    private Map<String, Object> updatePayload(String jdbcUrl, String password, boolean enabled) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", "更新后的名称");
        payload.put("jdbcUrl", jdbcUrl);
        payload.put("username", testDbUsername);
        if (password != null) {
            payload.put("password", password);
        }
        payload.put("description", "更新后的描述");
        payload.put("enabled", enabled);
        return payload;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return (List<Map<String, Object>>) response.getBody().get("items");
    }

    @SuppressWarnings("unchecked")
    private static List<String> castList(Object value) {
        return (List<String>) value;
    }
}
