package io.github.datagenplorix.commonbase.governance.model;

import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAudit;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupDataSource;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.count;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertDataSource;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.unique;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.uuidOf;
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
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Phase 7 model binding fields: {@code executionSourceId} for logical models,
 * {@code targetSchemaName} for wide tables, and the read-only materialization
 * association ({@code materializedAssetId}/{@code materializedAt}). Omitted vs
 * explicit-null update semantics stay compatible with Phase 6.
 */
@GovernanceIntegrationTest
class ModelExecutionBindingIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String adminToken;
    private final List<UUID> modelIds = new ArrayList<>();
    private final List<Long> dataSourceIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @AfterEach
    void cleanup() {
        for (UUID modelId : modelIds) {
            cleanupAsset(jdbcTemplate, modelId);
            cleanupAudit(jdbcTemplate, "model", modelId.toString());
        }
        for (Long dataSourceId : dataSourceIds) {
            cleanupDataSource(jdbcTemplate, dataSourceId);
        }
    }

    @Test
    void logicalModelBindsEnabledExecutionSourceAndExposesReadOnlyFields() {
        long sourceId = insertDataSource(jdbcTemplate, unique("ds-exec"));
        dataSourceIds.add(sourceId);

        Map<String, Object> body = logicalModelPayload(unique("exec_model"));
        body.put("executionSourceId", sourceId);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(created.getStatusCode()).as("create: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID modelId = uuidOf(created, "id");
        modelIds.add(modelId);
        assertThat(created.getBody())
                .containsEntry("assetType", "LOGICAL_MODEL")
                .containsEntry("executionSourceId", (int) sourceId)
                .containsEntry("targetSchemaName", null)
                .containsEntry("materializedAssetId", null)
                .containsEntry("materializedAt", null);
        Map<String, Object> stored = jdbcTemplate.queryForMap(
                "SELECT execution_source_id, target_schema_name, materialized_asset_id, materialized_at"
                        + " FROM gov_asset WHERE id = ?",
                modelId);
        assertThat(stored.get("execution_source_id")).isEqualTo(sourceId);
        assertThat(stored.get("target_schema_name")).isNull();
        assertThat(stored.get("materialized_asset_id")).isNull();
        assertThat(stored.get("materialized_at")).isNull();

        // Omitting executionSourceId keeps the binding.
        ResponseEntity<Map<String, Object>> renamed = put(
                restTemplate,
                "/api/v1/governance/models/" + modelId,
                new LinkedHashMap<>(Map.of("name", "改名后的模型")),
                adminToken);
        assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(renamed.getBody()).containsEntry("executionSourceId", (int) sourceId)
                .containsEntry("name", "改名后的模型");

        // An explicit null clears the execution binding.
        Map<String, Object> clear = new LinkedHashMap<>();
        clear.put("executionSourceId", null);
        ResponseEntity<Map<String, Object>> cleared = put(
                restTemplate, "/api/v1/governance/models/" + modelId, clear, adminToken);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cleared.getBody().get("executionSourceId")).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT execution_source_id FROM gov_asset WHERE id = ?", Long.class, modelId)).isNull();

        // Re-binding works and the update audit records the execution binding.
        Map<String, Object> rebind = new LinkedHashMap<>();
        rebind.put("executionSourceId", sourceId);
        ResponseEntity<Map<String, Object>> rebound = put(
                restTemplate, "/api/v1/governance/models/" + modelId, rebind, adminToken);
        assertThat(rebound.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rebound.getBody()).containsEntry("executionSourceId", (int) sourceId);
        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT detail FROM audit_log WHERE action = 'GOV_MODEL_UPDATE' AND resource_type = 'model'"
                        + " AND resource_id = ? ORDER BY id DESC LIMIT 1",
                modelId.toString());
        assertThat((String) audit.get("detail")).contains("executionSourceId=" + sourceId);

        // Detail view exposes the same Phase 7 fields.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody())
                .containsEntry("executionSourceId", (int) sourceId)
                .containsEntry("targetSchemaName", null)
                .containsEntry("materializedAssetId", null);
    }

    @Test
    void rejectsInvalidExecutionBindingsAndTargetCombinations() {
        long enabledSource = insertDataSource(jdbcTemplate, unique("ds-enabled"));
        dataSourceIds.add(enabledSource);
        long disabledSource = insertDisabledDataSource(unique("ds-disabled"));
        dataSourceIds.add(disabledSource);

        // Unknown execution source.
        Map<String, Object> unknown = logicalModelPayload(unique("exec_unknown"));
        unknown.put("executionSourceId", 999999999L);
        ResponseEntity<Map<String, Object>> unknownResponse = post(
                restTemplate, "/api/v1/governance/models", unknown, adminToken);
        assertThat(unknownResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat((String) unknownResponse.getBody().get("message")).contains("executionSourceId");

        // Disabled execution source.
        Map<String, Object> disabled = logicalModelPayload(unique("exec_disabled"));
        disabled.put("executionSourceId", disabledSource);
        ResponseEntity<Map<String, Object>> disabledResponse = post(
                restTemplate, "/api/v1/governance/models", disabled, adminToken);
        assertThat(disabledResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat((String) disabledResponse.getBody().get("message")).contains("enabled");

        // Logical models cannot carry wide-table target fields.
        Map<String, Object> logicalWithTarget = logicalModelPayload(unique("exec_target"));
        logicalWithTarget.put("targetSchemaName", "public");
        ResponseEntity<Map<String, Object>> logicalTarget = post(
                restTemplate, "/api/v1/governance/models", logicalWithTarget, adminToken);
        assertThat(logicalTarget.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Wide tables cannot carry an execution binding.
        Map<String, Object> wideWithExec = wideTablePayload(unique("wide_exec"));
        wideWithExec.put("executionSourceId", enabledSource);
        ResponseEntity<Map<String, Object>> wideExec = post(
                restTemplate, "/api/v1/governance/models", wideWithExec, adminToken);
        assertThat(wideExec.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Wide table target schema is stored, kept when omitted, cleared by null/blank.
        Map<String, Object> wide = wideTablePayload(unique("wide_schema"));
        wide.put("targetSourceId", enabledSource);
        wide.put("targetSchemaName", "wide_target");
        ResponseEntity<Map<String, Object>> wideCreated = post(
                restTemplate, "/api/v1/governance/models", wide, adminToken);
        assertThat(wideCreated.getStatusCode()).as("wide create: %s", wideCreated.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID wideId = uuidOf(wideCreated, "id");
        modelIds.add(wideId);
        assertThat(wideCreated.getBody())
                .containsEntry("targetSchemaName", "wide_target")
                .containsEntry("executionSourceId", null)
                .containsEntry("materializedAssetId", null);

        // Materialization fields are read-only; unknown request properties are ignored.
        Map<String, Object> fakeAssociation = new LinkedHashMap<>();
        fakeAssociation.put("name", "宽表改名");
        fakeAssociation.put("materializedAssetId", UUID.randomUUID().toString());
        fakeAssociation.put("materializedAt", "2020-01-01T00:00:00Z");
        ResponseEntity<Map<String, Object>> ignored = put(
                restTemplate, "/api/v1/governance/models/" + wideId, fakeAssociation, adminToken);
        assertThat(ignored.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ignored.getBody().get("materializedAssetId")).isNull();
        assertThat(ignored.getBody().get("materializedAt")).isNull();
        assertThat(ignored.getBody()).containsEntry("targetSchemaName", "wide_target");

        // Omitted target schema keeps the stored value.
        Map<String, Object> renameOnly = new LinkedHashMap<>();
        renameOnly.put("name", "宽表再次改名");
        ResponseEntity<Map<String, Object>> kept = put(
                restTemplate, "/api/v1/governance/models/" + wideId, renameOnly, adminToken);
        assertThat(kept.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(kept.getBody()).containsEntry("targetSchemaName", "wide_target");

        // Blank clears; explicit null clears.
        Map<String, Object> blankSchema = new LinkedHashMap<>();
        blankSchema.put("targetSchemaName", "  ");
        ResponseEntity<Map<String, Object>> clearedByBlank = put(
                restTemplate, "/api/v1/governance/models/" + wideId, blankSchema, adminToken);
        assertThat(clearedByBlank.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(clearedByBlank.getBody().get("targetSchemaName")).isNull();
        Map<String, Object> setAgain = new LinkedHashMap<>();
        setAgain.put("targetSchemaName", "wide_target_two");
        put(restTemplate, "/api/v1/governance/models/" + wideId, setAgain, adminToken);
        Map<String, Object> clearSchema = new LinkedHashMap<>();
        clearSchema.put("targetSchemaName", null);
        ResponseEntity<Map<String, Object>> cleared = put(
                restTemplate, "/api/v1/governance/models/" + wideId, clearSchema, adminToken);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cleared.getBody().get("targetSchemaName")).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT target_schema_name FROM gov_asset WHERE id = ?", String.class, wideId)).isNull();

        // A logical model can clear target fields explicitly (Phase 6 clients) and
        // a wide table can clear executionSourceId with an explicit null no-op.
        Map<String, Object> logical = logicalModelPayload(unique("exec_compat"));
        logical.put("executionSourceId", enabledSource);
        ResponseEntity<Map<String, Object>> logicalCreated = post(
                restTemplate, "/api/v1/governance/models", logical, adminToken);
        UUID logicalId = uuidOf(logicalCreated, "id");
        modelIds.add(logicalId);
        Map<String, Object> legacyClear = new LinkedHashMap<>();
        legacyClear.put("targetSourceId", null);
        legacyClear.put("targetTableName", null);
        legacyClear.put("targetSchemaName", null);
        ResponseEntity<Map<String, Object>> legacy = put(
                restTemplate, "/api/v1/governance/models/" + logicalId, legacyClear, adminToken);
        assertThat(legacy.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(legacy.getBody()).containsEntry("executionSourceId", (int) enabledSource);

        Map<String, Object> wideExecNull = new LinkedHashMap<>();
        wideExecNull.put("executionSourceId", null);
        ResponseEntity<Map<String, Object>> wideNull = put(
                restTemplate, "/api/v1/governance/models/" + wideId, wideExecNull, adminToken);
        assertThat(wideNull.getStatusCode()).isEqualTo(HttpStatus.OK);

        Map<String, Object> logicalTargetUpdate = new LinkedHashMap<>();
        logicalTargetUpdate.put("targetSchemaName", "public");
        ResponseEntity<Map<String, Object>> logicalTargetUpdateResponse = put(
                restTemplate, "/api/v1/governance/models/" + logicalId, logicalTargetUpdate, adminToken);
        assertThat(logicalTargetUpdateResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> wideExecUpdate = new LinkedHashMap<>();
        wideExecUpdate.put("executionSourceId", enabledSource);
        ResponseEntity<Map<String, Object>> wideExecUpdateResponse = put(
                restTemplate, "/api/v1/governance/models/" + wideId, wideExecUpdate, adminToken);
        assertThat(wideExecUpdateResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(count(jdbcTemplate,
                "SELECT COUNT(*) FROM gov_asset WHERE id IN (?, ?) AND execution_source_id = ?",
                wideId,
                logicalId,
                enabledSource)).isEqualTo(1L);
    }

    private long insertDisabledDataSource(String code) {
        Long id = jdbcTemplate.queryForObject(
                "INSERT INTO gov_data_source (code, name, source_type, jdbc_url, username, password_cipher,"
                        + " enabled, created_by, created_at, updated_by, updated_at)"
                        + " VALUES (?, ?, 'POSTGRESQL', 'jdbc:postgresql://postgres:5432/commonbase',"
                        + " 'commonbase', 'v1:test-only-cipher', FALSE, 'test-fixture', CURRENT_TIMESTAMP,"
                        + " 'test-fixture', CURRENT_TIMESTAMP) RETURNING id",
                Long.class,
                code,
                "Disabled " + code);
        if (id == null) {
            throw new IllegalStateException("data source insert did not return an id");
        }
        return id;
    }

    private static Map<String, Object> logicalModelPayload(String code) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", "逻辑模型");
        body.put("assetType", "LOGICAL_MODEL");
        body.put("description", "Phase 7 execution binding test");
        body.put("enabled", true);
        body.put("definitionSql", "select 1");
        body.put("fields", List.of());
        return body;
    }

    private static Map<String, Object> wideTablePayload(String code) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", "宽表");
        body.put("assetType", "WIDE_TABLE");
        body.put("description", "Phase 7 wide-table binding test");
        body.put("enabled", true);
        body.put("definitionSql", "select 1");
        body.put("fields", List.of());
        return body;
    }
}
