package io.github.datagenplorix.commonbase.governance.model;

import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAudit;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupDataSource;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.count;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.delete;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertColumn;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertDataSource;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertPhysicalAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.items;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.listOf;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.stringOf;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.total;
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
 * Phase 4B models/wide tables: CRUD, field stable ids, sourceColumnIds
 * lineage generation/replacement, delete protection and cleanup, and
 * visibility of the created rows in the shared V5 catalog tables.
 */
@GovernanceIntegrationTest
class ModelApiIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String adminToken;
    private final List<UUID> modelIds = new ArrayList<>();
    private final List<UUID> fixtureAssets = new ArrayList<>();
    private final List<Long> ruleIds = new ArrayList<>();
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
        for (Long ruleId : ruleIds) {
            cleanupAudit(jdbcTemplate, "quality_rule", String.valueOf(ruleId));
        }
        for (UUID fixture : fixtureAssets) {
            cleanupAsset(jdbcTemplate, fixture);
        }
        for (Long dataSourceId : dataSourceIds) {
            cleanupDataSource(jdbcTemplate, dataSourceId);
        }
    }

    @Test
    void createsLogicalModelWithFieldsVisibleInSharedCatalogTables() {
        UUID physicalAsset = insertPhysicalAsset(jdbcTemplate, unique("phys-orders"), "orders");
        fixtureAssets.add(physicalAsset);
        UUID orderIdColumn = insertColumn(jdbcTemplate, physicalAsset, "id", "id", 1);
        UUID customerIdColumn = insertColumn(jdbcTemplate, physicalAsset, "customer_id", "customer_id", 2);

        String code = unique("orders_model");
        Map<String, Object> body = modelPayload(code, "订单模型", "LOGICAL_MODEL");
        body.put("definitionSql", "select o.id, o.customer_id from orders o");
        body.put("fields", List.of(
                field("order_id", "BIGINT", "o.id", "订单主键", List.of(orderIdColumn)),
                field("customer_id", "BIGINT", "o.customer_id", "客户主键", List.of(customerIdColumn))));

        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID modelId = uuidOf(created, "id");
        modelIds.add(modelId);
        assertThat(created.getBody())
                .containsEntry("code", code)
                .containsEntry("assetType", "LOGICAL_MODEL")
                .containsEntry("name", "订单模型")
                .containsEntry("enabled", true)
                .containsEntry("description", "desc")
                .containsEntry("targetSourceId", null)
                .containsEntry("targetTableName", null);

        List<?> fields = listOf(created.getBody(), "fields");
        assertThat(fields).hasSize(2);
        Map<String, Object> first = asMap(fields.get(0));
        Map<String, Object> second = asMap(fields.get(1));
        UUID firstFieldId = UUID.fromString((String) first.get("id"));
        UUID secondFieldId = UUID.fromString((String) second.get("id"));
        assertThat(firstFieldId).isNotEqualTo(secondFieldId);
        assertThat(first)
                .containsEntry("assetId", modelId.toString())
                .containsEntry("name", "order_id")
                .containsEntry("dataType", "BIGINT")
                .containsEntry("expression", "o.id")
                .containsEntry("description", "订单主键")
                .containsEntry("ordinalPosition", 1)
                .containsEntry("active", true)
                .containsEntry("sourceColumnIds", List.of(orderIdColumn.toString()));
        assertThat(second)
                .containsEntry("ordinalPosition", 2)
                .containsEntry("sourceColumnIds", List.of(customerIdColumn.toString()));
        assertThat(first.get("createdAt")).isNotNull();
        assertThat(first.get("updatedAt")).isNotNull();

        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<?> detailFields = listOf(detail.getBody(), "fields");
        assertThat(detailFields).hasSize(2);
        assertThat(asMap(detailFields.get(0)).get("id")).isEqualTo(firstFieldId.toString());
        assertThat(asMap(detailFields.get(1)).get("id")).isEqualTo(secondFieldId.toString());

        // The shared V5 catalog tables are readable with the canonical
        // Phase 4A catalog filters (asset type, active, keyword, enabled).
        List<Map<String, Object>> catalogRows = jdbcTemplate.queryForList(
                "SELECT id, asset_type, code, name, enabled, active, source_id, schema_name, physical_name,"
                        + " definition_sql FROM gov_asset"
                        + " WHERE asset_type IN ('PHYSICAL_TABLE','PHYSICAL_VIEW','LOGICAL_MODEL','WIDE_TABLE')"
                        + " AND active = TRUE AND LOWER(code) LIKE ?",
                "%" + code.toLowerCase() + "%");
        assertThat(catalogRows).hasSize(1);
        Map<String, Object> row = catalogRows.get(0);
        assertThat(row.get("id")).isEqualTo(modelId);
        assertThat(row.get("asset_type")).isEqualTo("LOGICAL_MODEL");
        assertThat(row.get("enabled")).isEqualTo(true);
        assertThat(row.get("source_id")).isNull();
        assertThat(row.get("schema_name")).isNull();
        assertThat(row.get("physical_name")).isNull();
        assertThat(row.get("definition_sql")).isEqualTo("select o.id, o.customer_id from orders o");

        List<Map<String, Object>> columns = jdbcTemplate.queryForList(
                "SELECT name, physical_name, ordinal_position, data_type, expression, description, active"
                        + " FROM gov_column WHERE asset_id = ? ORDER BY ordinal_position",
                modelId);
        assertThat(columns).hasSize(2);
        assertThat(columns.get(0))
                .containsEntry("name", "order_id")
                .containsEntry("physical_name", null)
                .containsEntry("ordinal_position", 1)
                .containsEntry("data_type", "BIGINT")
                .containsEntry("expression", "o.id")
                .containsEntry("description", "订单主键")
                .containsEntry("active", true);

        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_lineage_edge WHERE target_type = 'COLUMN' AND target_id = ?"
                        + " AND origin = 'MODEL_MAPPING' AND source_type = 'COLUMN'",
                firstFieldId)).isEqualTo(1L);
        Map<String, Object> edge = jdbcTemplate.queryForMap(
                "SELECT source_id, origin FROM gov_lineage_edge WHERE target_id = ?", firstFieldId);
        assertThat(edge.get("source_id")).isEqualTo(orderIdColumn);
        assertThat(edge.get("origin")).isEqualTo("MODEL_MAPPING");
    }

    @Test
    void wideTableRecordsTargetAndValidatesAssetTypeAndTarget() {
        long dataSourceId = insertDataSource(jdbcTemplate, unique("ds-target"));
        dataSourceIds.add(dataSourceId);
        UUID physicalAsset = insertPhysicalAsset(jdbcTemplate, unique("phys-src"), "customers");
        fixtureAssets.add(physicalAsset);
        UUID sourceColumn = insertColumn(jdbcTemplate, physicalAsset, "id", "id", 1);

        String code = unique("wide_customers");
        Map<String, Object> body = modelPayload(code, "客户宽表", "WIDE_TABLE");
        body.put("targetSourceId", dataSourceId);
        body.put("targetTableName", "wide_customers");
        body.put("fields", List.of(field("customer_id", "BIGINT", "c.id", null, List.of(sourceColumn))));

        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID modelId = uuidOf(created, "id");
        modelIds.add(modelId);
        assertThat(created.getBody())
                .containsEntry("assetType", "WIDE_TABLE")
                .containsEntry("targetSourceId", ((Number) dataSourceId).intValue())
                .containsEntry("targetTableName", "wide_customers");
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT asset_type, target_source_id, target_table_name FROM gov_asset WHERE id = ?", modelId);
        assertThat(row)
                .containsEntry("asset_type", "WIDE_TABLE")
                .containsEntry("target_source_id", dataSourceId)
                .containsEntry("target_table_name", "wide_customers");

        UUID fieldId = UUID.fromString((String) asMap(listOf(created.getBody(), "fields").get(0)).get("id"));
        Map<String, Object> edge = jdbcTemplate.queryForMap(
                "SELECT origin, source_id, target_id FROM gov_lineage_edge WHERE target_id = ?", fieldId);
        assertThat(edge)
                .containsEntry("origin", "WIDE_TABLE")
                .containsEntry("source_id", sourceColumn)
                .containsEntry("target_id", fieldId);

        // Only LOGICAL_MODEL/WIDE_TABLE are accepted.
        ResponseEntity<Map<String, Object>> physical = post(
                restTemplate,
                "/api/v1/governance/models",
                modelPayload(unique("phys-model"), "物理表", "PHYSICAL_TABLE"),
                adminToken);
        assertThat(physical.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(physical.getBody()).containsKeys("error", "message");

        // Target fields are only allowed for wide tables.
        Map<String, Object> logicalWithTarget = modelPayload(unique("logical-target"), "逻辑模型", "LOGICAL_MODEL");
        logicalWithTarget.put("targetSourceId", dataSourceId);
        ResponseEntity<Map<String, Object>> rejected = post(
                restTemplate, "/api/v1/governance/models", logicalWithTarget, adminToken);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Unknown target data source is rejected.
        Map<String, Object> wideUnknownTarget = modelPayload(unique("wide-bad"), "宽表", "WIDE_TABLE");
        wideUnknownTarget.put("targetSourceId", 999999999L);
        ResponseEntity<Map<String, Object>> unknownTarget = post(
                restTemplate, "/api/v1/governance/models", wideUnknownTarget, adminToken);
        assertThat(unknownTarget.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void updatesModelMetadataWithoutChangingCodeOrAssetType() {
        String code = unique("orders_model");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/models",
                modelPayload(code, "订单模型", "LOGICAL_MODEL"),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID modelId = uuidOf(created, "id");
        modelIds.add(modelId);

        Map<String, Object> update = new LinkedHashMap<>();
        update.put("name", "新名称");
        update.put("description", "新描述");
        update.put("enabled", false);
        update.put("definitionSql", "select 2");
        update.put("code", "hacked_code");
        update.put("assetType", "WIDE_TABLE");
        update.put("targetSourceId", null);
        update.put("targetTableName", null);
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/governance/models/" + modelId, update, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("id", modelId.toString())
                .containsEntry("code", code)
                .containsEntry("assetType", "LOGICAL_MODEL")
                .containsEntry("name", "新名称")
                .containsEntry("description", "新描述")
                .containsEntry("enabled", false)
                .containsEntry("definitionSql", "select 2");

        // A partial update keeps the remaining metadata.
        Map<String, Object> enableOnly = new LinkedHashMap<>();
        enableOnly.put("enabled", true);
        ResponseEntity<Map<String, Object>> enabled = put(
                restTemplate, "/api/v1/governance/models/" + modelId, enableOnly, adminToken);
        assertThat(enabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(enabled.getBody())
                .containsEntry("name", "新名称")
                .containsEntry("description", "新描述")
                .containsEntry("definitionSql", "select 2")
                .containsEntry("enabled", true)
                .containsEntry("code", code)
                .containsEntry("assetType", "LOGICAL_MODEL");

        ResponseEntity<Map<String, Object>> missing = put(
                restTemplate,
                "/api/v1/governance/models/" + UUID.randomUUID(),
                update,
                adminToken);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody()).containsKeys("error", "message");
    }

    @Test
    void fieldLifecycleUsesStableIdsAndMaintainsLineage() {
        UUID physicalAsset = insertPhysicalAsset(jdbcTemplate, unique("phys-src"), "orders");
        fixtureAssets.add(physicalAsset);
        UUID column1 = insertColumn(jdbcTemplate, physicalAsset, "id", "id", 1);
        UUID column2 = insertColumn(jdbcTemplate, physicalAsset, "amount", "amount", 2);
        UUID column3 = insertColumn(jdbcTemplate, physicalAsset, "customer_id", "customer_id", 3);

        Map<String, Object> createBody = modelPayload(unique("orders_model"), "订单模型", "LOGICAL_MODEL");
        createBody.put("fields", List.of(field("order_id", "BIGINT", "o.id", "订单主键", List.of(column1))));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", createBody, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID modelId = uuidOf(created, "id");
        modelIds.add(modelId);
        UUID firstFieldId = UUID.fromString((String) asMap(listOf(created.getBody(), "fields").get(0)).get("id"));

        Map<String, Object> fieldBody = new LinkedHashMap<>();
        fieldBody.put("name", "total_amount");
        fieldBody.put("dataType", "DECIMAL(18,2)");
        fieldBody.put("expression", "sum(o.amount)");
        fieldBody.put("description", "金额");
        fieldBody.put("sourceColumnIds", List.of(column2, column1, column2));
        ResponseEntity<Map<String, Object>> fieldCreated = post(
                restTemplate, "/api/v1/governance/models/" + modelId + "/fields", fieldBody, adminToken);
        assertThat(fieldCreated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID secondFieldId = uuidOf(fieldCreated, "id");
        assertThat(secondFieldId).isNotEqualTo(firstFieldId);
        assertThat(fieldCreated.getBody())
                .containsEntry("assetId", modelId.toString())
                .containsEntry("name", "total_amount")
                .containsEntry("dataType", "DECIMAL(18,2)")
                .containsEntry("expression", "sum(o.amount)")
                .containsEntry("description", "金额")
                .containsEntry("ordinalPosition", 2)
                .containsEntry("active", true)
                .containsEntry("sourceColumnIds", List.of(column2.toString(), column1.toString()));
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_lineage_edge WHERE target_type = 'COLUMN' AND target_id = ?"
                        + " AND origin = 'MODEL_MAPPING'",
                secondFieldId)).isEqualTo(2L);

        // Replacing sourceColumnIds replaces only the generated edges of the field.
        Map<String, Object> updateField = new LinkedHashMap<>();
        updateField.put("description", "金额合计");
        updateField.put("sourceColumnIds", List.of(column3));
        ResponseEntity<Map<String, Object>> fieldUpdated = put(
                restTemplate,
                "/api/v1/governance/models/" + modelId + "/fields/" + secondFieldId,
                updateField,
                adminToken);
        assertThat(fieldUpdated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fieldUpdated.getBody())
                .containsEntry("id", secondFieldId.toString())
                .containsEntry("name", "total_amount")
                .containsEntry("dataType", "DECIMAL(18,2)")
                .containsEntry("expression", "sum(o.amount)")
                .containsEntry("description", "金额合计")
                .containsEntry("sourceColumnIds", List.of(column3.toString()));
        assertThat(jdbcTemplate.queryForList(
                "SELECT source_id FROM gov_lineage_edge WHERE target_id = ? AND origin = 'MODEL_MAPPING'",
                UUID.class,
                secondFieldId)).containsExactly(column3);

        // Omitting sourceColumnIds keeps the existing lineage edges and id.
        Map<String, Object> rename = new LinkedHashMap<>();
        rename.put("name", "amount_total");
        ResponseEntity<Map<String, Object>> renamed = put(
                restTemplate,
                "/api/v1/governance/models/" + modelId + "/fields/" + secondFieldId,
                rename,
                adminToken);
        assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(renamed.getBody())
                .containsEntry("id", secondFieldId.toString())
                .containsEntry("name", "amount_total")
                .containsEntry("dataType", "DECIMAL(18,2)")
                .containsEntry("sourceColumnIds", List.of(column3.toString()));

        // An empty list clears the generated edges.
        Map<String, Object> clear = new LinkedHashMap<>();
        clear.put("sourceColumnIds", List.of());
        ResponseEntity<Map<String, Object>> cleared = put(
                restTemplate,
                "/api/v1/governance/models/" + modelId + "/fields/" + secondFieldId,
                clear,
                adminToken);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(cleared.getBody(), "sourceColumnIds")).isEmpty();
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_lineage_edge WHERE target_id = ?", secondFieldId)).isZero();

        // Self references and unknown source columns are rejected.
        Map<String, Object> selfReference = new LinkedHashMap<>();
        selfReference.put("sourceColumnIds", List.of(secondFieldId));
        ResponseEntity<Map<String, Object>> self = put(
                restTemplate,
                "/api/v1/governance/models/" + modelId + "/fields/" + secondFieldId,
                selfReference,
                adminToken);
        assertThat(self.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> unknownColumn = new LinkedHashMap<>();
        unknownColumn.put("name", "bad_source");
        unknownColumn.put("sourceColumnIds", List.of(UUID.randomUUID()));
        ResponseEntity<Map<String, Object>> unknown = post(
                restTemplate, "/api/v1/governance/models/" + modelId + "/fields", unknownColumn, adminToken);
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Duplicate names conflict; missing names are invalid.
        Map<String, Object> duplicate = new LinkedHashMap<>();
        duplicate.put("name", "order_id");
        ResponseEntity<Map<String, Object>> duplicateResponse = post(
                restTemplate, "/api/v1/governance/models/" + modelId + "/fields", duplicate, adminToken);
        assertThat(duplicateResponse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        Map<String, Object> missingName = new LinkedHashMap<>();
        missingName.put("dataType", "BIGINT");
        ResponseEntity<Map<String, Object>> missingNameResponse = post(
                restTemplate, "/api/v1/governance/models/" + modelId + "/fields", missingName, adminToken);
        assertThat(missingNameResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Deleting a field removes its lineage and keeps the other field.
        ResponseEntity<String> deleteResponse = delete(
                restTemplate, "/api/v1/governance/models/" + modelId + "/fields/" + firstFieldId, adminToken);
        assertThat(deleteResponse.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(count(jdbcTemplate, "SELECT COUNT(*) FROM gov_column WHERE id = ?", firstFieldId)).isZero();
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_lineage_edge WHERE source_id = ? OR target_id = ?",
                firstFieldId,
                firstFieldId)).isZero();
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken);
        assertThat(listOf(detail.getBody(), "fields")).hasSize(1);
        assertThat(asMap(listOf(detail.getBody(), "fields").get(0)).get("id"))
                .isEqualTo(secondFieldId.toString());

        ResponseEntity<String> deleteAgain = delete(
                restTemplate, "/api/v1/governance/models/" + modelId + "/fields/" + firstFieldId, adminToken);
        assertThat(deleteAgain.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        ResponseEntity<String> deleteForeign = delete(
                restTemplate,
                "/api/v1/governance/models/" + modelId + "/fields/" + UUID.randomUUID(),
                adminToken);
        assertThat(deleteForeign.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void deleteModelIsProtectedByQualityRulesAndCleansUpReferences() {
        UUID physicalAsset = insertPhysicalAsset(jdbcTemplate, unique("phys-src"), "orders");
        fixtureAssets.add(physicalAsset);
        UUID sourceColumn = insertColumn(jdbcTemplate, physicalAsset, "id", "id", 1);

        Map<String, Object> createBody = modelPayload(unique("orders_model"), "订单模型", "LOGICAL_MODEL");
        createBody.put("fields", List.of(field("order_id", "BIGINT", "o.id", "订单主键", List.of(sourceColumn))));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", createBody, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID modelId = uuidOf(created, "id");
        modelIds.add(modelId);
        UUID fieldId = UUID.fromString((String) asMap(listOf(created.getBody(), "fields").get(0)).get("id"));

        Long classificationId = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_classification WHERE code = 'L1'", Long.class);
        jdbcTemplate.update(
                "INSERT INTO gov_classification_assignment (target_type, target_id, classification_id, created_by)"
                        + " VALUES ('ASSET', ?, ?, 'test-fixture'), ('COLUMN', ?, ?, 'test-fixture')",
                modelId,
                classificationId,
                fieldId,
                classificationId);

        long assetRule = createRowCountRule(modelId);
        long columnRule = createColumnRule(modelId, fieldId);

        ResponseEntity<Map<String, Object>> blocked = restTemplate.exchange(
                "/api/v1/governance/models/" + modelId,
                org.springframework.http.HttpMethod.DELETE,
                new org.springframework.http.HttpEntity<>(
                        GovernanceTestSupport.authHeaders(adminToken)),
                new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {
                });
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody()).containsEntry("error", "conflict");
        assertThat(count(jdbcTemplate, "SELECT COUNT(*) FROM gov_asset WHERE id = ?", modelId)).isEqualTo(1L);

        // Rules on the model's columns also protect the model from deletion.
        ResponseEntity<String> deleteAssetRule = delete(
                restTemplate, "/api/v1/governance/quality/rules/" + assetRule, adminToken);
        assertThat(deleteAssetRule.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        ResponseEntity<String> stillBlocked = delete(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken);
        assertThat(stillBlocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        ResponseEntity<String> deleteColumnRule = delete(
                restTemplate, "/api/v1/governance/quality/rules/" + columnRule, adminToken);
        assertThat(deleteColumnRule.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(count(jdbcTemplate, "SELECT COUNT(*) FROM gov_asset WHERE id = ?", modelId)).isZero();
        assertThat(count(jdbcTemplate, "SELECT COUNT(*) FROM gov_column WHERE asset_id = ?", modelId)).isZero();
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_lineage_edge WHERE source_id = ? OR target_id = ?",
                fieldId,
                fieldId)).isZero();
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_classification_assignment WHERE target_id IN (?, ?)",
                modelId,
                fieldId)).isZero();
        assertThat(count(jdbcTemplate, "SELECT COUNT(*) FROM gov_quality_rule WHERE asset_id = ?", modelId)).isZero();

        ResponseEntity<String> deleteAgain = delete(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken);
        assertThat(deleteAgain.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void listsModelsWithFiltersPaginationAndValidation() {
        String marker = unique("listmarker");
        ResponseEntity<Map<String, Object>> first = post(
                restTemplate,
                "/api/v1/governance/models",
                modelPayload(marker + "_a", "列表模型 A", "LOGICAL_MODEL"),
                adminToken);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID firstId = uuidOf(first, "id");
        modelIds.add(firstId);

        Map<String, Object> disabled = modelPayload(marker + "_b", "列表模型 B", "LOGICAL_MODEL");
        disabled.put("enabled", false);
        ResponseEntity<Map<String, Object>> second = post(
                restTemplate, "/api/v1/governance/models", disabled, adminToken);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID secondId = uuidOf(second, "id");
        modelIds.add(secondId);

        ResponseEntity<Map<String, Object>> keyword = get(
                restTemplate, "/api/v1/governance/models?keyword=" + marker, adminToken);
        assertThat(keyword.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(keyword)).isEqualTo(2L);
        assertThat(items(keyword)).hasSize(2);
        assertThat(keyword.getBody()).containsEntry("page", 1).containsEntry("size", 20);

        ResponseEntity<Map<String, Object>> disabledOnly = get(
                restTemplate, "/api/v1/governance/models?keyword=" + marker + "&enabled=false", adminToken);
        assertThat(total(disabledOnly)).isEqualTo(1L);
        assertThat(items(disabledOnly)).hasSize(1);
        assertThat(items(disabledOnly).get(0).get("id")).isEqualTo(secondId.toString());

        ResponseEntity<Map<String, Object>> wrongType = get(
                restTemplate,
                "/api/v1/governance/models?keyword=" + marker + "&assetType=WIDE_TABLE",
                adminToken);
        assertThat(total(wrongType)).isZero();

        ResponseEntity<Map<String, Object>> firstPage = get(
                restTemplate, "/api/v1/governance/models?keyword=" + marker + "&page=1&size=1", adminToken);
        assertThat(total(firstPage)).isEqualTo(2L);
        assertThat(items(firstPage)).hasSize(1);
        assertThat(firstPage.getBody()).containsEntry("page", 1).containsEntry("size", 1);
        ResponseEntity<Map<String, Object>> secondPage = get(
                restTemplate, "/api/v1/governance/models?keyword=" + marker + "&page=2&size=1", adminToken);
        assertThat(items(secondPage)).hasSize(1);
        assertThat(items(secondPage).get(0).get("id"))
                .isNotEqualTo(items(firstPage).get(0).get("id"));

        assertThat(get(restTemplate, "/api/v1/governance/models?page=0", adminToken).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/governance/models?size=0", adminToken).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/governance/models?assetType=PHYSICAL_TABLE", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<Map<String, Object>> missing = get(
                restTemplate, "/api/v1/governance/models/" + UUID.randomUUID(), adminToken);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody()).containsKeys("error", "message");
        assertThat(get(restTemplate, "/api/v1/governance/models/not-a-uuid", adminToken).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        // A model code collision is a conflict (codes are unique across assets).
        ResponseEntity<Map<String, Object>> collision = post(
                restTemplate,
                "/api/v1/governance/models",
                modelPayload(marker + "_a", "重复编码", "LOGICAL_MODEL"),
                adminToken);
        assertThat(collision.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(collision.getBody()).containsEntry("error", "conflict");
        assertThat((String) collision.getBody().get("message"))
                .contains("already exists", marker + "_a", "LOGICAL_MODEL");

        // Missing name is rejected.
        Map<String, Object> noName = modelPayload(unique("noname"), "x", "LOGICAL_MODEL");
        noName.remove("name");
        ResponseEntity<Map<String, Object>> invalid = post(
                restTemplate, "/api/v1/governance/models", noName, adminToken);
        assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(invalid.getBody()).containsKeys("error", "message");
    }

    @Test
    void updatesWideTableTargetFieldsAndClearsExplicitNulls() {
        long dataSourceA = insertDataSource(jdbcTemplate, unique("ds-target-a"));
        long dataSourceB = insertDataSource(jdbcTemplate, unique("ds-target-b"));
        dataSourceIds.add(dataSourceA);
        dataSourceIds.add(dataSourceB);
        UUID physicalAsset = insertPhysicalAsset(jdbcTemplate, unique("phys-wide"), "orders");
        fixtureAssets.add(physicalAsset);
        UUID sourceColumn = insertColumn(jdbcTemplate, physicalAsset, "id", "id", 1);

        String code = unique("wide_target");
        Map<String, Object> body = modelPayload(code, "宽表目标", "WIDE_TABLE");
        body.put("targetSourceId", dataSourceA);
        body.put("targetTableName", "wide_orders");
        body.put("fields", List.of(field("order_id", "BIGINT", "o.id", "订单主键", List.of(sourceColumn))));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID modelId = uuidOf(created, "id");
        modelIds.add(modelId);
        UUID fieldId = UUID.fromString((String) asMap(listOf(created.getBody(), "fields").get(0)).get("id"));
        assertThat(targetSourceIdOf(created.getBody())).isEqualTo(dataSourceA);
        assertThat(created.getBody()).containsEntry("targetTableName", "wide_orders");

        // Omitting the target properties keeps the stored target (partial update).
        Map<String, Object> renameOnly = new LinkedHashMap<>();
        renameOnly.put("name", "宽表目标（改名）");
        ResponseEntity<Map<String, Object>> renamed = put(
                restTemplate, "/api/v1/governance/models/" + modelId, renameOnly, adminToken);
        assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(renamed.getBody()).containsEntry("name", "宽表目标（改名）");
        assertThat(targetSourceIdOf(renamed.getBody())).isEqualTo(dataSourceA);
        assertThat(renamed.getBody()).containsEntry("targetTableName", "wide_orders");

        // An explicit JSON null clears the target fields.
        Map<String, Object> clearTarget = new LinkedHashMap<>();
        clearTarget.put("targetSourceId", null);
        clearTarget.put("targetTableName", null);
        ResponseEntity<Map<String, Object>> cleared = put(
                restTemplate, "/api/v1/governance/models/" + modelId, clearTarget, adminToken);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cleared.getBody()).containsEntry("targetSourceId", null);
        assertThat(cleared.getBody()).containsEntry("targetTableName", null);
        assertThat(cleared.getBody())
                .containsEntry("name", "宽表目标（改名）")
                .containsEntry("assetType", "WIDE_TABLE");
        Map<String, Object> clearedRow = jdbcTemplate.queryForMap(
                "SELECT target_source_id, target_table_name FROM gov_asset WHERE id = ?", modelId);
        assertThat(clearedRow.get("target_source_id")).isNull();
        assertThat(clearedRow.get("target_table_name")).isNull();

        // The target can be set again, and cleared one property at a time.
        Map<String, Object> setTarget = new LinkedHashMap<>();
        setTarget.put("targetSourceId", dataSourceB);
        setTarget.put("targetTableName", "wide_orders_v2");
        ResponseEntity<Map<String, Object>> retargeted = put(
                restTemplate, "/api/v1/governance/models/" + modelId, setTarget, adminToken);
        assertThat(retargeted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(targetSourceIdOf(retargeted.getBody())).isEqualTo(dataSourceB);
        assertThat(retargeted.getBody()).containsEntry("targetTableName", "wide_orders_v2");

        Map<String, Object> clearSourceOnly = new LinkedHashMap<>();
        clearSourceOnly.put("targetSourceId", null);
        ResponseEntity<Map<String, Object>> sourceCleared = put(
                restTemplate, "/api/v1/governance/models/" + modelId, clearSourceOnly, adminToken);
        assertThat(sourceCleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sourceCleared.getBody()).containsEntry("targetSourceId", null);
        assertThat(sourceCleared.getBody()).containsEntry("targetTableName", "wide_orders_v2");

        Map<String, Object> clearTableOnly = new LinkedHashMap<>();
        clearTableOnly.put("targetTableName", "");
        ResponseEntity<Map<String, Object>> tableCleared = put(
                restTemplate, "/api/v1/governance/models/" + modelId, clearTableOnly, adminToken);
        assertThat(tableCleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(tableCleared.getBody()).containsEntry("targetSourceId", null);
        assertThat(tableCleared.getBody()).containsEntry("targetTableName", null);

        // Unknown target data sources are still rejected; fields are untouched.
        Map<String, Object> unknownTarget = new LinkedHashMap<>();
        unknownTarget.put("targetSourceId", 999999999L);
        ResponseEntity<Map<String, Object>> rejected = put(
                restTemplate, "/api/v1/governance/models/" + modelId, unknownTarget, adminToken);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken);
        assertThat(listOf(detail.getBody(), "fields")).hasSize(1);
        assertThat(asMap(listOf(detail.getBody(), "fields").get(0)).get("id"))
                .isEqualTo(fieldId.toString());
        assertThat(asMap(listOf(detail.getBody(), "fields").get(0)).get("sourceColumnIds"))
                .isEqualTo(List.of(sourceColumn.toString()));
    }

    @Test
    void rejectsModelCodeThatConflictsWithPhysicalAsset() {
        String physicalCode = unique("phys-conflict");
        UUID physicalAsset = insertPhysicalAsset(jdbcTemplate, physicalCode, "orders");
        fixtureAssets.add(physicalAsset);

        ResponseEntity<Map<String, Object>> conflict = post(
                restTemplate,
                "/api/v1/governance/models",
                modelPayload(physicalCode, "冲突模型", "LOGICAL_MODEL"),
                adminToken);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody()).containsEntry("error", "conflict");
        assertThat((String) conflict.getBody().get("message"))
                .contains("already exists", physicalCode, "PHYSICAL_TABLE");
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_asset WHERE code = ?", physicalCode)).isEqualTo(1L);
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_asset WHERE code = ? AND asset_type = 'LOGICAL_MODEL'",
                physicalCode)).isZero();
    }

    @Test
    void createdModelIsVisibleThroughCatalogApi() {
        UUID physicalAsset = insertPhysicalAsset(jdbcTemplate, unique("phys-catalog"), "orders");
        fixtureAssets.add(physicalAsset);
        UUID sourceColumn = insertColumn(jdbcTemplate, physicalAsset, "id", "id", 1);

        String code = unique("catalog_model");
        Map<String, Object> body = modelPayload(code, "目录可见模型", "LOGICAL_MODEL");
        body.put("fields", List.of(field("order_id", "BIGINT", "o.id", "订单主键", List.of(sourceColumn))));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID modelId = uuidOf(created, "id");
        modelIds.add(modelId);

        // The Phase 4A catalog (JPA read side) sees the 4B model rows in the
        // shared gov_asset/gov_column tables, including columns and lineage
        // metadata exposed through the detail endpoint.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/assets/" + modelId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody())
                .containsEntry("id", modelId.toString())
                .containsEntry("assetType", "LOGICAL_MODEL")
                .containsEntry("code", code)
                .containsEntry("name", "目录可见模型")
                .containsEntry("enabled", true)
                .containsEntry("active", true)
                .containsEntry("columnCount", 1)
                .containsEntry("sourceId", null)
                .containsEntry("physicalName", null);
        List<?> columns = listOf(detail.getBody(), "columns");
        assertThat(columns).hasSize(1);
        assertThat(asMap(columns.get(0)))
                .containsEntry("name", "order_id")
                .containsEntry("dataType", "BIGINT")
                .containsEntry("expression", "o.id")
                .containsEntry("description", "订单主键")
                .containsEntry("active", true);

        ResponseEntity<Map<String, Object>> catalogList = get(
                restTemplate,
                "/api/v1/governance/assets?assetType=LOGICAL_MODEL&keyword=" + code,
                adminToken);
        assertThat(catalogList.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(catalogList)).isEqualTo(1L);
        assertThat(items(catalogList).get(0))
                .containsEntry("id", modelId.toString())
                .containsEntry("assetType", "LOGICAL_MODEL")
                .containsEntry("enabled", true);
    }

    private long createRowCountRule(UUID assetId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assetId", assetId);
        body.put("name", "行数检查");
        body.put("ruleType", "ROW_COUNT");
        body.put("params", Map.of("minRows", 1));
        body.put("severity", "ERROR");
        body.put("enabled", true);
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/quality/rules", body, adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = idOf(response);
        ruleIds.add(id);
        return id;
    }

    private long createColumnRule(UUID assetId, UUID columnId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assetId", assetId);
        body.put("columnId", columnId);
        body.put("name", "列唯一");
        body.put("ruleType", "UNIQUE");
        body.put("params", Map.of());
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/quality/rules", body, adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = idOf(response);
        ruleIds.add(id);
        return id;
    }

    private static Map<String, Object> modelPayload(String code, String name, String assetType) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", name);
        body.put("assetType", assetType);
        body.put("description", "desc");
        body.put("enabled", true);
        body.put("definitionSql", "select 1");
        body.put("targetSourceId", null);
        body.put("targetTableName", null);
        body.put("fields", List.of());
        return body;
    }

    private static long targetSourceIdOf(Map<String, Object> body) {
        Object value = body.get("targetSourceId");
        assertThat(value).isInstanceOf(Number.class);
        return ((Number) value).longValue();
    }

    private static Map<String, Object> field(
            String name, String dataType, String expression, String description, List<UUID> sourceColumnIds) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("name", name);
        field.put("dataType", dataType);
        field.put("expression", expression);
        field.put("description", description);
        field.put("sourceColumnIds", sourceColumnIds);
        return field;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        assertThat(value).isInstanceOf(Map.class);
        return (Map<String, Object>) value;
    }
}
