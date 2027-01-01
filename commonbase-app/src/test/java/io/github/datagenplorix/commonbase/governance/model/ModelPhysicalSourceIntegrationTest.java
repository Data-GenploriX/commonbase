package io.github.datagenplorix.commonbase.governance.model;

import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAudit;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.count;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertColumn;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertPhysicalAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.listOf;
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
 * Phase 7 hardening: model/wide-table field {@code sourceColumnIds} may only
 * reference columns of PHYSICAL_TABLE/PHYSICAL_VIEW assets. A model field or
 * wide-table field cannot act as the physical source of another model/wide
 * table (that would let the declared permission lineage diverge from the
 * physical columns actually read by {@code definitionSql}).
 */
@GovernanceIntegrationTest
class ModelPhysicalSourceIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String adminToken;
    private final List<UUID> modelIds = new ArrayList<>();
    private final List<UUID> fixtureAssets = new ArrayList<>();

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
        for (UUID fixture : fixtureAssets) {
            cleanupAsset(jdbcTemplate, fixture);
        }
    }

    @Test
    void rejectsModelAndWideTableFieldsAsSourceColumns() {
        UUID physicalAsset = insertPhysicalAsset(jdbcTemplate, unique("phys-src"), "orders");
        fixtureAssets.add(physicalAsset);
        UUID physicalColumn = insertColumn(jdbcTemplate, physicalAsset, "id", "id", 1);

        // A logical model with a physical source is accepted.
        ResponseEntity<Map<String, Object>> modelA = createModel(
                "LOGICAL_MODEL",
                List.of(field("a_id", "BIGINT", "o.id", List.of(physicalColumn))));
        assertThat(modelA.getStatusCode()).as("model A: %s", modelA.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID modelAId = uuidOf(modelA, "id");
        UUID modelAField = firstFieldId(modelA);

        // A wide table with a physical source is accepted.
        ResponseEntity<Map<String, Object>> wide = createModel(
                "WIDE_TABLE",
                List.of(field("w_id", "BIGINT", "o.id", List.of(physicalColumn))));
        assertThat(wide.getStatusCode()).as("wide table: %s", wide.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID wideId = uuidOf(wide, "id");
        UUID wideField = firstFieldId(wide);

        // Another logical model cannot use a model field as its physical source.
        ResponseEntity<Map<String, Object>> modelFromModel = createModelRaw(
                "LOGICAL_MODEL",
                List.of(field("b_id", "BIGINT", "m.id", List.of(modelAField))));
        assertThat(modelFromModel.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat((String) modelFromModel.getBody().get("message"))
                .contains("PHYSICAL_TABLE")
                .contains("PHYSICAL_VIEW")
                .contains(modelAField.toString());
        assertThat(modelFromModel.getBody()).containsKeys("error", "message");

        // A wide table cannot use a wide-table field as its physical source.
        ResponseEntity<Map<String, Object>> wideFromWide = createModelRaw(
                "WIDE_TABLE",
                List.of(field("w2_id", "BIGINT", "w.id", List.of(wideField))));
        assertThat(wideFromWide.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat((String) wideFromWide.getBody().get("message")).contains("PHYSICAL_TABLE");

        // Cross-type: model field used by a wide table, wide field used by a model.
        ResponseEntity<Map<String, Object>> wideFromModel = createModelRaw(
                "WIDE_TABLE",
                List.of(field("w3_id", "BIGINT", "m.id", List.of(modelAField))));
        assertThat(wideFromModel.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        ResponseEntity<Map<String, Object>> modelFromWide = createModelRaw(
                "LOGICAL_MODEL",
                List.of(field("b2_id", "BIGINT", "w.id", List.of(wideField))));
        assertThat(modelFromWide.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Updating an existing field to a non-physical source is rejected and
        // leaves the stored physical lineage untouched.
        Map<String, Object> badSource = new LinkedHashMap<>();
        badSource.put("sourceColumnIds", List.of(wideField));
        ResponseEntity<Map<String, Object>> badUpdate = put(
                restTemplate,
                "/api/v1/governance/models/" + modelAId + "/fields/" + modelAField,
                badSource,
                adminToken);
        assertThat(badUpdate.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat((String) badUpdate.getBody().get("message")).contains("PHYSICAL_TABLE");
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/models/" + modelAId, adminToken);
        assertSourceIds(asMap(listOf(detail.getBody(), "fields").get(0)), physicalColumn.toString());

        // Replacing the source with another physical column still works.
        UUID secondPhysicalColumn = insertColumn(jdbcTemplate, physicalAsset, "order_id", "order_id", 2);
        Map<String, Object> goodSource = new LinkedHashMap<>();
        goodSource.put("sourceColumnIds", List.of(secondPhysicalColumn));
        ResponseEntity<Map<String, Object>> goodUpdate = put(
                restTemplate,
                "/api/v1/governance/models/" + modelAId + "/fields/" + modelAField,
                goodSource,
                adminToken);
        assertThat(goodUpdate.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertSourceIds(goodUpdate.getBody(), secondPhysicalColumn.toString());

        // Rejected attempts never wrote lineage from a model/wide-table field.
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_lineage_edge WHERE source_type = 'COLUMN' AND source_id = ?",
                modelAField)).isZero();
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_lineage_edge WHERE source_type = 'COLUMN' AND source_id = ?",
                wideField)).isZero();
        assertThat(count(jdbcTemplate, "SELECT COUNT(*) FROM gov_asset WHERE id IN (?, ?)", modelAId, wideId))
                .isEqualTo(2L);
    }

    private ResponseEntity<Map<String, Object>> createModel(
            String assetType, List<Map<String, Object>> fields) {
        ResponseEntity<Map<String, Object>> response = createModelRaw(assetType, fields);
        if (response.getStatusCode() == HttpStatus.CREATED) {
            modelIds.add(uuidOf(response, "id"));
        }
        return response;
    }

    private ResponseEntity<Map<String, Object>> createModelRaw(
            String assetType, List<Map<String, Object>> fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", unique("src_model"));
        body.put("name", "物理来源校验模型");
        body.put("assetType", assetType);
        body.put("description", "Phase 7 physical source validation");
        body.put("enabled", true);
        body.put("definitionSql", "select 1");
        body.put("fields", fields);
        return post(restTemplate, "/api/v1/governance/models", body, adminToken);
    }

    private static Map<String, Object> field(
            String name, String dataType, String expression, List<UUID> sourceColumnIds) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("name", name);
        field.put("dataType", dataType);
        field.put("expression", expression);
        field.put("description", "字段 " + name);
        field.put("sourceColumnIds", sourceColumnIds);
        return field;
    }

    private static UUID firstFieldId(ResponseEntity<Map<String, Object>> response) {
        return UUID.fromString((String) asMap(listOf(response.getBody(), "fields").get(0)).get("id"));
    }

    @SuppressWarnings("unchecked")
    private static void assertSourceIds(Map<String, Object> fieldOrBody, String... expected) {
        List<?> ids = listOf(fieldOrBody, "sourceColumnIds");
        assertThat((List<Object>) ids).containsExactly((Object[]) expected);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }
}
