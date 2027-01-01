package io.github.datagenplorix.commonbase.governance.collection;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupUsersAndRoles;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.createRole;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.createUser;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.delete;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.resourceId;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.TARGET_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.SOURCE_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.collectionBody;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.model.GovernanceIntegrationTest;

/**
 * Collection CRUD, validation, immutable code, run/history API, deletion
 * protection, permissions (V7 codes) and audit. Runs are triggered through
 * the real ManualTaskService handler path and awaited.
 */
@GovernanceIntegrationTest
class CollectionApiIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private long sourceId;
    private long targetSourceId;
    private UUID assetId;
    private final List<UUID> createdCollections = new ArrayList<>();
    private final List<Long> extraSourceIds = new ArrayList<>();
    private final List<UUID> fixtureAssets = new ArrayList<>();
    private final List<Long> userIds = new ArrayList<>();
    private final List<String> usernames = new ArrayList<>();
    private final List<Long> roleIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        CollectionTestSupport.recreateSchemas(jdbcTemplate);
        sourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("col-src"), testJdbcUrl, testDbUsername, testDbPassword);
        targetSourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("col-tgt"), testJdbcUrl, testDbUsername, testDbPassword);
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        assetId = CollectionTestSupport.findPhysicalAssetId(
                jdbcTemplate, sourceId, SOURCE_SCHEMA, "orders");
    }

    @AfterEach
    void tearDown() {
        for (UUID collectionId : createdCollections) {
            CollectionTestSupport.cleanupCollection(jdbcTemplate, collectionId);
        }
        cleanupUsersAndRoles(jdbcTemplate, userIds, usernames, roleIds);
        for (UUID asset : fixtureAssets) {
            jdbcTemplate.update("DELETE FROM gov_asset WHERE id = ?", asset);
        }
        for (Long source : extraSourceIds) {
            jdbcTemplate.update("DELETE FROM gov_data_source WHERE id = ?", source);
        }
        cleanupSource(jdbcTemplate, sourceId);
        cleanupSource(jdbcTemplate, targetSourceId);
        CollectionTestSupport.dropSchemas(jdbcTemplate);
    }

    @Test
    void crudValidationAndCodeImmutability() {
        String code = unique("orders-full");
        ResponseEntity<Map<String, Object>> created = create(
                collectionBody(
                        code, "订单全量采集", "采集订单表", assetId, targetSourceId,
                        TARGET_SCHEMA, "orders_copy", "FULL_OVERWRITE", true, true));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> body = created.getBody();
        assertThat(body).containsEntry("code", code)
                .containsEntry("name", "订单全量采集")
                .containsEntry("description", "采集订单表")
                .containsEntry("sourceAssetId", assetId.toString())
                .containsEntry("sourceAssetName", "orders")
                .containsEntry("targetSourceName", CollectionTestSupport.dataSourceName(jdbcTemplate, targetSourceId))
                .containsEntry("targetSchemaName", TARGET_SCHEMA)
                .containsEntry("targetTableName", "orders_copy")
                .containsEntry("writeMode", "FULL_OVERWRITE")
                .containsEntry("createTarget", true)
                .containsEntry("enabled", true);
        assertThat(((Number) body.get("targetSourceId")).longValue()).isEqualTo(targetSourceId);
        assertThat(body.get("createdAt")).isNotNull();
        assertThat(body.get("updatedAt")).isNotNull();
        UUID id = UUID.fromString((String) body.get("id"));

        // Detail and list filters.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/collections/" + id, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody()).containsEntry("id", id.toString());
        assertThat(total(get(restTemplate,
                "/api/v1/governance/collections?keyword=" + code + "&enabled=true", adminToken)))
                .isEqualTo(1L);
        assertThat(total(get(restTemplate,
                "/api/v1/governance/collections?keyword=" + code + "&enabled=false", adminToken)))
                .isZero();
        ResponseEntity<Map<String, Object>> page = get(
                restTemplate,
                "/api/v1/governance/collections?keyword=" + code + "&page=1&size=1",
                adminToken);
        assertThat(items(page)).hasSize(1);
        assertThat(page.getBody()).containsEntry("page", 1).containsEntry("size", 1);
        assertThat(get(restTemplate, "/api/v1/governance/collections?page=0", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/governance/collections?size=201", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Duplicate code conflicts.
        assertThat(create(collectionBody(
                code, "重复编码", null, assetId, targetSourceId,
                TARGET_SCHEMA, "orders_dup", "FULL_OVERWRITE", true, true))
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // Validation of referenced rows, names and write mode.
        Map<String, Object> unknownAsset = body(
                code, "name", assetId, targetSourceId, TARGET_SCHEMA, "t", "FULL_OVERWRITE");
        unknownAsset.put("sourceAssetId", UUID.randomUUID().toString());
        assertBadRequest(unknownAsset);
        Map<String, Object> unknownTarget = body(
                code, "name", assetId, targetSourceId, TARGET_SCHEMA, "t", "FULL_OVERWRITE");
        unknownTarget.put("targetSourceId", 999999999L);
        assertBadRequest(unknownTarget);
        assertBadRequest(body(code, "name", assetId, targetSourceId, TARGET_SCHEMA, "t", "UPSERT"));
        assertBadRequest(body(code, "name", assetId, targetSourceId, "  ", "t", "FULL_OVERWRITE"));
        assertBadRequest(body(code, "name", assetId, targetSourceId, TARGET_SCHEMA, "  ", "FULL_OVERWRITE"));
        assertBadRequest(body(code, "  ", assetId, targetSourceId, TARGET_SCHEMA, "t", "FULL_OVERWRITE"));
        assertBadRequest(body("c".repeat(129), "name", assetId, targetSourceId, TARGET_SCHEMA, "t", "FULL_OVERWRITE"));
        Map<String, Object> noSource = body(
                code, "name", assetId, targetSourceId, TARGET_SCHEMA, "t", "FULL_OVERWRITE");
        noSource.remove("sourceAssetId");
        assertBadRequest(noSource);
        Map<String, Object> noTarget = body(
                code, "name", assetId, targetSourceId, TARGET_SCHEMA, "t", "FULL_OVERWRITE");
        noTarget.remove("targetSourceId");
        assertBadRequest(noTarget);

        // Non-physical asset is rejected.
        UUID logicalAsset = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO gov_asset (id, asset_type, code, name, enabled, active, created_at, updated_at)"
                        + " VALUES (?, 'LOGICAL_MODEL', ?, '逻辑模型', TRUE, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                logicalAsset,
                unique("logical"));
        fixtureAssets.add(logicalAsset);
        assertBadRequest(body(
                code, "name", logicalAsset, targetSourceId, TARGET_SCHEMA, "t", "FULL_OVERWRITE"));

        // Disabled/inactive source asset and disabled target source are rejected.
        jdbcTemplate.update("UPDATE gov_asset SET enabled = FALSE WHERE id = ?", assetId);
        try {
            assertBadRequest(body(
                    code, "name", assetId, targetSourceId, TARGET_SCHEMA, "t", "FULL_OVERWRITE"));
        } finally {
            jdbcTemplate.update("UPDATE gov_asset SET enabled = TRUE WHERE id = ?", assetId);
        }
        jdbcTemplate.update("UPDATE gov_asset SET active = FALSE WHERE id = ?", assetId);
        try {
            assertBadRequest(body(
                    code, "name", assetId, targetSourceId, TARGET_SCHEMA, "t", "FULL_OVERWRITE"));
        } finally {
            jdbcTemplate.update("UPDATE gov_asset SET active = TRUE WHERE id = ?", assetId);
        }
        jdbcTemplate.update("UPDATE gov_data_source SET enabled = FALSE WHERE id = ?", targetSourceId);
        try {
            assertBadRequest(body(
                    code, "name", assetId, targetSourceId, TARGET_SCHEMA, "t", "FULL_OVERWRITE"));
        } finally {
            jdbcTemplate.update("UPDATE gov_data_source SET enabled = TRUE WHERE id = ?", targetSourceId);
        }
        Long hiveId = jdbcTemplate.queryForObject(
                "INSERT INTO gov_data_source (code, name, source_type, jdbc_url, username,"
                        + " password_cipher, enabled, created_by, created_at, updated_by, updated_at)"
                        + " VALUES (?, ?, 'HIVE', 'jdbc:hive2://localhost:10000/default', 'hive',"
                        + " 'v1:test-only', TRUE, 'test-fixture', CURRENT_TIMESTAMP, 'test-fixture',"
                        + " CURRENT_TIMESTAMP) RETURNING id",
                Long.class,
                unique("hive"),
                "HIVE test source");
        extraSourceIds.add(hiveId);
        assertBadRequest(body(
                code, "name", assetId, hiveId, TARGET_SCHEMA, "t", "FULL_OVERWRITE"));

        // Update keeps the code, allows changing the rest; changing code is rejected.
        Map<String, Object> updateBody = collectionBody(
                null, "订单追加采集", "更新说明", assetId, targetSourceId,
                TARGET_SCHEMA, "orders_copy", "APPEND", false, false);
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/governance/collections/" + id, updateBody, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("code", code)
                .containsEntry("name", "订单追加采集")
                .containsEntry("description", "更新说明")
                .containsEntry("writeMode", "APPEND")
                .containsEntry("createTarget", false)
                .containsEntry("enabled", false);
        Map<String, Object> withCode = collectionBody(
                "changed-code", "订单追加采集", "更新说明", assetId, targetSourceId,
                TARGET_SCHEMA, "orders_copy", "APPEND", false, false);
        ResponseEntity<Map<String, Object>> codeRejected = put(
                restTemplate, "/api/v1/governance/collections/" + id, withCode, adminToken);
        assertThat(codeRejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(codeRejected.getBody()).containsEntry("error", "bad_request");
        assertThat(((String) codeRejected.getBody().get("message"))).contains("code cannot be changed");
        assertThat(get(restTemplate, "/api/v1/governance/collections/" + id, adminToken)
                .getBody()).containsEntry("code", code);

        // Unknown/malformed ids and 404 error body.
        assertThat(get(restTemplate, "/api/v1/governance/collections/" + UUID.randomUUID(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(put(restTemplate, "/api/v1/governance/collections/" + UUID.randomUUID(),
                updateBody, adminToken).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(delete(restTemplate, "/api/v1/governance/collections/" + UUID.randomUUID(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        ResponseEntity<Map<String, Object>> malformed = get(
                restTemplate, "/api/v1/governance/collections/not-a-uuid", adminToken);
        assertThat(malformed.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(malformed.getBody()).containsKeys("error", "message");

        // Audit rows for create and update.
        assertThat(count(
                "SELECT COUNT(*) FROM audit_log WHERE resource_type = 'collection'"
                        + " AND resource_id = ? AND action = 'GOV_COLLECTION_CREATE'",
                id.toString())).isEqualTo(1L);
        assertThat(count(
                "SELECT COUNT(*) FROM audit_log WHERE resource_type = 'collection'"
                        + " AND resource_id = ? AND action = 'GOV_COLLECTION_UPDATE'",
                id.toString())).isEqualTo(1L);
    }

    @Test
    void permissionsSeparateReadCreateRunAndTriggerAwaitsHistory() {
        String code = unique("orders-perm");
        ResponseEntity<Map<String, Object>> created = create(collectionBody(
                code, "权限采集", "采集订单表", assetId, targetSourceId,
                TARGET_SCHEMA, "orders_perm", "FULL_OVERWRITE", true, true));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID collectionId = UUID.fromString((String) created.getBody().get("id"));

        long readRoleId = createRole(restTemplate, adminToken, "colread",
                List.of(resourceId(restTemplate, adminToken, "governance:collection:read")));
        roleIds.add(readRoleId);
        String readUser = unique("col-reader");
        userIds.add(createUser(restTemplate, adminToken, readUser, "test-password", List.of(readRoleId)));
        usernames.add(readUser);
        String readToken = loginAndGetToken(restTemplate, readUser, "test-password");
        assertThat(get(restTemplate, "/api/v1/governance/collections", readToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/governance/collections/" + collectionId + "/runs",
                readToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(post(restTemplate, "/api/v1/governance/collections", collectionBody(
                unique("denied"), "x", null, assetId, targetSourceId,
                TARGET_SCHEMA, "x", "FULL_OVERWRITE", true, true), readToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(put(restTemplate, "/api/v1/governance/collections/" + collectionId, collectionBody(
                null, "改名", null, assetId, targetSourceId,
                TARGET_SCHEMA, "orders_perm", "FULL_OVERWRITE", true, true), readToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(delete(restTemplate, "/api/v1/governance/collections/" + collectionId, readToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(restTemplate, "/api/v1/governance/collections/" + collectionId + "/run",
                Map.of(), readToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        long runRoleId = createRole(restTemplate, adminToken, "colrun",
                List.of(resourceId(restTemplate, adminToken, "governance:collection:run")));
        roleIds.add(runRoleId);
        String runUser = unique("col-runner");
        userIds.add(createUser(restTemplate, adminToken, runUser, "test-password", List.of(runRoleId)));
        usernames.add(runUser);
        String runToken = loginAndGetToken(restTemplate, runUser, "test-password");
        assertThat(get(restTemplate, "/api/v1/governance/collections", runToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate,
                "/api/v1/governance/collections/" + collectionId + "/run",
                Map.of(),
                runToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID runId = UUID.fromString((String) triggered.getBody().get("runId"));
        assertThat(triggered.getBody())
                .containsEntry("collectionId", collectionId.toString())
                .containsEntry("taskCode", "gov.collection." + collectionId)
                .containsEntry("createdBy", runUser);
        Map<String, Object> finished = CollectionTestSupport.awaitCollectionRun(
                restTemplate, adminToken, collectionId, runId);
        assertThat(finished).containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 3)
                .containsEntry("rowsWritten", 3)
                .containsEntry("createdBy", runUser);
        assertThat(finished.get("errorMessage")).isNull();
        assertThat(finished.get("startedAt")).isNotNull();
        assertThat(finished.get("finishedAt")).isNotNull();
        assertThat(finished.get("createdAt")).isNotNull();
        // Manual runs always carry a finite default task timeout (3600s).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT timeout_seconds FROM sched_task_definition WHERE code = ?",
                Integer.class,
                "gov.collection." + collectionId)).isEqualTo(3600);
        assertThat(total(get(restTemplate,
                "/api/v1/governance/collections/" + collectionId + "/runs?page=1&size=10", adminToken)))
                .isEqualTo(1L);
        assertThat(get(restTemplate, "/api/v1/governance/collections/" + collectionId + "/runs?page=0",
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Run trigger audit exists for the triggering user.
        assertThat(count(
                "SELECT COUNT(*) FROM audit_log WHERE resource_type = 'collection'"
                        + " AND resource_id = ? AND action = 'GOV_COLLECTION_RUN' AND actor = ?",
                collectionId.toString(), runUser)).isEqualTo(1L);
        // The handler completion audit is keyed by run id and scheduler actor.
        assertThat(count(
                "SELECT COUNT(*) FROM audit_log WHERE resource_type = 'collection_run'"
                        + " AND resource_id = ? AND action = 'GOV_COLLECTION_RUN'",
                runId.toString())).isEqualTo(1L);

        // A user without collection permissions is denied.
        long noPermissionRoleId = createRole(restTemplate, adminToken, "colnone", List.of());
        roleIds.add(noPermissionRoleId);
        String noPermissionUser = unique("col-none");
        userIds.add(createUser(
                restTemplate, adminToken, noPermissionUser, "test-password", List.of(noPermissionRoleId)));
        usernames.add(noPermissionUser);
        String noPermissionToken = loginAndGetToken(restTemplate, noPermissionUser, "test-password");
        assertThat(get(restTemplate, "/api/v1/governance/collections", noPermissionToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void deleteRejectsActiveRunsAndCascadesHistory() {
        String code = unique("orders-delete");
        ResponseEntity<Map<String, Object>> created = create(collectionBody(
                code, "删除保护采集", null, assetId, targetSourceId,
                TARGET_SCHEMA, "orders_delete", "FULL_OVERWRITE", true, true));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID collectionId = UUID.fromString((String) created.getBody().get("id"));
        String taskCode = "gov.collection." + collectionId;

        UUID activeRunId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO gov_collection_run (run_id, collection_id, task_code, status,"
                        + " rows_read, rows_written, created_at)"
                        + " VALUES (?, ?, ?, 'QUEUED', 0, 0, CURRENT_TIMESTAMP)",
                activeRunId,
                collectionId,
                taskCode);
        ResponseEntity<String> blocked = delete(
                restTemplate, "/api/v1/governance/collections/" + collectionId, adminToken);
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody()).contains("conflict");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_collection WHERE id = ?", Long.class, collectionId))
                .isEqualTo(1L);

        jdbcTemplate.update(
                "UPDATE gov_collection_run SET status = 'SUCCEEDED',"
                        + " finished_at = CURRENT_TIMESTAMP WHERE run_id = ?",
                activeRunId);
        assertThat(delete(restTemplate, "/api/v1/governance/collections/" + collectionId, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(get(restTemplate, "/api/v1/governance/collections/" + collectionId, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(count(
                "SELECT COUNT(*) FROM gov_collection_run WHERE collection_id = ?", collectionId))
                .isZero();
        assertThat(count(
                "SELECT COUNT(*) FROM gov_collection WHERE id = ?", collectionId)).isZero();
        assertThat(count(
                "SELECT COUNT(*) FROM audit_log WHERE resource_type = 'collection'"
                        + " AND resource_id = ? AND action = 'GOV_COLLECTION_DELETE'",
                collectionId.toString())).isEqualTo(1L);
    }

    private ResponseEntity<Map<String, Object>> create(Map<String, Object> body) {
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/collections", body, adminToken);
        if (response.getStatusCode() == HttpStatus.CREATED && response.getBody() != null) {
            createdCollections.add(UUID.fromString((String) response.getBody().get("id")));
        }
        return response;
    }

    private void assertBadRequest(Map<String, Object> body) {
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/collections", body, adminToken);
        assertThat(response.getStatusCode())
                .as("POST /collections with %s", body)
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).containsKeys("error", "message");
    }

    private static Map<String, Object> body(
            String code,
            String name,
            UUID sourceAssetId,
            long targetSourceId,
            String schema,
            String table,
            String writeMode) {
        return collectionBody(
                code, name, null, sourceAssetId, targetSourceId, schema, table, writeMode, true, true);
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private static List<Map<String, Object>> items(ResponseEntity<Map<String, Object>> response) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) response.getBody().get("items");
        return items;
    }

    private static long total(ResponseEntity<Map<String, Object>> response) {
        return ((Number) response.getBody().get("total")).longValue();
    }
}
