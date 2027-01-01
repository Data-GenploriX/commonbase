package io.github.datagenplorix.commonbase.analytics.query;

import static io.github.datagenplorix.commonbase.market.MarketTestSupport.assertError;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.get;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.post;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.put;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.total;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.unique;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsIntegrationTestBase.RestrictedUser;
import io.github.datagenplorix.commonbase.market.MarketTestSupport;

/**
 * Phase 8 M5/M6a: product version bindings must freeze the model/wide-table
 * physical sources and execution binding, and catalog availability must use the
 * same queryability gate as delivery.
 *
 * <p>Fixtures are real governance logical models / materialized wide tables in
 * PostgreSQL (see {@link ModelDatasetTestBase}); products, reviews, grants and
 * deliveries go through the real market REST API, with real RBAC users and
 * JWTs. Products are cleaned up before the shared base teardown removes the
 * datasets and governance fixtures.</p>
 */
class ProductModelBindingIntegrationTest extends ModelDatasetTestBase {

    private final List<UUID> productIds = new ArrayList<>();
    private RestrictedUser reviewer;
    private RestrictedUser consumer;
    private RestrictedUser approver;

    @AfterEach
    void cleanupMarketProducts() {
        for (UUID productId : productIds) {
            MarketTestSupport.cleanupProduct(jdbcTemplate, productId);
        }
        productIds.clear();
    }

    // ------------------------------------------------------------------
    // M5: logical model lineage / definition SQL / execution source
    // ------------------------------------------------------------------

    @Test
    void logicalModelProductFreezesLineageDefinitionSqlAndExecutionSource() {
        ModelFixture model = createCustomerLogicalModel();
        Map<String, UUID> datasetFields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "product_model_binding_ds",
                "Product model binding dataset",
                model.assetId(),
                List.of(
                        field("id", model.fieldIds().get("id")),
                        field("customer_name", model.fieldIds().get("customer_name")),
                        field("email", model.fieldIds().get("email"))),
                datasetFields);
        List<UUID> productFields = List.of(
                datasetFields.get("id"), datasetFields.get("customer_name"), datasetFields.get("email"));
        ProductFixture product = publishProduct("market-model-bind", datasetId, productFields, "API");
        grantFor(product.id());
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(product.code())).isEqualTo(1L);

        // Model/dataset names and descriptions are metadata, not approved bindings.
        assertThat(updateModel(model.assetId(),
                mapOf("name", "Renamed logical model", "description", "Renamed model description"))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(put(restTemplate, "/api/v1/analytics/datasets/" + datasetId,
                mapOf("name", "Renamed model dataset", "description", "Renamed dataset description"),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(product.code())).isEqualTo(1L);

        // 1. Physical lineage remap: same model field, different source column.
        assertThat(updateModelFieldLineage(
                model.assetId(), model.fieldIds().get("email"), List.of(customerColumns.get("note")))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertBindingInvalid(product, "physical_source_mismatch");
        republish(product.id());
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(product.code())).isEqualTo(1L);

        // 2. definitionSql change: execution binding fingerprint changes.
        assertThat(updateModel(model.assetId(),
                mapOf("definitionSql", MODEL_DEFINITION_SQL + " where 1 = 1"))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertBindingInvalid(product, "model_binding_mismatch");
        republish(product.id());
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(product.code())).isEqualTo(1L);

        // 3. execution source change: execution binding fingerprint changes.
        long secondSource = createSecondRealSource();
        assertThat(updateModel(model.assetId(), mapOf("executionSourceId", secondSource))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertBindingInvalid(product, "model_binding_mismatch");
        republish(product.id());
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(product.code())).isEqualTo(1L);
    }

    @Test
    void pendingModelVersionApprovalRejectsChangedLineageAndDefinitionSql() {
        ModelFixture model = createCustomerLogicalModel();
        Map<String, UUID> datasetFields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "product_model_review_ds",
                "Product model review dataset",
                model.assetId(),
                List.of(
                        field("id", model.fieldIds().get("id")),
                        field("email", model.fieldIds().get("email"))),
                datasetFields);
        UUID productId = createProduct("market-model-review", datasetId,
                List.of(datasetFields.get("id"), datasetFields.get("email")), "API");

        // Submit, then remap the model lineage before the reviewer approves.
        UUID version1 = submit(productId);
        assertThat(updateModelFieldLineage(
                model.assetId(), model.fieldIds().get("email"), List.of(customerColumns.get("phone")))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> blocked = review(productId, "APPROVE", "approve attempt");
        assertError(blocked, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blocked.getBody().get("message"))
                .contains("cannot be published")
                .contains("reason=physical_source_mismatch")
                .contains("resubmit");
        assertThat(productStatus(productId)).isEqualTo("PENDING_REVIEW");

        // Reject, resubmit (fresh snapshot), then change definitionSql before approval.
        assertThat(review(productId, "REJECT", "binding changed; resubmit").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        UUID version2 = submit(productId);
        assertThat(updateModel(model.assetId(),
                mapOf("definitionSql", MODEL_DEFINITION_SQL + " where 1 = 1"))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> blockedSql = review(productId, "APPROVE", "second approve attempt");
        assertError(blockedSql, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blockedSql.getBody().get("message"))
                .contains("cannot be published")
                .contains("reason=model_binding_mismatch")
                .contains("resubmit");
        assertThat(productStatus(productId)).isEqualTo("PENDING_REVIEW");
        assertThat(version2).isNotEqualTo(version1);

        // A final fresh version with the current lineage/definition publishes and delivers.
        assertThat(review(productId, "REJECT", "definition SQL changed; resubmit").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        UUID version3 = submit(productId);
        assertThat(version3).isNotEqualTo(version2);
        ResponseEntity<Map<String, Object>> approved = review(productId, "APPROVE", "final approval");
        assertThat(approved.getStatusCode()).as("approve fresh version: %s", approved.getBody())
                .isEqualTo(HttpStatus.OK);
        grantFor(productId);
        assertThat(deliveryQuery(productId).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(productCode(productId))).isEqualTo(1L);
    }

    // ------------------------------------------------------------------
    // M5: wide-table same-target rebuild vs changed target/definition
    // ------------------------------------------------------------------

    @Test
    void wideTableProductSurvivesSameTargetRebuildButRejectsDefinitionOrTargetChange() throws Exception {
        String targetTable = "m5_wide_" + UUID.randomUUID().toString().substring(0, 8);
        WideFixture wide = createMaterializedCustomerWideTable(targetTable);
        Map<String, UUID> datasetFields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "product_wide_binding_ds",
                "Product wide binding dataset",
                wide.assetId(),
                List.of(
                        field("id", wide.fieldIds().get("id")),
                        field("customer_name", wide.fieldIds().get("customer_name"))),
                datasetFields);
        ProductFixture product = publishProduct("market-wide-bind", datasetId,
                List.of(datasetFields.get("id"), datasetFields.get("customer_name")), "API");
        grantFor(product.id());
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(product.code())).isEqualTo(1L);

        // Rebuilding the same target with unchanged configuration/SQL keeps the
        // approved binding valid.
        assertThat(buildWide(wide.assetId())).containsEntry("status", "SUCCEEDED");
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(product.code())).isEqualTo(1L);

        // Changing definitionSql invalidates the frozen execution binding.
        assertThat(updateModel(wide.assetId(),
                mapOf("definitionSql", MODEL_DEFINITION_SQL + " where 1 = 1"))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(buildWide(wide.assetId())).containsEntry("status", "SUCCEEDED");
        assertBindingInvalid(product, "model_binding_mismatch");
        republish(product.id());
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(product.code())).isEqualTo(1L);

        // Changing the target table and rebuilding invalidates the frozen target /
        // materialized asset binding as well.
        String secondTarget = "m5_wide_b_" + UUID.randomUUID().toString().substring(0, 8);
        assertThat(updateModel(wide.assetId(), mapOf("targetTableName", secondTarget))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(buildWide(wide.assetId())).containsEntry("status", "SUCCEEDED");
        UUID secondMaterialized = jdbcTemplate.queryForObject(
                "select materialized_asset_id from gov_asset where id = ?", UUID.class, wide.assetId());
        assertThat(secondMaterialized).isNotNull().isNotEqualTo(wide.materializedAssetId());
        assertBindingInvalid(product, "model_binding_mismatch");
        republish(product.id());
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(product.code())).isEqualTo(1L);

        // M6a: an inactive materialized physical asset is not queryable; catalog
        // and delivery agree on the shared reason.
        jdbcTemplate.update("update gov_asset set active = false where id = ?", secondMaterialized);
        try {
            assertThat(catalogTotal(product.code())).isZero();
            ResponseEntity<Map<String, Object>> detail = get(
                    restTemplate, "/api/v1/market/catalog/" + product.id(), consumer().token());
            assertError(detail, HttpStatus.CONFLICT, "conflict");
            assertThat((String) detail.getBody().get("message"))
                    .contains("unavailable").contains("base asset is inactive");
            ResponseEntity<Map<String, Object>> blocked = deliveryQuery(product.id());
            assertError(blocked, HttpStatus.CONFLICT, "conflict");
            assertThat((String) blocked.getBody().get("message")).contains("base asset is inactive");
        } finally {
            jdbcTemplate.update("update gov_asset set active = true where id = ?", secondMaterialized);
        }
        assertThat(catalogTotal(product.code())).isEqualTo(1L);
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ------------------------------------------------------------------
    // M6a: model base/dataset/source availability gates
    // ------------------------------------------------------------------

    @Test
    void catalogAndDeliveryUseSameAvailabilityForModelBaseDatasetAndSource() {
        ModelFixture model = createCustomerLogicalModel();
        Map<String, UUID> datasetFields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "product_model_availability_ds",
                "Product model availability dataset",
                model.assetId(),
                List.of(
                        field("id", model.fieldIds().get("id")),
                        field("customer_name", model.fieldIds().get("customer_name"))),
                datasetFields);
        ProductFixture product = publishProduct("market-model-avail", datasetId,
                List.of(datasetFields.get("id"), datasetFields.get("customer_name")), "API");
        grantFor(product.id());
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogTotal(product.code())).isEqualTo(1L);

        // Disabled dataset.
        assertThat(put(restTemplate, "/api/v1/analytics/datasets/" + datasetId,
                mapOf("enabled", false), adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        try {
            assertAvailabilityBlocked(product, "dataset is disabled");
        } finally {
            assertThat(put(restTemplate, "/api/v1/analytics/datasets/" + datasetId,
                    mapOf("enabled", true), adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(catalogTotal(product.code())).isEqualTo(1L);
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Disabled model base asset.
        assertThat(updateModel(model.assetId(), mapOf("enabled", false)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        try {
            assertAvailabilityBlocked(product, "base asset is disabled");
        } finally {
            assertThat(updateModel(model.assetId(), mapOf("enabled", true)).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
        }
        assertThat(catalogTotal(product.code())).isEqualTo(1L);
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Inactive model base asset.
        jdbcTemplate.update("update gov_asset set active = false where id = ?", model.assetId());
        try {
            assertAvailabilityBlocked(product, "base asset is inactive");
        } finally {
            jdbcTemplate.update("update gov_asset set active = true where id = ?", model.assetId());
        }
        assertThat(catalogTotal(product.code())).isEqualTo(1L);
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Disabled execution data source.
        jdbcTemplate.update("update gov_data_source set enabled = false where id = ?", sourceId);
        try {
            assertAvailabilityBlocked(product, "execution data source is disabled");
        } finally {
            jdbcTemplate.update("update gov_data_source set enabled = true where id = ?", sourceId);
        }
        assertThat(catalogTotal(product.code())).isEqualTo(1L);
        assertThat(deliveryQuery(product.id()).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(failedDeliveryReasons())
                .filteredOn(detail -> detail.contains("reason=dataset_unavailable"))
                .hasSize(4);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private record ProductFixture(UUID id, String code) {
    }

    private RestrictedUser reviewer() {
        if (reviewer == null) {
            reviewer = createRestrictedUser("market:product:review");
        }
        return reviewer;
    }

    private RestrictedUser consumer() {
        if (consumer == null) {
            consumer = createRestrictedUser(
                    "market:product:read",
                    "market:request:create",
                    "market:request:read",
                    "market:request:cancel",
                    "market:grant:read",
                    "market:delivery:query",
                    "market:delivery:export");
        }
        return consumer;
    }

    private RestrictedUser approver() {
        if (approver == null) {
            approver = createRestrictedUser(
                    "market:request:approve",
                    "market:request:reject",
                    "market:grant:read",
                    "market:grant:revoke");
        }
        return approver;
    }

    private ProductFixture publishProduct(
            String codePrefix, UUID datasetId, List<UUID> fieldIds, String deliveryMode) {
        UUID productId = createProduct(codePrefix, datasetId, fieldIds, deliveryMode);
        submit(productId);
        ResponseEntity<Map<String, Object>> approved = review(productId, "APPROVE", "M5/M6a test approval");
        assertThat(approved.getStatusCode()).as("approve product: %s", approved.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody()).containsEntry("status", "PUBLISHED");
        return new ProductFixture(productId, productCode(productId));
    }

    private UUID createProduct(String codePrefix, UUID datasetId, List<UUID> fieldIds, String deliveryMode) {
        String code = unique(codePrefix);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/market/products",
                mapOf(
                        "code", code,
                        "name", "Product " + code,
                        "description", "M5/M6a model binding test product",
                        "category", "binding",
                        "tags", List.of("m5"),
                        "datasetId", datasetId,
                        "fieldIds", fieldIds,
                        "deliveryMode", deliveryMode),
                adminToken);
        assertThat(created.getStatusCode()).as("create product: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID productId = uuidOf(created, "id");
        productIds.add(productId);
        return productId;
    }

    private UUID submit(UUID productId) {
        ResponseEntity<Map<String, Object>> submitted = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/submit",
                null,
                adminToken);
        assertThat(submitted.getStatusCode()).as("submit product: %s", submitted.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(submitted.getBody()).containsEntry("status", "PENDING_REVIEW");
        return uuidOf(submitted, "pendingVersionId");
    }

    private ResponseEntity<Map<String, Object>> review(UUID productId, String decision, String comment) {
        return post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", decision, "comment", comment),
                reviewer().token());
    }

    private String productStatus(UUID productId) {
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/market/products/" + productId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        return String.valueOf(detail.getBody().get("status"));
    }

    private String productCode(UUID productId) {
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/market/products/" + productId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        return String.valueOf(detail.getBody().get("code"));
    }

    private void grantFor(UUID productId) {
        ResponseEntity<Map<String, Object>> applied = post(
                restTemplate,
                "/api/v1/market/applications",
                mapOf("productId", productId, "purpose", "M5/M6a integration test usage"),
                consumer().token());
        assertThat(applied.getStatusCode()).as("apply for product: %s", applied.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID applicationId = uuidOf(applied, "id");
        ResponseEntity<Map<String, Object>> approved = post(
                restTemplate,
                "/api/v1/market/applications/" + applicationId + "/approve",
                mapOf("comment", "approved for M5/M6a test"),
                approver().token());
        assertThat(approved.getStatusCode()).as("approve application: %s", approved.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<Map<String, Object>> deliveryQuery(UUID productId) {
        return post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/query",
                mapOf(),
                consumer().token());
    }

    private long catalogTotal(String code) {
        ResponseEntity<Map<String, Object>> catalog = get(
                restTemplate,
                "/api/v1/market/catalog?keyword=" + code + "&size=200",
                consumer().token());
        assertThat(catalog.getStatusCode()).as("catalog: %s", catalog.getBody())
                .isEqualTo(HttpStatus.OK);
        return total(catalog);
    }

    private List<String> failedDeliveryReasons() {
        return MarketTestSupport.auditRows(jdbcTemplate, consumer().username()).stream()
                .filter(row -> "MKT_DELIVERY_QUERY".equals(row.get("action"))
                        && "failed".equals(row.get("result")))
                .map(row -> String.valueOf(row.get("detail")))
                .toList();
    }

    private void assertBindingInvalid(ProductFixture product, String reason) {
        long before = failedDeliveryReasons().stream()
                .filter(failed -> failed.contains("reason=" + reason))
                .count();
        ResponseEntity<Map<String, Object>> blocked = deliveryQuery(product.id());
        assertError(blocked, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blocked.getBody().get("message"))
                .contains("reason=" + reason).contains("resubmit").contains("republish");
        assertThat(failedDeliveryReasons().stream()
                .filter(failed -> failed.contains("reason=" + reason))
                .count()).isEqualTo(before + 1);
        assertThat(catalogTotal(product.code())).isZero();
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/market/catalog/" + product.id(), consumer().token());
        assertError(detail, HttpStatus.CONFLICT, "conflict");
        assertThat((String) detail.getBody().get("message"))
                .contains("unavailable").contains("reason=" + reason).contains("resubmit");
    }

    private void assertAvailabilityBlocked(ProductFixture product, String expectedReason) {
        long before = failedDeliveryReasons().stream()
                .filter(failed -> failed.contains("reason=dataset_unavailable"))
                .count();
        assertThat(catalogTotal(product.code())).isZero();
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/market/catalog/" + product.id(), consumer().token());
        assertError(detail, HttpStatus.CONFLICT, "conflict");
        assertThat((String) detail.getBody().get("message"))
                .contains("unavailable").contains(expectedReason);
        ResponseEntity<Map<String, Object>> blocked = deliveryQuery(product.id());
        assertError(blocked, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blocked.getBody().get("message")).contains(expectedReason);
        assertThat(failedDeliveryReasons().stream()
                .filter(failed -> failed.contains("reason=dataset_unavailable"))
                .count()).isEqualTo(before + 1);
    }

    private void republish(UUID productId) {
        ResponseEntity<Map<String, Object>> offline = post(
                restTemplate, "/api/v1/market/products/" + productId + "/offline", null, adminToken);
        assertThat(offline.getStatusCode()).as("offline: %s", offline.getBody()).isEqualTo(HttpStatus.OK);
        submit(productId);
        ResponseEntity<Map<String, Object>> approved = review(productId, "APPROVE", "republished after change");
        assertThat(approved.getStatusCode()).as("republish approve: %s", approved.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody()).containsEntry("status", "PUBLISHED");
    }

    private ResponseEntity<Map<String, Object>> updateModel(UUID assetId, Map<String, Object> body) {
        return put(restTemplate, "/api/v1/governance/models/" + assetId, body, adminToken);
    }

    private ResponseEntity<Map<String, Object>> updateModelFieldLineage(
            UUID assetId, UUID fieldId, List<UUID> sourceColumnIds) {
        return put(
                restTemplate,
                "/api/v1/governance/models/" + assetId + "/fields/" + fieldId,
                mapOf("sourceColumnIds", sourceColumnIds),
                adminToken);
    }

    private Map<String, Object> buildWide(UUID assetId) throws InterruptedException {
        UUID runId = triggerBuild(assetId);
        return awaitBuild(assetId, runId);
    }
}
