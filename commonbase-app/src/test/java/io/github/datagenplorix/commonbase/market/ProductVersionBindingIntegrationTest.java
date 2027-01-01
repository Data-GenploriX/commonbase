package io.github.datagenplorix.commonbase.market;

import static io.github.datagenplorix.commonbase.market.MarketTestSupport.asMap;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.assertError;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.get;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.items;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.listOf;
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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.MarketActor;
import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.PublishedProduct;

/**
 * Phase 8 H1 hardening: every product version freezes its approved field
 * binding scope ({@code field_bindings}: fieldId, fieldName, sourceColumnId,
 * dataType, order). Delivery, catalog and approval revalidate the snapshot
 * against the current dataset and fail closed (409, "resubmit and republish")
 * on any mapping change or a missing legacy snapshot. Data policies are still
 * evaluated on the current (now consistent) field mapping, and republishing a
 * new version with fresh bindings restores delivery.
 */
class ProductVersionBindingIntegrationTest extends MarketIntegrationTestBase {

    private static final List<String> FIELD_KEYS = List.of(
            "id", "customer_name", "phone", "email", "balance", "status", "note");
    private static final Map<String, String> COLUMN_KEYS = Map.of(
            "id", "id",
            "customer_name", "name",
            "phone", "phone",
            "email", "email",
            "balance", "balance",
            "status", "status",
            "note", "note");

    private final Map<String, String> currentNames = new LinkedHashMap<>();
    private final Map<String, UUID> currentSources = new LinkedHashMap<>();
    private final Map<String, String> currentDataTypes = new LinkedHashMap<>();

    @BeforeEach
    void initDatasetFieldState() {
        for (String key : FIELD_KEYS) {
            currentNames.put(key, key);
            currentSources.put(key, customerColumns.get(COLUMN_KEYS.get(key)));
        }
    }

    // ------------------------------------------------------------------
    // H1: source column remap
    // ------------------------------------------------------------------

    @Test
    void sourceColumnIdChangeFailsClosedUntilResubmittedAndCurrentColumnPolicyApplies() {
        List<UUID> productFields = List.of(
                fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("phone"));
        PublishedProduct stale = publishProduct("market-bind-src", productFields, "API");
        DatasetFixture healthyDataset = createSecondDataset();
        PublishedProduct healthy = publishOnDataset("market-bind-healthy", healthyDataset, "API");
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        grantFor(stale.id(), consumer, approver);
        grantFor(healthy.id(), consumer, approver);

        // Both products are catalog-visible and deliverable with the original mapping.
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?category=sales&size=200", consumer.token())))
                .isEqualTo(2L);
        assertThat(query(consumer, stale.id(), mapOf(
                "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name")))).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // A policy on the column customer_name is about to be remapped to: it
        // does not apply yet because the current binding still points at name.
        createColumnPolicy(consumer.userId(), customerColumns.get("note"), "QUERY", "DENY", null);
        assertThat(query(consumer, stale.id(), mapOf(
                "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name")))).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // Remap dataset field customer_name (same fieldId/alias) to the note column.
        currentSources.put("customer_name", customerColumns.get("note"));
        applyDatasetFields();

        // Catalog excludes the product whose frozen bindings no longer match,
        // including from total (the healthy product is still listed).
        ResponseEntity<Map<String, Object>> catalogAfter = get(
                restTemplate, "/api/v1/market/catalog?category=sales&size=200", consumer.token());
        assertThat(catalogAfter.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(catalogAfter)).isEqualTo(1L);
        assertThat(asMap(items(catalogAfter).get(0))).containsEntry("id", healthy.id().toString());
        ResponseEntity<Map<String, Object>> staleByKeyword = get(
                restTemplate, "/api/v1/market/catalog?keyword=" + stale.code(), consumer.token());
        assertThat(total(staleByKeyword)).isZero();
        assertThat(items(staleByKeyword)).isEmpty();
        ResponseEntity<Map<String, Object>> staleDetail = get(
                restTemplate, "/api/v1/market/catalog/" + stale.id(), consumer.token());
        assertError(staleDetail, HttpStatus.CONFLICT, "conflict");
        assertThat((String) staleDetail.getBody().get("message"))
                .contains("unavailable").contains("resubmit").contains("no longer matches the dataset");

        // Delivery fails closed (409) for every request, even one that only
        // selects unchanged fields, and never reaches the engine.
        ResponseEntity<Map<String, Object>> blocked = query(consumer, stale.id(), mapOf(
                "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name"))));
        assertError(blocked, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blocked.getBody().get("message"))
                .contains("no longer matches the dataset").contains("resubmit");
        assertThat(blocked.getBody().toString()).doesNotContain("Alice").doesNotContain("plain");
        ResponseEntity<Map<String, Object>> blockedIdOnly = query(consumer, stale.id(), mapOf(
                "fields", List.of(fieldIds.get("id"))));
        assertError(blockedIdOnly, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blockedIdOnly.getBody().get("message")).contains("resubmit");
        assertThat(failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY"))
                .filteredOn(detail -> detail.contains("reason=binding_mismatch")).hasSize(2);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "success"))
                .hasSize(2); // only the two pre-change queries reached the engine
        // The healthy product on the other dataset is unaffected.
        assertThat(query(consumer, healthy.id(), mapOf("fields", List.of(
                healthyDataset.fieldIds().get("id"), healthyDataset.fieldIds().get("customer_name"))))
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // Republish: offline -> submit v2 (new snapshot built from current
        // mapping) -> independent approval -> PUBLISHED; old version superseded.
        ResponseEntity<Map<String, Object>> approvedV2 = submitAndApproveAfterOffline(stale.id());
        assertThat(approvedV2.getBody())
                .containsEntry("status", "PUBLISHED")
                .containsEntry("publishedVersionNo", 2);
        UUID version2 = uuidOf(approvedV2, "publishedVersionId");
        assertThat(version2).isNotEqualTo(stale.versionId());
        ResponseEntity<Map<String, Object>> productDetail = get(
                restTemplate, "/api/v1/market/products/" + stale.id(), adminToken);
        assertThat(versionAt(productDetail, 0)).containsEntry("id", version2.toString())
                .containsEntry("status", "PUBLISHED");
        assertThat(versionAt(productDetail, 1)).containsEntry("id", stale.versionId().toString())
                .containsEntry("status", "SUPERSEDED");
        // The new snapshot freeze includes the new source column.
        JsonNode bindings = readBindings(version2);
        assertThat(bindings.size()).isEqualTo(3);
        assertThat(bindings.get(1).get("fieldName").asString()).isEqualTo("customer_name");
        assertThat(bindings.get(1).get("sourceColumnId").asString())
                .isEqualTo(customerColumns.get("note").toString());

        // Catalog is restored. QUERY policy on the (new) current column hides
        // customer_name from allowedFields; EXPORT policy has no DENY so the
        // field stays in exportAllowedFields. fieldIds remains the QUERY-visible
        // list and export metadata comes from the frozen snapshot.
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?category=sales&size=200", consumer.token())))
                .isEqualTo(2L);
        ResponseEntity<Map<String, Object>> detailAfter = get(
                restTemplate, "/api/v1/market/catalog/" + stale.id(), consumer.token());
        assertThat(detailAfter.getStatusCode()).as("catalog after resubmit: %s", detailAfter.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(allowedFieldNames(detailAfter.getBody())).containsExactly("id", "phone");
        assertThat(exportFieldNames(detailAfter.getBody())).containsExactly("id", "customer_name", "phone");
        assertThat(listOf(detailAfter.getBody(), "fieldIds").stream().map(String::valueOf).toList())
                .containsExactly(fieldIds.get("id").toString(), fieldIds.get("phone").toString());
        assertThat(fieldByName(detailAfter.getBody(), "exportAllowedFields", "customer_name"))
                .containsEntry("masked", false)
                .containsEntry("dataType", "VARCHAR(64)")
                .containsEntry("fieldId", fieldIds.get("customer_name").toString());

        // Data policy is enforced on the current mapping: selecting the remapped
        // field hits the DENY on the note column; unchanged fields still work.
        ResponseEntity<Map<String, Object>> deniedAfter = query(consumer, stale.id(), mapOf(
                "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name"))));
        assertError(deniedAfter, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedAfter.getBody().get("message"))
                .contains("column access denied").contains(customerColumns.get("note").toString());
        assertThat(deniedAfter.getBody().toString()).doesNotContain("Alice").doesNotContain("plain");
        ResponseEntity<Map<String, Object>> okAfter = query(consumer, stale.id(), mapOf(
                "fields", List.of(fieldIds.get("id"), fieldIds.get("phone"))));
        assertThat(okAfter.getStatusCode()).as("post-resubmit allowed query: %s", okAfter.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(columnNames(okAfter)).containsExactly("id", "phone");
        assertThat(listOf(okAfter.getBody(), "rows")).hasSize(5);

        // Audit closure: 4 successful MKT queries, 2 binding_mismatch failures
        // (pre-engine) and 1 engine permission failure on the current column.
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "success")).isEqualTo(4);
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "failed")).isEqualTo(3);
        List<String> failureReasons = failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY");
        assertThat(failureReasons).filteredOn(detail -> detail.contains("reason=binding_mismatch")).hasSize(2);
        assertThat(failureReasons).filteredOn(detail -> detail.contains("reason=engine_permission_denied"))
                .hasSize(1);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "success")).hasSize(4);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "failed")).hasSize(1);
        List<Map<String, Object>> denyAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username(), "POLICY_DENY", "denied");
        assertThat(denyAudits).hasSize(1);
        assertThat((String) denyAudits.get(0).get("detail"))
                .contains("action=QUERY").contains("columnIds=" + customerColumns.get("note"));
        for (Map<String, Object> row : MarketTestSupport.auditRows(jdbcTemplate, consumer.username())) {
            String detail = String.valueOf(row.get("detail"));
            assertThat(detail).doesNotContain("Alice").doesNotContain("plain").doesNotContain("12345.67");
        }
    }

    // ------------------------------------------------------------------
    // H1: alias + data type changes
    // ------------------------------------------------------------------

    @Test
    void fieldAliasAndDataTypeChangesFailClosedUntilRepublished() {
        List<UUID> productFields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        PublishedProduct product = publishProduct("market-bind-alias", productFields, "API");
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        grantFor(product.id(), consumer, approver);

        ResponseEntity<Map<String, Object>> initial = query(consumer, product.id(), mapOf());
        assertThat(initial.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(columnNames(initial)).containsExactly("id", "customer_name");

        // Alias change only (same field UUID, same source column).
        currentNames.put("customer_name", "customer_full_name");
        applyDatasetFields();
        ResponseEntity<Map<String, Object>> aliasDetail = get(
                restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token());
        assertError(aliasDetail, HttpStatus.CONFLICT, "conflict");
        assertThat((String) aliasDetail.getBody().get("message")).contains("resubmit");
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + product.code(), consumer.token())))
                .isZero();
        ResponseEntity<Map<String, Object>> aliasBlocked = query(consumer, product.id(), mapOf());
        assertError(aliasBlocked, HttpStatus.CONFLICT, "conflict");
        assertThat((String) aliasBlocked.getBody().get("message"))
                .contains("no longer matches the dataset").contains("resubmit");
        assertThat(failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY"))
                .filteredOn(detail -> detail.contains("reason=binding_mismatch")).hasSize(1);

        // Republish v2: the new snapshot freezes the new alias; default query
        // columns come from the current (matching) dataset definition.
        ResponseEntity<Map<String, Object>> approvedV2 = submitAndApproveAfterOffline(product.id());
        assertThat(approvedV2.getBody()).containsEntry("publishedVersionNo", 2);
        ResponseEntity<Map<String, Object>> afterAlias = query(consumer, product.id(), mapOf());
        assertThat(afterAlias.getStatusCode()).as("query after alias republish: %s", afterAlias.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(columnNames(afterAlias)).containsExactly("id", "customer_full_name");
        assertThat(listOf(afterAlias.getBody(), "rows")).hasSize(5);
        ResponseEntity<Map<String, Object>> catalogV2 = get(
                restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token());
        assertThat(catalogV2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(allowedFieldNames(catalogV2.getBody())).containsExactly("id", "customer_full_name");
        assertThat(exportFieldNames(catalogV2.getBody())).containsExactly("id", "customer_full_name");
        assertThat(listOf(catalogV2.getBody(), "fieldIds").stream().map(String::valueOf).toList())
                .containsExactly(fieldIds.get("id").toString(), fieldIds.get("customer_name").toString());
        // The v2 snapshot stores the new alias and the (unchanged) original type.
        JsonNode v2Bindings = readBindings(uuidOf(approvedV2, "publishedVersionId"));
        assertThat(v2Bindings.get(1).get("fieldName").asString()).isEqualTo("customer_full_name");
        assertThat(v2Bindings.get(1).get("dataType").asString()).isEqualTo("VARCHAR(64)");

        // Data type change: the frozen dataType no longer matches -> fail closed.
        currentDataTypes.put("customer_name", "TEXT");
        applyDatasetFields();
        assertError(get(restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token()),
                HttpStatus.CONFLICT, "conflict");
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + product.code(), consumer.token())))
                .isZero();
        ResponseEntity<Map<String, Object>> typeBlocked = query(consumer, product.id(), mapOf());
        assertError(typeBlocked, HttpStatus.CONFLICT, "conflict");
        assertThat((String) typeBlocked.getBody().get("message"))
                .contains("no longer matches the dataset").contains("resubmit");
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "failed")).isEmpty();
        assertThat(failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY"))
                .filteredOn(detail -> detail.contains("reason=binding_mismatch")).hasSize(2);

        // Republish v3: the new snapshot freezes the new data type; delivery recovers.
        ResponseEntity<Map<String, Object>> approvedV3 = submitAndApproveAfterOffline(product.id());
        assertThat(approvedV3.getBody())
                .containsEntry("publishedVersionNo", 3)
                .containsEntry("status", "PUBLISHED");
        assertThat(listOf(approvedV3.getBody(), "versions")).hasSize(3);
        assertThat(versionAt(approvedV3, 0)).containsEntry("status", "PUBLISHED");
        assertThat(versionAt(approvedV3, 1)).containsEntry("status", "SUPERSEDED");
        assertThat(versionAt(approvedV3, 2)).containsEntry("status", "SUPERSEDED");
        JsonNode v3Bindings = readBindings(uuidOf(approvedV3, "publishedVersionId"));
        assertThat(v3Bindings.get(1).get("dataType").asString()).isEqualTo("TEXT");
        ResponseEntity<Map<String, Object>> afterType = query(consumer, product.id(), mapOf());
        assertThat(afterType.getStatusCode()).as("query after datatype republish: %s", afterType.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(columnNames(afterType)).containsExactly("id", "customer_full_name");
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + product.code(), consumer.token())))
                .isEqualTo(1L);
        assertThat(allowedFieldNames(get(restTemplate, "/api/v1/market/catalog/" + product.id(),
                consumer.token()).getBody())).containsExactly("id", "customer_full_name");

        // Audit closure: 3 delivered queries; 2 pre-engine binding failures.
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "success")).isEqualTo(3);
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "failed")).isEqualTo(2);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "success")).hasSize(3);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "failed")).isEmpty();
        assertThat(count("test-admin", "MKT_PRODUCT_OFFLINE", "success")).isEqualTo(2);
        assertThat(count("test-admin", "MKT_PRODUCT_SUBMIT", "success")).isEqualTo(3);
        assertThat(count(approver.username(), "MKT_GRANT_CREATE", "success")).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // H1: legacy / missing / malformed snapshots
    // ------------------------------------------------------------------

    @Test
    void legacyEmptyAndMalformedSnapshotsFailClosedOnDeliveryCatalogAndApproval() {
        List<UUID> productFields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        MarketActor consumer = consumer();
        MarketActor approver = approver();

        // --- published legacy version with NULL field_bindings -----------------
        PublishedProduct legacy = publishProduct("market-bind-legacy", productFields, "API");
        grantFor(legacy.id(), consumer, approver);
        jdbcTemplate.update(
                "update mkt_product_version set field_bindings = null where id = ?", legacy.versionId());

        ResponseEntity<Map<String, Object>> blocked = query(consumer, legacy.id(), mapOf(
                "fields", List.of(fieldIds.get("id"))));
        assertError(blocked, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blocked.getBody().get("message"))
                .contains("no field binding snapshot").contains("resubmit");
        assertThat(blocked.getBody().toString()).doesNotContain("Alice");
        assertThat(failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY"))
                .filteredOn(detail -> detail.contains("reason=binding_snapshot_missing")).hasSize(1);
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + legacy.code(), consumer.token())))
                .isZero();
        ResponseEntity<Map<String, Object>> legacyDetail = get(
                restTemplate, "/api/v1/market/catalog/" + legacy.id(), consumer.token());
        assertError(legacyDetail, HttpStatus.CONFLICT, "conflict");
        assertThat((String) legacyDetail.getBody().get("message"))
                .contains("unavailable").contains("no field binding snapshot").contains("resubmit");

        // Re-submit/republish creates a version with a fresh binding snapshot.
        ResponseEntity<Map<String, Object>> approvedV2 = submitAndApproveAfterOffline(legacy.id());
        UUID version2 = uuidOf(approvedV2, "publishedVersionId");
        assertThat(version2).isNotEqualTo(legacy.versionId());
        ResponseEntity<Map<String, Object>> okAfterV2 = query(consumer, legacy.id(), mapOf(
                "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name"))));
        assertThat(okAfterV2.getStatusCode()).as("query after legacy republish: %s", okAfterV2.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(columnNames(okAfterV2)).containsExactly("id", "customer_name");
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + legacy.code(), consumer.token())))
                .isEqualTo(1L);

        // A blank snapshot (empty string) is treated as missing, fail-closed.
        jdbcTemplate.update("update mkt_product_version set field_bindings = '' where id = ?", version2);
        assertError(query(consumer, legacy.id(), mapOf("fields", List.of(fieldIds.get("id")))),
                HttpStatus.CONFLICT, "conflict");
        assertThat(failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY"))
                .filteredOn(detail -> detail.contains("reason=binding_snapshot_missing")).hasSize(2);
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + legacy.code(), consumer.token())))
                .isZero();

        // Malformed / structurally invalid snapshots are also 409, never 500.
        jdbcTemplate.update("update mkt_product_version set field_bindings = 'not-json' where id = ?", version2);
        ResponseEntity<Map<String, Object>> malformed = query(consumer, legacy.id(), mapOf(
                "fields", List.of(fieldIds.get("id"))));
        assertError(malformed, HttpStatus.CONFLICT, "conflict");
        assertThat((String) malformed.getBody().get("message"))
                .contains("malformed").contains("resubmit");
        assertThat(failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY"))
                .filteredOn(detail -> detail.contains("reason=binding_snapshot_invalid")).hasSize(1);
        assertError(get(restTemplate, "/api/v1/market/catalog/" + legacy.id(), consumer.token()),
                HttpStatus.CONFLICT, "conflict");
        // A snapshot for a different field list/order is structurally invalid too.
        jdbcTemplate.update(
                "update mkt_product_version set field_bindings = ? where id = ?",
                "[{\"fieldId\":\"" + fieldIds.get("customer_name") + "\",\"fieldName\":\"customer_name\","
                        + "\"sourceColumnId\":\"" + customerColumns.get("name") + "\",\"dataType\":\"VARCHAR(64)\"}]",
                version2);
        ResponseEntity<Map<String, Object>> wrongShape = query(consumer, legacy.id(), mapOf(
                "fields", List.of(fieldIds.get("id"))));
        assertError(wrongShape, HttpStatus.CONFLICT, "conflict");
        assertThat((String) wrongShape.getBody().get("message"))
                .contains("does not match its field list").contains("resubmit");
        assertThat(failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY"))
                .filteredOn(detail -> detail.contains("reason=binding_snapshot_invalid")).hasSize(2);

        // --- pending legacy version with NULL field_bindings --------------------
        UUID pendingProduct = createDraftProduct(
                adminToken, unique("market-bind-pending"), productFields, "API");
        ResponseEntity<Map<String, Object>> submitted = post(
                restTemplate, "/api/v1/market/products/" + pendingProduct + "/submit", null, adminToken);
        assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.OK);
        UUID pendingVersion = uuidOf(submitted, "pendingVersionId");
        jdbcTemplate.update(
                "update mkt_product_version set field_bindings = null where id = ?", pendingVersion);
        ResponseEntity<Map<String, Object>> blockedApproval = post(
                restTemplate,
                "/api/v1/market/products/" + pendingProduct + "/review",
                mapOf("decision", "APPROVE"),
                reviewer().token());
        assertError(blockedApproval, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blockedApproval.getBody().get("message"))
                .contains("cannot be published").contains("no field binding snapshot").contains("resubmit");
        Map<String, Object> stillPending = get(
                restTemplate, "/api/v1/market/products/" + pendingProduct, adminToken).getBody();
        assertThat(stillPending)
                .containsEntry("status", "PENDING_REVIEW")
                .containsEntry("pendingVersionId", pendingVersion.toString())
                .containsEntry("latestVersionStatus", "PENDING_REVIEW");
        assertThat(stillPending.get("publishedVersionId")).isNull();
        assertThat(versionAt(get(restTemplate, "/api/v1/market/products/" + pendingProduct, adminToken), 0))
                .containsEntry("status", "PENDING_REVIEW");
        assertThat(jdbcTemplate.queryForObject(
                "select field_bindings from mkt_product_version where id = ?", String.class, pendingVersion))
                .isNull();

        // The pending legacy version can be rejected, then resubmitted with a
        // fresh snapshot and approved normally.
        ResponseEntity<Map<String, Object>> rejected = post(
                restTemplate,
                "/api/v1/market/products/" + pendingProduct + "/review",
                mapOf("decision", "REJECT", "comment", "legacy snapshot; resubmit"),
                reviewer().token());
        assertThat(rejected.getStatusCode()).as("reject legacy: %s", rejected.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(rejected.getBody()).containsEntry("status", "DRAFT");
        ResponseEntity<Map<String, Object>> resubmitted = post(
                restTemplate, "/api/v1/market/products/" + pendingProduct + "/submit", null, adminToken);
        assertThat(resubmitted.getStatusCode()).isEqualTo(HttpStatus.OK);
        UUID freshVersion = uuidOf(resubmitted, "pendingVersionId");
        assertThat(freshVersion).isNotEqualTo(pendingVersion);
        assertThat(jdbcTemplate.queryForObject(
                "select field_bindings from mkt_product_version where id = ?", String.class, freshVersion))
                .isNotBlank();
        ResponseEntity<Map<String, Object>> approvedFresh = post(
                restTemplate,
                "/api/v1/market/products/" + pendingProduct + "/review",
                mapOf("decision", "APPROVE"),
                reviewer().token());
        assertThat(approvedFresh.getStatusCode()).as("approve fresh: %s", approvedFresh.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approvedFresh.getBody())
                .containsEntry("status", "PUBLISHED")
                .containsEntry("publishedVersionId", freshVersion.toString());
        grantFor(pendingProduct, consumer, approver);
        ResponseEntity<Map<String, Object>> freshQuery = query(consumer, pendingProduct, mapOf());
        assertThat(freshQuery.getStatusCode()).as("fresh product query: %s", freshQuery.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(columnNames(freshQuery)).containsExactly("id", "customer_name");
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword="
                + get(restTemplate, "/api/v1/market/products/" + pendingProduct, adminToken)
                        .getBody().get("code"), consumer.token()))).isEqualTo(1L);

        // Audit closure: 2 successful deliveries, 2 missing + 2 invalid snapshot
        // failures (all rejected before the engine ran).
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "success")).isEqualTo(2);
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "failed")).isEqualTo(4);
        List<String> failureReasons = failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY");
        assertThat(failureReasons).filteredOn(detail -> detail.contains("reason=binding_snapshot_missing"))
                .hasSize(2);
        assertThat(failureReasons).filteredOn(detail -> detail.contains("reason=binding_snapshot_invalid"))
                .hasSize(2);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "success")).hasSize(2);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "failed")).isEmpty();
    }

    // ------------------------------------------------------------------
    // H1: snapshot content + approval revalidation
    // ------------------------------------------------------------------

    @Test
    void submittedVersionFreezesBindingsAndApprovalRevalidates() throws Exception {
        List<UUID> productFields = List.of(
                fieldIds.get("customer_name"), fieldIds.get("id"), fieldIds.get("phone"));
        String code = unique("market-bind-freeze");
        UUID productId = createDraftProduct(adminToken, code, productFields, "API");
        ResponseEntity<Map<String, Object>> submitted = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, adminToken);
        assertThat(submitted.getStatusCode()).as("submit: %s", submitted.getBody()).isEqualTo(HttpStatus.OK);
        UUID version1 = uuidOf(submitted, "pendingVersionId");

        // The stored snapshot freezes fieldId/fieldName/sourceColumnId/dataType in
        // product field order (customer_name, id, phone - not the dataset order).
        JsonNode bindings = readBindings(version1);
        assertThat(bindings.isArray()).isTrue();
        assertThat(bindings.size()).isEqualTo(3);
        assertBinding(bindings.get(0), fieldIds.get("customer_name"), "customer_name",
                customerColumns.get("name"), "VARCHAR(64)");
        assertBinding(bindings.get(1), fieldIds.get("id"), "id", customerColumns.get("id"), "BIGINT");
        assertBinding(bindings.get(2), fieldIds.get("phone"), "phone",
                customerColumns.get("phone"), "VARCHAR(32)");

        // Mapping changes between submit and review: approval must fail closed and
        // leave the product pending; the reviewer can reject it and the product
        // can be resubmitted with a fresh snapshot.
        currentNames.put("customer_name", "customer_full_name");
        applyDatasetFields();
        ResponseEntity<Map<String, Object>> blockedApproval = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE", "comment", "attempt"),
                reviewer().token());
        assertError(blockedApproval, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blockedApproval.getBody().get("message"))
                .contains("cannot be published").contains("no longer matches the dataset").contains("resubmit");
        Map<String, Object> stillPending = get(
                restTemplate, "/api/v1/market/products/" + productId, adminToken).getBody();
        assertThat(stillPending)
                .containsEntry("status", "PENDING_REVIEW")
                .containsEntry("pendingVersionId", version1.toString())
                .containsEntry("latestVersionStatus", "PENDING_REVIEW");
        assertThat(stillPending.get("publishedVersionId")).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "select status from mkt_product_version where id = ?", String.class, version1))
                .isEqualTo("PENDING_REVIEW");

        ResponseEntity<Map<String, Object>> rejected = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "REJECT", "comment", "dataset alias changed; resubmit"),
                reviewer().token());
        assertThat(rejected.getStatusCode()).as("reject: %s", rejected.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(rejected.getBody()).containsEntry("status", "DRAFT");
        assertThat(rejected.getBody().get("publishedVersionId")).isNull();
        assertThat(versionAt(rejected, 0))
                .containsEntry("id", version1.toString())
                .containsEntry("status", "REJECTED")
                .containsEntry("reviewComment", "dataset alias changed; resubmit");

        // Resubmit builds a new snapshot with the current alias; approval and
        // delivery succeed. Column order follows the product field list.
        ResponseEntity<Map<String, Object>> resubmitted = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, adminToken);
        assertThat(resubmitted.getStatusCode()).as("resubmit: %s", resubmitted.getBody())
                .isEqualTo(HttpStatus.OK);
        UUID version2 = uuidOf(resubmitted, "pendingVersionId");
        assertThat(version2).isNotEqualTo(version1);
        JsonNode v2Bindings = readBindings(version2);
        assertThat(v2Bindings.size()).isEqualTo(3);
        assertBinding(v2Bindings.get(0), fieldIds.get("customer_name"), "customer_full_name",
                customerColumns.get("name"), "VARCHAR(64)");
        assertBinding(v2Bindings.get(1), fieldIds.get("id"), "id", customerColumns.get("id"), "BIGINT");
        assertBinding(v2Bindings.get(2), fieldIds.get("phone"), "phone",
                customerColumns.get("phone"), "VARCHAR(32)");
        ResponseEntity<Map<String, Object>> approved = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE"),
                reviewer().token());
        assertThat(approved.getStatusCode()).as("approve: %s", approved.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody())
                .containsEntry("status", "PUBLISHED")
                .containsEntry("publishedVersionId", version2.toString())
                .containsEntry("publishedVersionNo", 2);
        assertThat(versionAt(approved, 0)).containsEntry("status", "PUBLISHED");
        assertThat(versionAt(approved, 1))
                .containsEntry("id", version1.toString())
                .containsEntry("status", "REJECTED");

        MarketActor consumer = consumer();
        MarketActor approver = approver();
        grantFor(productId, consumer, approver);
        ResponseEntity<Map<String, Object>> defaultQuery = query(consumer, productId, mapOf());
        assertThat(defaultQuery.getStatusCode()).as("query: %s", defaultQuery.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(columnNames(defaultQuery)).containsExactly("customer_full_name", "id", "phone");
        assertThat(listOf(defaultQuery.getBody(), "rows")).hasSize(5);
        ResponseEntity<Map<String, Object>> catalogDetail = get(
                restTemplate, "/api/v1/market/catalog/" + productId, consumer.token());
        assertThat(catalogDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(allowedFieldNames(catalogDetail.getBody()))
                .containsExactly("customer_full_name", "id", "phone");
        assertThat(exportFieldNames(catalogDetail.getBody()))
                .containsExactly("customer_full_name", "id", "phone");

        // Audit closure: only the reject and the final approve succeeded.
        assertThat(count(reviewer().username(), "MKT_PRODUCT_REVIEW", "success")).isEqualTo(2);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, reviewer().username(), "MKT_PRODUCT_REVIEW", "success")
                .stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(detail -> detail.contains("decision=REJECT") && detail.contains("versionNo=1"))
                .anyMatch(detail -> detail.contains("decision=APPROVE") && detail.contains("versionNo=2"));
        assertThat(count(adminTokenActor(), "MKT_PRODUCT_SUBMIT", "success")).isEqualTo(2);
        assertThat(count(adminTokenActor(), "MKT_PRODUCT_OFFLINE", "success")).isZero();
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "MKT_DELIVERY_QUERY", "failed"))
                .isEmpty();
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "success")).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // L1: published version status consistency
    // ------------------------------------------------------------------

    @Test
    void publishedVersionInNonPublishedStatusIsUnavailableEverywhere() {
        List<UUID> productFields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        PublishedProduct product = publishProduct("market-bind-status", productFields, "API");
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        grantFor(product.id(), consumer, approver);
        assertThat(query(consumer, product.id(), mapOf()).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Simulate a corrupt published pointer: the product is PUBLISHED but its
        // published version row is not. Delivery and catalog both fail closed.
        jdbcTemplate.update(
                "update mkt_product_version set status = 'SUPERSEDED' where id = ?", product.versionId());
        ResponseEntity<Map<String, Object>> blocked = query(consumer, product.id(), mapOf());
        assertError(blocked, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blocked.getBody().get("message")).contains("not PUBLISHED");
        assertThat(blocked.getBody().toString()).doesNotContain("Alice");
        assertThat(failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY"))
                .filteredOn(detail -> detail.contains("reason=published_version_invalid")).hasSize(1);
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + product.code(), consumer.token())))
                .isZero();
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token());
        assertError(detail, HttpStatus.CONFLICT, "conflict");
        assertThat((String) detail.getBody().get("message"))
                .contains("unavailable").contains("not in PUBLISHED state");

        // Restoring the version status restores catalog and delivery; the grant
        // never changed and the binding snapshot still matches.
        jdbcTemplate.update(
                "update mkt_product_version set status = 'PUBLISHED' where id = ?", product.versionId());
        assertThat(query(consumer, product.id(), mapOf()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "success")).isEqualTo(2);
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "failed")).isEqualTo(1);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "success")).hasSize(2);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "failed")).isEmpty();
    }

    // ------------------------------------------------------------------
    // M5: schema-version-2 envelope and physical-base compatibility
    // ------------------------------------------------------------------

    @Test
    void newSnapshotEnvelopeFreezesPhysicalBaseAndIgnoresDatasetMetadataEdits() {
        List<UUID> productFields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        PublishedProduct product = publishProduct("market-envelope", productFields, "API");
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        grantFor(product.id(), consumer, approver);

        JsonNode snapshot = readSnapshot(product.versionId());
        assertThat(snapshot.isObject()).isTrue();
        assertThat(snapshot.get("schemaVersion").asInt()).isEqualTo(2);
        JsonNode binding = snapshot.get("binding");
        assertThat(binding.get("assetType").asString()).isEqualTo("PHYSICAL_TABLE");
        assertThat(binding.get("assetId").asString()).isEqualTo(customersAssetId.toString());
        assertThat(binding.get("executionSourceId").isNull()).isTrue();
        assertThat(binding.get("definitionSqlDigest").isNull()).isTrue();
        assertThat(binding.get("bindingFingerprint").asString()).hasSize(64);
        JsonNode fields = snapshot.get("fields");
        assertThat(fields.size()).isEqualTo(2);
        JsonNode first = fields.get(0);
        assertThat(first.get("fieldId").asString()).isEqualTo(fieldIds.get("id").toString());
        assertThat(first.get("physicalSources").isArray()).isTrue();
        assertThat(first.get("physicalSources").size()).isZero();
        assertThat(first.get("resolvedColumnName").asString()).isEqualTo("id");
        assertThat(first.get("resolvedColumnPhysicalName").asString()).isEqualTo("id");

        // Dataset name/description are metadata, not part of the frozen binding.
        ResponseEntity<Map<String, Object>> renamed = put(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId,
                mapOf("name", "Renamed customers dataset", "description", "Renamed metadata"),
                adminToken);
        assertThat(renamed.getStatusCode()).as("rename dataset: %s", renamed.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(query(consumer, product.id(), mapOf()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + product.code(),
                consumer.token()))).isEqualTo(1L);
    }

    @Test
    void legacyArraySnapshotWithMatchingFieldsFailsClosedUntilRepublished() {
        List<UUID> productFields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        PublishedProduct product = publishProduct("market-legacy-array", productFields, "API");
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        grantFor(product.id(), consumer, approver);
        assertThat(query(consumer, product.id(), mapOf()).getStatusCode()).isEqualTo(HttpStatus.OK);

        // A real pre-M5 snapshot: bare array with the matching field list and only
        // the original four frozen attributes (no physical sources/fingerprint).
        String legacy = "[{\"fieldId\":\"" + fieldIds.get("id") + "\",\"fieldName\":\"id\","
                + "\"sourceColumnId\":\"" + customerColumns.get("id") + "\",\"dataType\":\"BIGINT\"},"
                + "{\"fieldId\":\"" + fieldIds.get("customer_name") + "\",\"fieldName\":\"customer_name\","
                + "\"sourceColumnId\":\"" + customerColumns.get("name") + "\",\"dataType\":\"VARCHAR(64)\"}]";
        jdbcTemplate.update(
                "update mkt_product_version set field_bindings = ? where id = ?",
                legacy,
                product.versionId());

        ResponseEntity<Map<String, Object>> blocked = query(consumer, product.id(), mapOf());
        assertError(blocked, HttpStatus.CONFLICT, "conflict");
        assertThat((String) blocked.getBody().get("message"))
                .contains("legacy").contains("reason=binding_snapshot_legacy").contains("resubmit");
        assertThat(failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY"))
                .filteredOn(detail -> detail.contains("reason=binding_snapshot_legacy")).hasSize(1);
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + product.code(),
                consumer.token()))).isZero();
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token());
        assertError(detail, HttpStatus.CONFLICT, "conflict");
        assertThat((String) detail.getBody().get("message"))
                .contains("unavailable").contains("reason=binding_snapshot_legacy").contains("resubmit");

        // Republishing writes the schema-version-2 envelope and restores delivery.
        ResponseEntity<Map<String, Object>> approvedV2 = submitAndApproveAfterOffline(product.id());
        assertThat(approvedV2.getBody()).containsEntry("publishedVersionNo", 2);
        JsonNode newSnapshot = readSnapshot(uuidOf(approvedV2, "publishedVersionId"));
        assertThat(newSnapshot.get("schemaVersion").asInt()).isEqualTo(2);
        assertThat(newSnapshot.get("fields").size()).isEqualTo(2);
        assertThat(query(consumer, product.id(), mapOf()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + product.code(),
                consumer.token()))).isEqualTo(1L);
    }

    // ------------------------------------------------------------------
    // M6a: catalog and delivery share the dataset queryability gate
    // ------------------------------------------------------------------

    @Test
    void catalogAndDeliveryUseSameAvailabilityForDisabledPhysicalDatasetAndSource() {
        List<UUID> productFields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        PublishedProduct product = publishProduct("market-availability", productFields, "API");
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        grantFor(product.id(), consumer, approver);
        String catalogUrl = "/api/v1/market/catalog?keyword=" + product.code();
        assertThat(query(consumer, product.id(), mapOf()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(get(restTemplate, catalogUrl, consumer.token()))).isEqualTo(1L);

        // Disabled dataset: omitted from catalog (and total) and denied by delivery
        // with the same underlying reason.
        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId,
                mapOf("enabled", false),
                adminToken);
        assertThat(disabled.getStatusCode()).as("disable dataset: %s", disabled.getBody())
                .isEqualTo(HttpStatus.OK);
        try {
            assertThat(total(get(restTemplate, catalogUrl, consumer.token()))).isZero();
            ResponseEntity<Map<String, Object>> detail = get(
                    restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token());
            assertError(detail, HttpStatus.CONFLICT, "conflict");
            assertThat((String) detail.getBody().get("message"))
                    .contains("unavailable").contains("dataset is disabled");
            ResponseEntity<Map<String, Object>> blocked = query(consumer, product.id(), mapOf());
            assertError(blocked, HttpStatus.CONFLICT, "conflict");
            assertThat((String) blocked.getBody().get("message")).contains("dataset is disabled");
        } finally {
            ResponseEntity<Map<String, Object>> enabled = put(
                    restTemplate,
                    "/api/v1/analytics/datasets/" + datasetId,
                    mapOf("enabled", true),
                    adminToken);
            assertThat(enabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(total(get(restTemplate, catalogUrl, consumer.token()))).isEqualTo(1L);
        assertThat(query(consumer, product.id(), mapOf()).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Disabled physical data source: the dataset still loads, so catalog and
        // delivery must both apply the shared data-source gate.
        jdbcTemplate.update("update gov_data_source set enabled = false where id = ?", sourceId);
        try {
            assertThat(total(get(restTemplate, catalogUrl, consumer.token()))).isZero();
            ResponseEntity<Map<String, Object>> detail = get(
                    restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token());
            assertError(detail, HttpStatus.CONFLICT, "conflict");
            assertThat((String) detail.getBody().get("message"))
                    .contains("unavailable").contains("data source is disabled");
            ResponseEntity<Map<String, Object>> blocked = query(consumer, product.id(), mapOf());
            assertError(blocked, HttpStatus.CONFLICT, "conflict");
            assertThat((String) blocked.getBody().get("message")).contains("data source is disabled");
        } finally {
            jdbcTemplate.update("update gov_data_source set enabled = true where id = ?", sourceId);
        }
        assertThat(total(get(restTemplate, catalogUrl, consumer.token()))).isEqualTo(1L);
        assertThat(query(consumer, product.id(), mapOf()).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(failedDeliveryReasons(consumer.username(), "MKT_DELIVERY_QUERY"))
                .filteredOn(detail -> detail.contains("reason=dataset_unavailable")).hasSize(2);
    }

    // ------------------------------------------------------------------
    // Dataset fixture helpers
    // ------------------------------------------------------------------

    private record DatasetFixture(UUID datasetId, Map<String, UUID> fieldIds) {
    }

    /** Applies the current field names/source columns/data types to the base dataset. */
    private void applyDatasetFields() {
        List<Map<String, Object>> fields = new ArrayList<>();
        for (String key : FIELD_KEYS) {
            Map<String, Object> field = new LinkedHashMap<>();
            field.put("id", fieldIds.get(key));
            field.put("name", currentNames.get(key));
            field.put("sourceColumnId", currentSources.get(key));
            if (currentDataTypes.containsKey(key)) {
                field.put("dataType", currentDataTypes.get(key));
            }
            fields.add(field);
        }
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId,
                mapOf("fields", fields), adminToken);
        assertThat(updated.getStatusCode()).as("update dataset fields: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(((Number) updated.getBody().get("fieldCount")).longValue()).isEqualTo(FIELD_KEYS.size());
    }

    /** Second dataset over the same physical table (unaffected by base-dataset remaps). */
    private DatasetFixture createSecondDataset() {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("market_ds2"),
                        "name", "Healthy catalog dataset",
                        "description", "Second dataset for catalog availability tests",
                        "assetId", customersAssetId,
                        "enabled", true,
                        "fields", List.of(
                                mapOf("name", "id", "sourceColumnId", customerColumns.get("id")),
                                mapOf("name", "customer_name", "sourceColumnId", customerColumns.get("name")),
                                mapOf("name", "phone", "sourceColumnId", customerColumns.get("phone")))),
                adminToken);
        assertThat(created.getStatusCode()).as("create second dataset: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID id = uuidOf(created, "id");
        datasetIds.add(id);
        Map<String, UUID> fields = new LinkedHashMap<>();
        for (Object entry : listOf(created.getBody(), "fields")) {
            Map<String, Object> field = asMap(entry);
            fields.put((String) field.get("name"), UUID.fromString((String) field.get("id")));
        }
        return new DatasetFixture(id, fields);
    }

    private PublishedProduct publishOnDataset(String codePrefix, DatasetFixture dataset, String deliveryMode) {
        String code = unique(codePrefix);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/market/products",
                mapOf(
                        "code", code,
                        "name", "Product " + code,
                        "description", "Binding test product",
                        "category", "sales",
                        "tags", List.of("binding"),
                        "datasetId", dataset.datasetId(),
                        "fieldIds", new ArrayList<>(dataset.fieldIds().values()),
                        "deliveryMode", deliveryMode),
                adminToken);
        assertThat(created.getStatusCode()).as("create product on second dataset: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID productId = uuidOf(created, "id");
        productIds.add(productId);
        ResponseEntity<Map<String, Object>> submitted = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, adminToken);
        assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.OK);
        UUID versionId = uuidOf(submitted, "pendingVersionId");
        ResponseEntity<Map<String, Object>> reviewed = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE"),
                reviewer().token());
        assertThat(reviewed.getStatusCode()).as("approve product on second dataset: %s", reviewed.getBody())
                .isEqualTo(HttpStatus.OK);
        return new PublishedProduct(productId, code, versionId, 1);
    }

    private ResponseEntity<Map<String, Object>> submitAndApproveAfterOffline(UUID productId) {
        ResponseEntity<Map<String, Object>> offline = post(
                restTemplate, "/api/v1/market/products/" + productId + "/offline", null, adminToken);
        assertThat(offline.getStatusCode()).as("offline: %s", offline.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(offline.getBody()).containsEntry("status", "OFFLINE");
        ResponseEntity<Map<String, Object>> submitted = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, adminToken);
        assertThat(submitted.getStatusCode()).as("submit: %s", submitted.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(submitted.getBody()).containsEntry("status", "PENDING_REVIEW");
        ResponseEntity<Map<String, Object>> approved = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE"),
                reviewer().token());
        assertThat(approved.getStatusCode()).as("approve: %s", approved.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody()).containsEntry("status", "PUBLISHED");
        return approved;
    }

    // ------------------------------------------------------------------
    // Assertion helpers
    // ------------------------------------------------------------------

    private ResponseEntity<Map<String, Object>> query(MarketActor actor, UUID productId, Object body) {
        return post(
                restTemplate, "/api/v1/market/products/" + productId + "/query", body, actor.token());
    }

    private JsonNode readSnapshot(UUID versionId) {
        String raw = jdbcTemplate.queryForObject(
                "select field_bindings from mkt_product_version where id = ?", String.class, versionId);
        assertThat(raw).as("field_bindings for version %s", versionId).isNotBlank();
        try {
            return JsonMapper.builderWithJackson2Defaults().build().readTree(raw);
        } catch (Exception exception) {
            throw new AssertionError("invalid field_bindings JSON: " + raw, exception);
        }
    }

    /**
     * Returns the frozen field list of the schema-version-2 snapshot envelope,
     * asserting the envelope shape on every read.
     */
    private JsonNode readBindings(UUID versionId) {
        JsonNode snapshot = readSnapshot(versionId);
        assertThat(snapshot.isObject()).as("field_bindings envelope: %s", snapshot).isTrue();
        assertThat(snapshot.get("schemaVersion").asInt()).isEqualTo(2);
        assertThat(snapshot.get("binding")).isNotNull();
        assertThat(snapshot.get("binding").get("bindingFingerprint").asString()).hasSize(64);
        JsonNode bindings = snapshot.get("fields");
        assertThat(bindings).isNotNull();
        assertThat(bindings.isArray()).isTrue();
        return bindings;
    }

    private static void assertBinding(
            JsonNode node, UUID fieldId, String fieldName, UUID sourceColumnId, String dataType) {
        assertThat(node.get("fieldId").asString()).isEqualTo(fieldId.toString());
        assertThat(node.get("fieldName").asString()).isEqualTo(fieldName);
        assertThat(node.get("sourceColumnId").asString()).isEqualTo(sourceColumnId.toString());
        assertThat(node.get("dataType").asString()).isEqualTo(dataType);
    }

    private static Map<String, Object> versionAt(ResponseEntity<Map<String, Object>> response, int index) {
        return asMap(listOf(response.getBody(), "versions").get(index));
    }

    private static List<String> columnNames(ResponseEntity<Map<String, Object>> response) {
        return listOf(response.getBody(), "columns").stream()
                .map(entry -> (String) asMap(entry).get("name"))
                .toList();
    }

    private static List<String> allowedFieldNames(Map<String, Object> body) {
        return fieldNames(body, "allowedFields");
    }

    private static List<String> exportFieldNames(Map<String, Object> body) {
        return fieldNames(body, "exportAllowedFields");
    }

    private static List<String> fieldNames(Map<String, Object> body, String key) {
        return listOf(body, key).stream()
                .map(entry -> (String) asMap(entry).get("fieldName"))
                .toList();
    }

    private static Map<String, Object> fieldByName(Map<String, Object> body, String key, String fieldName) {
        return listOf(body, key).stream()
                .map(MarketTestSupport::asMap)
                .filter(field -> fieldName.equals(field.get("fieldName")))
                .findFirst()
                .orElseThrow();
    }

    private long count(String actor, String action, String result) {
        return MarketTestSupport.auditRows(jdbcTemplate, actor).stream()
                .filter(row -> action.equals(row.get("action")) && result.equals(row.get("result")))
                .count();
    }

    private List<String> failedDeliveryReasons(String actor, String action) {
        return MarketTestSupport.auditRows(jdbcTemplate, actor).stream()
                .filter(row -> action.equals(row.get("action")) && "failed".equals(row.get("result")))
                .map(row -> (String) row.get("detail"))
                .toList();
    }

    private static String adminTokenActor() {
        return MarketTestSupport.ADMIN_USERNAME;
    }
}
