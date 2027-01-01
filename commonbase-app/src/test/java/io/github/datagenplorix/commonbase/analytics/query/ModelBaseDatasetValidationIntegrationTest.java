package io.github.datagenplorix.commonbase.analytics.query;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Phase 7C dataset base validation for logical models and wide tables:
 * unbound/disabled models, read-only definitionSql, unmaterialized wide tables
 * and inactive materialized physical assets are rejected with 400; fields must
 * reference columns of the base asset.
 */
class ModelBaseDatasetValidationIntegrationTest extends ModelDatasetTestBase {

    @Test
    void rejectsUnexecutableLogicalModelBases() {
        // Model without executionSourceId is a governance definition only.
        ModelFixture unbound = createLogicalModel(true, MODEL_DEFINITION_SQL, false);
        ResponseEntity<Map<String, Object>> unboundResponse = createDatasetRaw(
                unbound.assetId(), List.of(field("id", unbound.fieldIds().get("id"))));
        assertError(unboundResponse, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) unboundResponse.getBody().get("message"))
                .contains("logical model")
                .contains("executionSourceId");

        // A data-modifying definitionSql is rejected as not executable.
        ModelFixture invalidSql = createCustomerLogicalModel(
                true, "delete from analytics_sample.customers");
        ResponseEntity<Map<String, Object>> invalidSqlResponse = createDatasetRaw(
                invalidSql.assetId(), List.of(field("id", invalidSql.fieldIds().get("id"))));
        assertError(invalidSqlResponse, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) invalidSqlResponse.getBody().get("message"))
                .contains("definitionSql");

        // Disabled model.
        ModelFixture disabled = createCustomerLogicalModel(false, MODEL_DEFINITION_SQL);
        ResponseEntity<Map<String, Object>> disabledResponse = createDatasetRaw(
                disabled.assetId(), List.of(field("id", disabled.fieldIds().get("id"))));
        assertError(disabledResponse, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) disabledResponse.getBody().get("message")).contains("disabled");

        // The field must belong to the model (a physical column is foreign).
        ModelFixture bound = createCustomerLogicalModel();
        ResponseEntity<Map<String, Object>> foreign = createDatasetRaw(
                bound.assetId(), List.of(field("id", customerColumns.get("id"))));
        assertError(foreign, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) foreign.getBody().get("message"))
                .contains("does not belong to the base asset");
    }

    @Test
    void rejectsUnavailableWideTableBases() throws Exception {
        String targetTable = "wide_validation_" + UUID.randomUUID().toString().substring(0, 8);
        ModelFixture wide = createCustomerWideTable(targetTable);

        // Not materialized yet.
        ResponseEntity<Map<String, Object>> notMaterialized = createDatasetRaw(
                wide.assetId(), List.of(field("id", wide.fieldIds().get("id"))));
        assertError(notMaterialized, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) notMaterialized.getBody().get("message"))
                .contains("wide table")
                .contains("not materialized");

        UUID runId = triggerBuild(wide.assetId());
        assertThat(awaitBuild(wide.assetId(), runId)).containsEntry("status", "SUCCEEDED");
        UUID materializedAssetId = jdbcTemplate.queryForObject(
                "select materialized_asset_id from gov_asset where id = ?", UUID.class, wide.assetId());
        assertThat(materializedAssetId).isNotNull();

        // Once materialized the wide table is a valid base.
        ResponseEntity<Map<String, Object>> created = createDatasetRaw(
                wide.assetId(),
                List.of(
                        field("id", wide.fieldIds().get("id")),
                        field("customer", wide.fieldIds().get("customer_name"))));
        assertThat(created.getStatusCode()).as("materialized wide base: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).containsEntry("assetType", "WIDE_TABLE");

        // Disabled wide table is rejected.
        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate,
                "/api/v1/governance/models/" + wide.assetId(),
                mapOf("enabled", false),
                adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> disabledResponse = createDatasetRaw(
                wide.assetId(), List.of(field("id", wide.fieldIds().get("id"))));
        assertError(disabledResponse, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) disabledResponse.getBody().get("message")).contains("disabled");
        put(restTemplate, "/api/v1/governance/models/" + wide.assetId(),
                mapOf("enabled", true), adminToken);

        // An inactive materialized physical asset makes the wide table unavailable.
        jdbcTemplate.update("update gov_asset set active = false where id = ?", materializedAssetId);
        ResponseEntity<Map<String, Object>> inactive = createDatasetRaw(
                wide.assetId(), List.of(field("id", wide.fieldIds().get("id"))));
        assertError(inactive, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) inactive.getBody().get("message")).contains("inactive");
    }

    private ResponseEntity<Map<String, Object>> createDatasetRaw(
            UUID assetId, List<Map<String, Object>> fields) {
        return post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("model_base"),
                        "name", "Model base validation",
                        "assetId", assetId,
                        "fields", fields),
                adminToken);
    }
}
