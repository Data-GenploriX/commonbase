package io.github.datagenplorix.commonbase.market;

import static io.github.datagenplorix.commonbase.market.MarketTestSupport.asMap;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.assertError;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.get;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.listOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.post;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.put;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.unique;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.MarketActor;

/**
 * Phase 8 product lifecycle against real PostgreSQL, exercising the real REST
 * layer, RBAC (real roles/users/JWT), the immutable version snapshots and the
 * catalog. Delivery itself is covered by {@link DeliveryIntegrationTest} and
 * {@link MarketEndToEndIntegrationTest}.
 */
class ProductLifecycleIntegrationTest extends MarketIntegrationTestBase {

    private static final String PRODUCT_MANAGER_PERMISSIONS = "market:product:create";

    // ------------------------------------------------------------------
    // Full lifecycle
    // ------------------------------------------------------------------

    @Test
    void productLifecycleVersionsReviewAndCatalogSnapshot() {
        MarketActor publisher = actor(
                "market:product:create",
                "market:product:update",
                "market:product:submit",
                "market:product:read");
        MarketActor reviewer = reviewer();
        List<UUID> draftFields = List.of(
                fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("phone"), fieldIds.get("balance"));
        List<UUID> v1Fields = List.of(
                fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("balance"));
        List<UUID> v2Fields = List.of(
                fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("phone"), fieldIds.get("balance"));
        String code = unique("market-prd");
        String name = "Customer insights " + code;
        UUID productId;

        // --- create: DRAFT, no version yet --------------------------------
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/market/products",
                mapOf(
                        "code", code,
                        "name", name,
                        "description", "Customer 360 product",
                        "category", "sales",
                        "tags", List.of("finance", "customer"),
                        "datasetId", datasetId,
                        "fieldIds", draftFields,
                        "deliveryMode", "API"),
                publisher.token());
        assertThat(created.getStatusCode()).as("create: %s", created.getBody()).isEqualTo(HttpStatus.CREATED);
        productId = uuidOf(created, "id");
        productIds.add(productId);
        Map<String, Object> createdBody = created.getBody();
        assertThat(createdBody)
                .containsEntry("code", code)
                .containsEntry("name", name)
                .containsEntry("description", "Customer 360 product")
                .containsEntry("category", "sales")
                .containsEntry("deliveryMode", "API")
                .containsEntry("status", "DRAFT")
                .containsEntry("createdBy", publisher.username())
                .containsEntry("updatedBy", publisher.username())
                .containsEntry("datasetId", datasetId.toString())
                .containsEntry("latestVersionNo", 0);
        assertThat(createdBody.get("tags")).isEqualTo(List.of("finance", "customer"));
        assertThat(createdBody.get("pendingVersionId")).isNull();
        assertThat(createdBody.get("publishedVersionId")).isNull();
        assertThat(createdBody.get("latestVersionStatus")).isNull();
        assertThat(createdBody.get("publishedVersionNo")).isNull();
        assertThat(createdBody.get("createdAt")).isNotNull();
        assertThat(createdBody.get("updatedAt")).isNotNull();
        assertThat(createdBody.get("datasetCode")).isNotNull();
        assertThat(createdBody.get("datasetName")).isNotNull();
        assertThat(fieldIdsOf(createdBody)).containsExactly(
                fieldIds.get("id").toString(),
                fieldIds.get("customer_name").toString(),
                fieldIds.get("phone").toString(),
                fieldIds.get("balance").toString());
        assertThat(allowedFieldNames(createdBody)).containsExactly("id", "customer_name", "phone", "balance");
        assertThat(listOf(createdBody, "versions")).isEmpty();

        // Consumers never see drafts; the catalog detail returns 404 for them.
        ResponseEntity<Map<String, Object>> catalogBefore = get(
                restTemplate, "/api/v1/market/catalog?keyword=" + code, consumer().token());
        assertThat(catalogBefore.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(MarketTestSupport.total(catalogBefore)).isZero();
        assertThat(MarketTestSupport.items(catalogBefore)).isEmpty();
        assertError(get(restTemplate, "/api/v1/market/catalog/" + productId, consumer().token()),
                HttpStatus.NOT_FOUND, "not_found");

        // --- update in DRAFT: full definition replacement ------------------
        String updatedName = "Customer insights (updated) " + code;
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/market/products/" + productId,
                mapOf(
                        "name", updatedName,
                        "description", "Updated description",
                        "category", "analytics",
                        "tags", List.of("customer"),
                        "datasetId", datasetId,
                        "fieldIds", v1Fields,
                        "deliveryMode", "FILE"),
                publisher.token());
        assertThat(updated.getStatusCode()).as("update: %s", updated.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("code", code)
                .containsEntry("name", updatedName)
                .containsEntry("category", "analytics")
                .containsEntry("deliveryMode", "FILE")
                .containsEntry("status", "DRAFT");
        assertThat(updated.getBody().get("tags")).isEqualTo(List.of("customer"));
        assertThat(fieldIdsOf(updated.getBody())).containsExactly(
                fieldIds.get("id").toString(),
                fieldIds.get("customer_name").toString(),
                fieldIds.get("balance").toString());
        assertThat(allowedFieldNames(updated.getBody())).containsExactly("id", "customer_name", "balance");

        // --- submit v1: immutable snapshot, PENDING_REVIEW ------------------
        ResponseEntity<Map<String, Object>> submittedV1 = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, publisher.token());
        assertThat(submittedV1.getStatusCode()).as("submit v1: %s", submittedV1.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(submittedV1.getBody())
                .containsEntry("status", "PENDING_REVIEW")
                .containsEntry("latestVersionNo", 1)
                .containsEntry("latestVersionStatus", "PENDING_REVIEW");
        assertThat(submittedV1.getBody().get("pendingVersionId")).isNotNull();
        assertThat(submittedV1.getBody().get("publishedVersionId")).isNull();
        assertThat(submittedV1.getBody().get("publishedVersionNo")).isNull();
        UUID version1Id = uuidOf(submittedV1, "pendingVersionId");
        assertThat(listOf(submittedV1.getBody(), "versions")).hasSize(1);
        Map<String, Object> version1 = versionAt(submittedV1, 0);
        assertThat(version1)
                .containsEntry("id", version1Id.toString())
                .containsEntry("versionNo", 1)
                .containsEntry("datasetId", datasetId.toString())
                .containsEntry("deliveryMode", "FILE")
                .containsEntry("status", "PENDING_REVIEW")
                .containsEntry("submittedBy", publisher.username());
        assertThat(version1.get("submittedAt")).isNotNull();
        assertThat(version1.get("reviewedBy")).isNull();
        assertThat(version1.get("reviewedAt")).isNull();
        assertThat(version1.get("reviewComment")).isNull();
        assertThat(listOf(version1, "fieldIds").stream().map(String::valueOf).toList()).containsExactly(
                fieldIds.get("id").toString(),
                fieldIds.get("customer_name").toString(),
                fieldIds.get("balance").toString());

        // Pending review: no edits, no resubmit, no offline, still not in catalog.
        assertError(put(restTemplate, "/api/v1/market/products/" + productId, mapOf(
                "name", "blocked", "datasetId", datasetId, "fieldIds", v1Fields, "deliveryMode", "FILE"),
                publisher.token()), HttpStatus.CONFLICT, "conflict");
        assertError(post(restTemplate, "/api/v1/market/products/" + productId + "/submit", null,
                publisher.token()), HttpStatus.CONFLICT, "conflict");
        assertError(post(restTemplate, "/api/v1/market/products/" + productId + "/offline", null,
                adminToken), HttpStatus.CONFLICT, "conflict");
        assertThat(MarketTestSupport.total(get(
                restTemplate, "/api/v1/market/catalog?keyword=" + code, consumer().token()))).isZero();
        assertError(get(restTemplate, "/api/v1/market/catalog/" + productId, consumer().token()),
                HttpStatus.NOT_FOUND, "not_found");

        // --- approve v1: PUBLISHED, snapshot is now the catalog truth --------
        ResponseEntity<Map<String, Object>> approvedV1 = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE", "comment", "looks good"),
                reviewer.token());
        assertThat(approvedV1.getStatusCode()).as("approve v1: %s", approvedV1.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approvedV1.getBody())
                .containsEntry("status", "PUBLISHED")
                .containsEntry("publishedVersionId", version1Id.toString())
                .containsEntry("publishedVersionNo", 1)
                .containsEntry("latestVersionNo", 1)
                .containsEntry("latestVersionStatus", "PUBLISHED");
        assertThat(approvedV1.getBody().get("pendingVersionId")).isNull();
        Map<String, Object> version1Published = versionAt(approvedV1, 0);
        assertThat(version1Published)
                .containsEntry("status", "PUBLISHED")
                .containsEntry("reviewedBy", reviewer.username())
                .containsEntry("reviewComment", "looks good");
        assertThat(version1Published.get("reviewedAt")).isNotNull();

        ResponseEntity<Map<String, Object>> catalog = get(
                restTemplate, "/api/v1/market/catalog?keyword=" + code, consumer().token());
        assertThat(catalog.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(MarketTestSupport.total(catalog)).isEqualTo(1L);
        Map<String, Object> catalogItem = MarketTestSupport.items(catalog).get(0);
        assertThat(catalogItem)
                .containsEntry("id", productId.toString())
                .containsEntry("code", code)
                .containsEntry("name", updatedName)
                .containsEntry("description", "Updated description")
                .containsEntry("category", "analytics")
                .containsEntry("datasetId", datasetId.toString())
                .containsEntry("deliveryMode", "FILE")
                .containsEntry("status", "PUBLISHED")
                .containsEntry("publishedVersionId", version1Id.toString())
                .containsEntry("versionNo", 1);
        assertThat(catalogItem.get("tags")).isEqualTo(List.of("customer"));
        assertThat(catalogItem.get("datasetCode")).isNotNull();
        assertThat(catalogItem.get("datasetName")).isNotNull();
        assertThat(catalogItem.get("updatedAt")).isNotNull();
        assertThat(fieldIdsOf(catalogItem)).containsExactly(
                fieldIds.get("id").toString(),
                fieldIds.get("customer_name").toString(),
                fieldIds.get("balance").toString());
        assertThat(allowedFieldNames(catalogItem)).containsExactly("id", "customer_name", "balance");
        assertThat(listOf(catalogItem, "allowedFields")).allSatisfy(field -> {
            Map<String, Object> map = asMap(field);
            assertThat(map.get("fieldId")).isNotNull();
            assertThat(map.get("dataType")).isNotNull();
            assertThat(map.get("masked")).isEqualTo(false);
            assertThat(map.get("maskType")).isNull();
        });

        ResponseEntity<Map<String, Object>> catalogDetail = get(
                restTemplate, "/api/v1/market/catalog/" + productId, consumer().token());
        assertThat(catalogDetail.getStatusCode()).as("catalog detail: %s", catalogDetail.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(catalogDetail.getBody())
                .containsEntry("id", productId.toString())
                .containsEntry("deliveryMode", "FILE")
                .containsEntry("status", "PUBLISHED")
                .containsEntry("versionNo", 1)
                .containsEntry("publishedVersionId", version1Id.toString())
                .containsEntry("datasetId", datasetId.toString());
        assertThat(fieldIdsOf(catalogDetail.getBody())).containsExactly(
                fieldIds.get("id").toString(),
                fieldIds.get("customer_name").toString(),
                fieldIds.get("balance").toString());

        // Management detail keeps the full definition and version history; it
        // is not filtered by the catalog view but its data is the same snapshot
        // while PUBLISHED (edits are locked).
        ResponseEntity<Map<String, Object>> managementDetail = get(
                restTemplate, "/api/v1/market/products/" + productId, reviewer.token());
        assertThat(managementDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(managementDetail.getBody())
                .containsEntry("status", "PUBLISHED")
                .containsEntry("latestVersionNo", 1)
                .containsEntry("latestVersionStatus", "PUBLISHED")
                .containsEntry("publishedVersionNo", 1)
                .containsEntry("publishedVersionId", version1Id.toString());
        assertThat(listOf(managementDetail.getBody(), "versions")).hasSize(1);
        assertThat(allowedFieldNames(managementDetail.getBody()))
                .containsExactly("id", "customer_name", "balance");
        assertThat(fieldIdsOf(managementDetail.getBody())).containsExactly(
                fieldIds.get("id").toString(),
                fieldIds.get("customer_name").toString(),
                fieldIds.get("balance").toString());

        // Editing a PUBLISHED product is forbidden: take it offline first.
        assertError(put(restTemplate, "/api/v1/market/products/" + productId, mapOf(
                "name", "cannot edit while published", "datasetId", datasetId,
                "fieldIds", v2Fields, "deliveryMode", "API"), publisher.token()),
                HttpStatus.CONFLICT, "conflict");
        // The dedicated reviewer has no offline authority.
        assertError(post(restTemplate, "/api/v1/market/products/" + productId + "/offline", null,
                reviewer.token()), HttpStatus.FORBIDDEN, "forbidden");
        ResponseEntity<Map<String, Object>> offlineV1 = post(
                restTemplate, "/api/v1/market/products/" + productId + "/offline", null, adminToken);
        assertThat(offlineV1.getStatusCode()).as("offline: %s", offlineV1.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(offlineV1.getBody())
                .containsEntry("status", "OFFLINE")
                .containsEntry("publishedVersionId", version1Id.toString())
                .containsEntry("publishedVersionNo", 1);
        assertThat(versionAt(offlineV1, 0)).containsEntry("status", "PUBLISHED");
        assertThat(MarketTestSupport.total(get(
                restTemplate, "/api/v1/market/catalog?keyword=" + code, consumer().token()))).isZero();
        assertError(get(restTemplate, "/api/v1/market/catalog/" + productId, consumer().token()),
                HttpStatus.NOT_FOUND, "not_found");
        // Offline twice and submitting an already published product are conflicts.
        // (The product is OFFLINE here, so submit is allowed; exercise offline twice.)
        assertError(post(restTemplate, "/api/v1/market/products/" + productId + "/offline", null, adminToken),
                HttpStatus.CONFLICT, "conflict");

        // --- update in OFFLINE, submit v2, reject: back to OFFLINE ----------
        String v2Name = "Customer insights v2 " + code;
        ResponseEntity<Map<String, Object>> updatedV2 = put(
                restTemplate,
                "/api/v1/market/products/" + productId,
                mapOf(
                        "name", v2Name,
                        "description", "Version two definition",
                        "category", "analytics",
                        "tags", List.of("customer", "v2"),
                        "datasetId", datasetId,
                        "fieldIds", v2Fields,
                        "deliveryMode", "API"),
                publisher.token());
        assertThat(updatedV2.getStatusCode()).as("update v2: %s", updatedV2.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(updatedV2.getBody())
                .containsEntry("status", "OFFLINE")
                .containsEntry("deliveryMode", "API")
                .containsEntry("publishedVersionNo", 1);
        assertThat(fieldIdsOf(updatedV2.getBody())).containsExactly(
                fieldIds.get("id").toString(),
                fieldIds.get("customer_name").toString(),
                fieldIds.get("phone").toString(),
                fieldIds.get("balance").toString());
        // The published snapshot is untouched by draft editing.
        assertThat(MarketTestSupport.total(get(
                restTemplate, "/api/v1/market/catalog?keyword=" + code, consumer().token()))).isZero();

        ResponseEntity<Map<String, Object>> submittedV2 = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, publisher.token());
        assertThat(submittedV2.getStatusCode()).as("submit v2: %s", submittedV2.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(submittedV2.getBody())
                .containsEntry("status", "PENDING_REVIEW")
                .containsEntry("latestVersionNo", 2)
                .containsEntry("publishedVersionNo", 1);
        UUID version2Id = uuidOf(submittedV2, "pendingVersionId");
        assertThat(version2Id).isNotEqualTo(version1Id);
        assertThat(versionAt(submittedV2, 0))
                .containsEntry("id", version2Id.toString())
                .containsEntry("versionNo", 2)
                .containsEntry("deliveryMode", "API")
                .containsEntry("status", "PENDING_REVIEW");
        assertThat(versionAt(submittedV2, 1))
                .containsEntry("id", version1Id.toString())
                .containsEntry("status", "PUBLISHED");
        // A product pending review is not in the catalog; the old published
        // snapshot is not served while a newer version is under review.
        assertThat(MarketTestSupport.total(get(
                restTemplate, "/api/v1/market/catalog?keyword=" + code, consumer().token()))).isZero();

        ResponseEntity<Map<String, Object>> rejectedV2 = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "REJECT", "comment", "needs changes"),
                reviewer.token());
        assertThat(rejectedV2.getStatusCode()).as("reject v2: %s", rejectedV2.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(rejectedV2.getBody())
                .containsEntry("status", "OFFLINE")
                .containsEntry("publishedVersionId", version1Id.toString())
                .containsEntry("publishedVersionNo", 1)
                .containsEntry("latestVersionNo", 2)
                .containsEntry("latestVersionStatus", "REJECTED");
        assertThat(rejectedV2.getBody().get("pendingVersionId")).isNull();
        assertThat(versionAt(rejectedV2, 0))
                .containsEntry("id", version2Id.toString())
                .containsEntry("status", "REJECTED")
                .containsEntry("reviewedBy", reviewer.username())
                .containsEntry("reviewComment", "needs changes");
        assertThat(versionAt(rejectedV2, 1)).containsEntry("status", "PUBLISHED");

        // --- resubmit v3 from OFFLINE and approve: old version superseded ----
        ResponseEntity<Map<String, Object>> submittedV3 = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, publisher.token());
        assertThat(submittedV3.getStatusCode()).as("submit v3: %s", submittedV3.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(submittedV3.getBody()).containsEntry("latestVersionNo", 3)
                .containsEntry("status", "PENDING_REVIEW");
        UUID version3Id = uuidOf(submittedV3, "pendingVersionId");
        ResponseEntity<Map<String, Object>> approvedV3 = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE", "comment", "v3 approved"),
                reviewer.token());
        assertThat(approvedV3.getStatusCode()).as("approve v3: %s", approvedV3.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approvedV3.getBody())
                .containsEntry("status", "PUBLISHED")
                .containsEntry("publishedVersionId", version3Id.toString())
                .containsEntry("publishedVersionNo", 3)
                .containsEntry("latestVersionNo", 3)
                .containsEntry("latestVersionStatus", "PUBLISHED");
        assertThat(listOf(approvedV3.getBody(), "versions")).hasSize(3);
        assertThat(versionAt(approvedV3, 0))
                .containsEntry("id", version3Id.toString())
                .containsEntry("versionNo", 3)
                .containsEntry("status", "PUBLISHED");
        assertThat(versionAt(approvedV3, 1))
                .containsEntry("id", version2Id.toString())
                .containsEntry("status", "REJECTED");
        assertThat(versionAt(approvedV3, 2))
                .containsEntry("id", version1Id.toString())
                .containsEntry("status", "SUPERSEDED");

        // Catalog now serves the v3 snapshot: API mode, four allowed fields.
        ResponseEntity<Map<String, Object>> catalogV3 = get(
                restTemplate, "/api/v1/market/catalog/" + productId, consumer().token());
        assertThat(catalogV3.getStatusCode()).as("catalog v3: %s", catalogV3.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(catalogV3.getBody())
                .containsEntry("name", v2Name)
                .containsEntry("deliveryMode", "API")
                .containsEntry("versionNo", 3)
                .containsEntry("publishedVersionId", version3Id.toString());
        assertThat(catalogV3.getBody().get("tags")).isEqualTo(List.of("customer", "v2"));
        assertThat(fieldIdsOf(catalogV3.getBody())).containsExactly(
                fieldIds.get("id").toString(),
                fieldIds.get("customer_name").toString(),
                fieldIds.get("phone").toString(),
                fieldIds.get("balance").toString());
        assertThat(allowedFieldNames(catalogV3.getBody()))
                .containsExactly("id", "customer_name", "phone", "balance");

        // --- audits ----------------------------------------------------------
        List<Map<String, Object>> publisherAudits = MarketTestSupport.auditRows(
                jdbcTemplate, publisher.username());
        assertThat(publisherAudits.stream().filter(row -> "MKT_PRODUCT_CREATE".equals(row.get("action"))).count())
                .isEqualTo(1);
        assertThat(publisherAudits.stream().filter(row -> "MKT_PRODUCT_UPDATE".equals(row.get("action"))).count())
                .isEqualTo(2);
        assertThat(publisherAudits.stream().filter(row -> "MKT_PRODUCT_SUBMIT".equals(row.get("action"))).count())
                .isEqualTo(3);
        assertThat(publisherAudits.stream()
                .filter(row -> "MKT_PRODUCT_CREATE".equals(row.get("action")))
                .findFirst()
                .orElseThrow())
                .containsEntry("result", "success")
                .containsEntry("resource_type", "product")
                .containsEntry("resource_id", productId.toString());
        List<Map<String, Object>> submitAudits = publisherAudits.stream()
                .filter(row -> "MKT_PRODUCT_SUBMIT".equals(row.get("action")))
                .toList();
        assertThat(submitAudits.stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(detail -> detail.contains("versionNo=1") && detail.contains("versionId=" + version1Id))
                .anyMatch(detail -> detail.contains("versionNo=2") && detail.contains("versionId=" + version2Id))
                .anyMatch(detail -> detail.contains("versionNo=3") && detail.contains("versionId=" + version3Id));
        List<Map<String, Object>> reviewAudits = MarketTestSupport.auditRows(
                jdbcTemplate, reviewer.username(), "MKT_PRODUCT_REVIEW", "success");
        assertThat(reviewAudits).hasSize(3);
        assertThat(reviewAudits.stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(detail -> detail.contains("decision=APPROVE") && detail.contains("versionNo=1"))
                .anyMatch(detail -> detail.contains("decision=REJECT") && detail.contains("versionNo=2"))
                .anyMatch(detail -> detail.contains("decision=APPROVE") && detail.contains("versionNo=3"));
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, adminTokenActor(), "MKT_PRODUCT_OFFLINE", "success"))
                .hasSize(1);
    }

    @Test
    void rejectWithoutPublishedHistoryReturnsToDraft() {
        MarketActor publisher = actor(
                "market:product:create", "market:product:update", "market:product:submit");
        List<UUID> fields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        String code = unique("market-draft");
        UUID productId = createDraftProduct(publisher.token(), code, fields, "API");

        ResponseEntity<Map<String, Object>> submitted = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, publisher.token());
        assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.OK);
        UUID version1Id = uuidOf(submitted, "pendingVersionId");

        // Invalid decision is a 400 and leaves the product pending.
        assertError(post(restTemplate, "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "MAYBE"), reviewer().token()), HttpStatus.BAD_REQUEST, "bad_request");

        ResponseEntity<Map<String, Object>> rejected = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "REJECT", "comment", "not ready"),
                reviewer().token());
        assertThat(rejected.getStatusCode()).as("reject: %s", rejected.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(rejected.getBody())
                .containsEntry("status", "DRAFT")
                .containsEntry("latestVersionNo", 1)
                .containsEntry("latestVersionStatus", "REJECTED");
        assertThat(rejected.getBody().get("pendingVersionId")).isNull();
        assertThat(rejected.getBody().get("publishedVersionId")).isNull();
        assertThat(rejected.getBody().get("publishedVersionNo")).isNull();
        assertThat(versionAt(rejected, 0))
                .containsEntry("id", version1Id.toString())
                .containsEntry("status", "REJECTED")
                .containsEntry("reviewedBy", reviewer().username());
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_grant where product_id = ?", productId)).isZero();
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_version where product_id = ?", productId))
                .isEqualTo(1L);

        // DRAFT is editable again; resubmit creates version 2 and approve publishes it.
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/market/products/" + productId,
                mapOf(
                        "name", "Reworked product " + code,
                        "datasetId", datasetId,
                        "fieldIds", fields,
                        "deliveryMode", "FILE"),
                publisher.token());
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("status", "DRAFT");
        ResponseEntity<Map<String, Object>> resubmitted = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, publisher.token());
        assertThat(resubmitted.getStatusCode()).isEqualTo(HttpStatus.OK);
        UUID version2Id = uuidOf(resubmitted, "pendingVersionId");
        ResponseEntity<Map<String, Object>> approved = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE"),
                reviewer().token());
        assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody())
                .containsEntry("status", "PUBLISHED")
                .containsEntry("publishedVersionId", version2Id.toString())
                .containsEntry("publishedVersionNo", 2)
                .containsEntry("latestVersionNo", 2)
                .containsEntry("latestVersionStatus", "PUBLISHED");
        assertThat(versionAt(approved, 0))
                .containsEntry("versionNo", 2)
                .containsEntry("deliveryMode", "FILE")
                .containsEntry("status", "PUBLISHED");
        assertThat(versionAt(approved, 1))
                .containsEntry("versionNo", 1)
                .containsEntry("status", "REJECTED");

        // Reviewing a product that is no longer PENDING_REVIEW is a conflict;
        // submitting a PUBLISHED product is a conflict as well.
        assertError(post(restTemplate, "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE"), reviewer().token()), HttpStatus.CONFLICT, "conflict");
        assertError(post(restTemplate, "/api/v1/market/products/" + productId + "/submit", null,
                publisher.token()), HttpStatus.CONFLICT, "conflict");
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_grant where product_id = ?", productId)).isZero();
    }

    // ------------------------------------------------------------------
    // Self review
    // ------------------------------------------------------------------

    @Test
    void reviewerCannotReviewOwnCreatedOrSubmittedProduct() {
        // Creator also has submit+review authority: self-created -> 409.
        MarketActor self = actor(
                "market:product:create", "market:product:submit", "market:product:review");
        List<UUID> fields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        UUID ownProduct = createDraftProduct(self.token(), unique("market-self"), fields, "API");
        assertThat(post(restTemplate, "/api/v1/market/products/" + ownProduct + "/submit", null,
                self.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> selfReview = post(
                restTemplate,
                "/api/v1/market/products/" + ownProduct + "/review",
                mapOf("decision", "APPROVE", "comment", "self approval"),
                self.token());
        assertError(selfReview, HttpStatus.CONFLICT, "conflict");
        assertThat((String) selfReview.getBody().get("message")).contains("created or submitted");
        Map<String, Object> stillPending = get(
                restTemplate, "/api/v1/market/products/" + ownProduct, self.token()).getBody();
        assertThat(stillPending).containsEntry("status", "PENDING_REVIEW");
        assertThat(versionAt(get(restTemplate, "/api/v1/market/products/" + ownProduct, self.token()), 0))
                .containsEntry("status", "PENDING_REVIEW");
        assertThat(MarketTestSupport.auditRows(
                jdbcTemplate, self.username(), "MKT_PRODUCT_REVIEW", "success")).isEmpty();

        // Creator (with review authority) did not submit: createdBy still blocks.
        MarketActor creator = actor("market:product:create", "market:product:review");
        MarketActor submitter = actor("market:product:submit");
        UUID creatorProduct = createDraftProduct(creator.token(), unique("market-self"), fields, "API");
        assertThat(post(restTemplate, "/api/v1/market/products/" + creatorProduct + "/submit", null,
                submitter.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> creatorReview = post(
                restTemplate,
                "/api/v1/market/products/" + creatorProduct + "/review",
                mapOf("decision", "APPROVE"),
                creator.token());
        assertError(creatorReview, HttpStatus.CONFLICT, "conflict");
        assertThat((String) creatorReview.getBody().get("message")).contains("created or submitted");

        // Submitter (with review authority) did not create: submittedBy blocks.
        MarketActor otherCreator = actor(PRODUCT_MANAGER_PERMISSIONS);
        MarketActor reviewerSubmitter = actor(
                "market:product:submit", "market:product:review");
        UUID submitterProduct = createDraftProduct(otherCreator.token(), unique("market-self"), fields, "API");
        assertThat(post(restTemplate, "/api/v1/market/products/" + submitterProduct + "/submit", null,
                reviewerSubmitter.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> submitterReview = post(
                restTemplate,
                "/api/v1/market/products/" + submitterProduct + "/review",
                mapOf("decision", "APPROVE"),
                reviewerSubmitter.token());
        assertError(submitterReview, HttpStatus.CONFLICT, "conflict");
        assertThat((String) submitterReview.getBody().get("message")).contains("created or submitted");

        // A distinct reviewer can still approve both products.
        for (UUID pendingProduct : List.of(creatorProduct, submitterProduct)) {
            ResponseEntity<Map<String, Object>> approved = post(
                    restTemplate,
                    "/api/v1/market/products/" + pendingProduct + "/review",
                    mapOf("decision", "APPROVE"),
                    reviewer().token());
            assertThat(approved.getStatusCode()).as("independent review: %s", approved.getBody())
                    .isEqualTo(HttpStatus.OK);
            assertThat(approved.getBody()).containsEntry("status", "PUBLISHED");
        }
    }

    // ------------------------------------------------------------------
    // Validation / dataset gates
    // ------------------------------------------------------------------

    @Test
    void productRequestValidationAndFieldMembership() {
        List<UUID> validFields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        String code = unique("market-valid");
        Map<String, Object> validBody = productBody(code, datasetId, validFields, "API");
        ResponseEntity<Map<String, Object>> baseline = post(
                restTemplate, "/api/v1/market/products", validBody, adminToken);
        assertThat(baseline.getStatusCode()).as("valid create: %s", baseline.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID baselineId = uuidOf(baseline, "id");
        productIds.add(baselineId);

        // Duplicate code: 409.
        assertError(post(restTemplate, "/api/v1/market/products", validBody, adminToken),
                HttpStatus.CONFLICT, "conflict");

        // Non-empty, unique fields belonging to the bound dataset.
        assertError(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-bad"), datasetId, List.of(), "API"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products",
                withoutKey(productBody(unique("market-bad"), datasetId, validFields, "API"), "fieldIds"),
                adminToken), HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-bad"), datasetId, null, "API"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-bad"), datasetId,
                        List.of(fieldIds.get("id"), fieldIds.get("id")), "API"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-bad"), datasetId, List.of(UUID.randomUUID()), "API"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        List<UUID> tooManyFields = new ArrayList<>();
        for (int index = 0; index < 201; index++) {
            tooManyFields.add(UUID.randomUUID());
        }
        assertError(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-bad"), datasetId, tooManyFields, "API"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Dataset binding: required, known, queryable.
        assertError(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-bad"), null, validFields, "API"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-bad"), UUID.randomUUID(), validFields, "API"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Delivery mode and text bounds.
        assertError(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-bad"), datasetId, validFields, null), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-bad"), datasetId, validFields, "STREAM"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        Map<String, Object> badCode = productBody("bad code!", datasetId, validFields, "API");
        assertError(post(restTemplate, "/api/v1/market/products", badCode, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products",
                withoutKey(productBody(unique("market-bad"), datasetId, validFields, "API"), "code"),
                adminToken), HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products",
                withoutKey(productBody(unique("market-bad"), datasetId, validFields, "API"), "name"),
                adminToken), HttpStatus.BAD_REQUEST, "bad_request");
        Map<String, Object> longName = productBody(unique("market-bad"), datasetId, validFields, "API");
        longName.put("name", "n".repeat(257));
        assertError(post(restTemplate, "/api/v1/market/products", longName, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        Map<String, Object> longDescription = productBody(unique("market-bad"), datasetId, validFields, "API");
        longDescription.put("description", "d".repeat(1025));
        assertError(post(restTemplate, "/api/v1/market/products", longDescription, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        Map<String, Object> longCategory = productBody(unique("market-bad"), datasetId, validFields, "API");
        longCategory.put("category", "c".repeat(129));
        assertError(post(restTemplate, "/api/v1/market/products", longCategory, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        Map<String, Object> tooManyTags = productBody(unique("market-bad"), datasetId, validFields, "API");
        List<String> seventeen = new ArrayList<>();
        for (int index = 0; index < 17; index++) {
            seventeen.add("tag-" + index);
        }
        tooManyTags.put("tags", seventeen);
        assertError(post(restTemplate, "/api/v1/market/products", tooManyTags, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        Map<String, Object> longTag = productBody(unique("market-bad"), datasetId, validFields, "API");
        longTag.put("tags", List.of("t".repeat(65)));
        assertError(post(restTemplate, "/api/v1/market/products", longTag, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        Map<String, Object> duplicateTags = productBody(unique("market-bad"), datasetId, validFields, "API");
        duplicateTags.put("tags", List.of("same", "same"));
        assertError(post(restTemplate, "/api/v1/market/products", duplicateTags, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        Map<String, Object> oversizedTags = productBody(unique("market-bad"), datasetId, validFields, "API");
        List<String> hugeTags = new ArrayList<>();
        for (int index = 0; index < 16; index++) {
            hugeTags.add("tag" + index + "-" + "x".repeat(59));
        }
        oversizedTags.put("tags", hugeTags);
        assertError(post(restTemplate, "/api/v1/market/products", oversizedTags, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Update: immutable code, full replacement, same validation.
        String validCode = (String) baseline.getBody().get("code");
        assertError(put(restTemplate, "/api/v1/market/products/" + baselineId,
                mapOf("code", validCode + "-changed", "name", "renamed", "datasetId", datasetId,
                        "fieldIds", validFields, "deliveryMode", "API"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/market/products/" + baselineId,
                mapOf("name", "renamed", "datasetId", datasetId, "fieldIds", List.of(), "deliveryMode", "API"),
                adminToken), HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/market/products/" + baselineId,
                mapOf("name", "renamed", "datasetId", datasetId,
                        "fieldIds", List.of(UUID.randomUUID()), "deliveryMode", "API"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/market/products/" + baselineId,
                mapOf("datasetId", datasetId, "fieldIds", validFields, "deliveryMode", "API"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        // Repeating the unchanged code and clearing optional text is allowed.
        ResponseEntity<Map<String, Object>> replaced = put(
                restTemplate,
                "/api/v1/market/products/" + baselineId,
                mapOf("code", validCode, "name", "Renamed product", "datasetId", datasetId,
                        "fieldIds", validFields, "deliveryMode", "FILE"),
                adminToken);
        assertThat(replaced.getStatusCode()).as("valid update: %s", replaced.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(replaced.getBody())
                .containsEntry("code", validCode)
                .containsEntry("name", "Renamed product")
                .containsEntry("deliveryMode", "FILE");
        assertThat(replaced.getBody().get("description")).isNull();
        assertThat(replaced.getBody().get("category")).isNull();
        assertThat(replaced.getBody().get("tags")).isEqualTo(List.of());
        assertThat(replaced.getBody().get("fieldIds")).isEqualTo(
                List.of(fieldIds.get("id").toString(), fieldIds.get("customer_name").toString()));

        // Malformed requests are mapped to the uniform {error,message} body.
        assertError(get(restTemplate, "/api/v1/market/products/not-a-uuid", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products", "not-an-object", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/market/products/" + baselineId, null, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products/" + baselineId + "/review", null, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Unknown products are 404 on every management endpoint.
        UUID unknown = UUID.randomUUID();
        assertError(get(restTemplate, "/api/v1/market/products/" + unknown, adminToken),
                HttpStatus.NOT_FOUND, "not_found");
        assertError(put(restTemplate, "/api/v1/market/products/" + unknown, mapOf(
                "name", "x", "datasetId", datasetId, "fieldIds", validFields, "deliveryMode", "API"),
                adminToken), HttpStatus.NOT_FOUND, "not_found");
        assertError(post(restTemplate, "/api/v1/market/products/" + unknown + "/submit", null, adminToken),
                HttpStatus.NOT_FOUND, "not_found");
        assertError(post(restTemplate, "/api/v1/market/products/" + unknown + "/review",
                mapOf("decision", "APPROVE"), adminToken), HttpStatus.NOT_FOUND, "not_found");
        assertError(post(restTemplate, "/api/v1/market/products/" + unknown + "/offline", null, adminToken),
                HttpStatus.NOT_FOUND, "not_found");
        // Offline on a DRAFT product is a conflict.
        assertError(post(restTemplate, "/api/v1/market/products/" + baselineId + "/offline", null, adminToken),
                HttpStatus.CONFLICT, "conflict");
    }

    @Test
    void datasetQueryabilityGatesCreateSubmitApproveAndInactiveColumnsBlockApproval() {
        List<UUID> fields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("note"));
        String code = unique("market-gate");

        // A disabled dataset cannot be bound to a new product.
        setDatasetEnabled(false);
        try {
            assertError(post(restTemplate, "/api/v1/market/products",
                    productBody(code, datasetId, fields, "API"), adminToken),
                    HttpStatus.CONFLICT, "conflict");
        } finally {
            setDatasetEnabled(true);
        }

        // Create and submit happen while queryable; disabling the dataset blocks
        // submit; enabling allows it; disabling again blocks approval.
        UUID productId = createDraftProduct(adminToken, code, fields, "API");
        setDatasetEnabled(false);
        try {
            assertError(post(restTemplate, "/api/v1/market/products/" + productId + "/submit", null, adminToken),
                    HttpStatus.CONFLICT, "conflict");
            assertThat(get(restTemplate, "/api/v1/market/products/" + productId, adminToken).getBody())
                    .containsEntry("status", "DRAFT")
                    .containsEntry("latestVersionNo", 0);
        } finally {
            setDatasetEnabled(true);
        }
        ResponseEntity<Map<String, Object>> submitted = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, adminToken);
        assertThat(submitted.getStatusCode()).as("submit: %s", submitted.getBody()).isEqualTo(HttpStatus.OK);
        UUID versionId = uuidOf(submitted, "pendingVersionId");

        setDatasetEnabled(false);
        try {
            ResponseEntity<Map<String, Object>> blockedApproval = post(
                    restTemplate,
                    "/api/v1/market/products/" + productId + "/review",
                    mapOf("decision", "APPROVE"),
                    reviewer().token());
            assertError(blockedApproval, HttpStatus.CONFLICT, "conflict");
            assertThat((String) blockedApproval.getBody().get("message")).contains("dataset is disabled");
            Map<String, Object> stillPending = get(
                    restTemplate, "/api/v1/market/products/" + productId, adminToken).getBody();
            assertThat(stillPending)
                    .containsEntry("status", "PENDING_REVIEW")
                    .containsEntry("pendingVersionId", versionId.toString())
                    .containsEntry("latestVersionStatus", "PENDING_REVIEW");
            assertThat(versionAt(get(restTemplate, "/api/v1/market/products/" + productId, adminToken), 0))
                    .containsEntry("status", "PENDING_REVIEW");
        } finally {
            setDatasetEnabled(true);
        }

        // A governance column marked inactive after submit makes the snapshot
        // unusable: approval fails with 409 until the column is active again.
        jdbcTemplate.update("update gov_column set active = false where id = ?", customerColumns.get("note"));
        try {
            ResponseEntity<Map<String, Object>> inactiveApproval = post(
                    restTemplate,
                    "/api/v1/market/products/" + productId + "/review",
                    mapOf("decision", "APPROVE"),
                    reviewer().token());
            assertError(inactiveApproval, HttpStatus.CONFLICT, "conflict");
            assertThat((String) inactiveApproval.getBody().get("message"))
                    .contains("inactive or missing governance column");
            assertThat(MarketTestSupport.count(
                    jdbcTemplate, "select count(*) from mkt_product where id = ? and status = 'PUBLISHED'",
                    productId)).isZero();
        } finally {
            jdbcTemplate.update("update gov_column set active = true where id = ?", customerColumns.get("note"));
        }

        ResponseEntity<Map<String, Object>> approved = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE"),
                reviewer().token());
        assertThat(approved.getStatusCode()).as("approve after recovery: %s", approved.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody()).containsEntry("status", "PUBLISHED");
    }

    // ------------------------------------------------------------------
    // Permissions
    // ------------------------------------------------------------------

    @Test
    void managementRequiresManagementAuthorityWhileCatalogNeedsProductRead() {
        List<UUID> fields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        PublishedProduct published = publishProduct("market-perm", fields, "API");
        UUID draftId = createDraftProduct(adminToken, unique("market-perm-draft"), fields, "API");

        // Consumer (product:read + request/delivery, but no management authority).
        MarketActor consumer = consumer();
        assertThat(get(restTemplate, "/api/v1/market/catalog?keyword=" + published.code(), consumer.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/market/catalog/" + published.id(), consumer.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(get(restTemplate, "/api/v1/market/products", consumer.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(get(restTemplate, "/api/v1/market/products/" + published.id(), consumer.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-perm"), datasetId, fields, "API"), consumer.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(put(restTemplate, "/api/v1/market/products/" + draftId,
                mapOf("name", "x", "datasetId", datasetId, "fieldIds", fields, "deliveryMode", "API"),
                consumer.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/products/" + draftId + "/submit", null, consumer.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/products/" + draftId + "/review",
                mapOf("decision", "APPROVE"), consumer.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/products/" + published.id() + "/offline", null,
                consumer.token()), HttpStatus.FORBIDDEN, "forbidden");

        // Only product:create: can list/read management views and create, but
        // cannot browse the consumer catalog or use other management actions.
        MarketActor creatorOnly = actor("market:product:create");
        ResponseEntity<Map<String, Object>> listAsCreator = get(
                restTemplate, "/api/v1/market/products?keyword=" + published.code(), creatorOnly.token());
        assertThat(listAsCreator.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(MarketTestSupport.total(listAsCreator)).isEqualTo(1L);
        assertThat(get(restTemplate, "/api/v1/market/products/" + published.id(), creatorOnly.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        // Management list is not the catalog: it includes the DRAFT product and
        // does not include the consumer-only "versions" field.
        ResponseEntity<Map<String, Object>> allForCreator = get(
                restTemplate, "/api/v1/market/products?size=200", creatorOnly.token());
        assertThat(MarketTestSupport.items(allForCreator).stream().map(item -> item.get("id")).toList())
                .contains(published.id().toString(), draftId.toString());
        assertThat(MarketTestSupport.items(allForCreator))
                .allSatisfy(item -> assertThat(item).doesNotContainKey("versions"));
        assertError(get(restTemplate, "/api/v1/market/catalog", creatorOnly.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        UUID created = createDraftProduct(creatorOnly.token(), unique("market-created"), fields, "API");
        assertThat(created).isNotNull();
        assertError(put(restTemplate, "/api/v1/market/products/" + draftId,
                mapOf("name", "x", "datasetId", datasetId, "fieldIds", fields, "deliveryMode", "API"),
                creatorOnly.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/products/" + draftId + "/submit", null,
                creatorOnly.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/products/" + published.id() + "/offline", null,
                creatorOnly.token()), HttpStatus.FORBIDDEN, "forbidden");

        // Only product:offline counts as a management authority too; a
        // review-only actor can read management views but cannot submit.
        MarketActor offlineOnly = actor("market:product:offline");
        assertThat(get(restTemplate, "/api/v1/market/products", offlineOnly.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertError(get(restTemplate, "/api/v1/market/catalog", offlineOnly.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/products/" + draftId + "/submit", null,
                offlineOnly.token()), HttpStatus.FORBIDDEN, "forbidden");
        // Reviewer-only: management read + review, no submit/update/offline.
        assertThat(get(restTemplate, "/api/v1/market/products", reviewer().token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertError(post(restTemplate, "/api/v1/market/products/" + draftId + "/submit", null,
                reviewer().token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/products/" + published.id() + "/offline", null,
                reviewer().token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(get(restTemplate, "/api/v1/market/catalog", reviewer().token()),
                HttpStatus.FORBIDDEN, "forbidden");

        // Unauthenticated access is 401 across catalog and management endpoints.
        assertThat(get(restTemplate, "/api/v1/market/catalog", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get(restTemplate, "/api/v1/market/products", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(post(restTemplate, "/api/v1/market/products",
                productBody(unique("market-anon"), datasetId, fields, "API"), null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ------------------------------------------------------------------
    // Filters and pagination
    // ------------------------------------------------------------------

    @Test
    void catalogAndManagementFiltersPagination() {
        List<UUID> fields = List.of(fieldIds.get("id"), fieldIds.get("customer_name"));
        PublishedProduct finance = publishWithCategory("market-fin", fields, "finance", "trend");
        PublishedProduct health = publishWithCategory("market-health", fields, "health", "care");
        UUID draftId = createDraftProduct(adminToken, unique("market-draft"), fields, "API", "finance", List.of());

        // Catalog: PUBLISHED only, keyword/category filters, paging envelope.
        String financeCode = finance.code();
        ResponseEntity<Map<String, Object>> catalogByKeyword = get(
                restTemplate, "/api/v1/market/catalog?keyword=" + financeCode, consumer().token());
        assertThat(MarketTestSupport.total(catalogByKeyword)).isEqualTo(1L);
        assertThat(MarketTestSupport.items(catalogByKeyword).get(0))
                .containsEntry("id", finance.id().toString())
                .containsEntry("category", "finance");
        ResponseEntity<Map<String, Object>> catalogByCategory = get(
                restTemplate, "/api/v1/market/catalog?category=health", consumer().token());
        assertThat(MarketTestSupport.total(catalogByCategory)).isEqualTo(1L);
        assertThat(MarketTestSupport.items(catalogByCategory).get(0))
                .containsEntry("id", health.id().toString())
                .containsEntry("category", "health");
        assertThat(MarketTestSupport.total(get(
                restTemplate, "/api/v1/market/catalog?keyword=" + draftId, consumer().token()))).isZero();

        ResponseEntity<Map<String, Object>> catalogPage1 = get(
                restTemplate, "/api/v1/market/catalog?page=1&size=1", consumer().token());
        assertThat(catalogPage1.getBody())
                .containsEntry("page", 1)
                .containsEntry("size", 1)
                .containsEntry("total", 2);
        assertThat(MarketTestSupport.items(catalogPage1)).hasSize(1);
        ResponseEntity<Map<String, Object>> catalogPage2 = get(
                restTemplate, "/api/v1/market/catalog?page=2&size=1", consumer().token());
        assertThat(catalogPage2.getBody())
                .containsEntry("page", 2)
                .containsEntry("size", 1)
                .containsEntry("total", 2);
        assertThat(MarketTestSupport.items(catalogPage2)).hasSize(1);
        assertThat(MarketTestSupport.items(catalogPage1).get(0).get("id"))
                .isNotEqualTo(MarketTestSupport.items(catalogPage2).get(0).get("id"));
        assertThat(MarketTestSupport.items(get(
                restTemplate, "/api/v1/market/catalog?page=3&size=1", consumer().token()))).isEmpty();
        assertError(get(restTemplate, "/api/v1/market/catalog?page=0", consumer().token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/market/catalog?size=0", consumer().token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/market/catalog?size=201", consumer().token()),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Offlining removes a product from the catalog but keeps management visibility.
        offlineProduct(adminToken, finance.id());
        assertThat(MarketTestSupport.total(get(
                restTemplate, "/api/v1/market/catalog?category=finance", consumer().token()))).isZero();
        ResponseEntity<Map<String, Object>> offlineList = get(
                restTemplate, "/api/v1/market/products?status=OFFLINE", adminToken);
        assertThat(MarketTestSupport.total(offlineList)).isEqualTo(1L);
        assertThat(MarketTestSupport.items(offlineList).get(0))
                .containsEntry("id", finance.id().toString())
                .containsEntry("status", "OFFLINE");

        // Management filters: status, category, keyword; invalid status -> 400.
        ResponseEntity<Map<String, Object>> drafts = get(
                restTemplate, "/api/v1/market/products?status=DRAFT", adminToken);
        assertThat(MarketTestSupport.total(drafts)).isEqualTo(1L);
        assertThat(MarketTestSupport.items(drafts).get(0))
                .containsEntry("id", draftId.toString())
                .containsEntry("status", "DRAFT")
                .containsEntry("category", "finance");
        assertThat(MarketTestSupport.total(get(
                restTemplate, "/api/v1/market/products?status=PUBLISHED", adminToken))).isEqualTo(1L);
        assertThat(MarketTestSupport.total(get(
                restTemplate, "/api/v1/market/products?category=finance", adminToken))).isEqualTo(2L);
        ResponseEntity<Map<String, Object>> managementByKeyword = get(
                restTemplate, "/api/v1/market/products?keyword=" + financeCode, adminToken);
        assertThat(MarketTestSupport.total(managementByKeyword)).isEqualTo(1L);
        ResponseEntity<Map<String, Object>> managementPage = get(
                restTemplate, "/api/v1/market/products?page=2&size=1", adminToken);
        assertThat(managementPage.getBody())
                .containsEntry("page", 2)
                .containsEntry("size", 1)
                .containsEntry("total", 3);
        assertThat(MarketTestSupport.items(managementPage)).hasSize(1);
        assertError(get(restTemplate, "/api/v1/market/products?status=UNKNOWN", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/market/products?page=0", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/market/products?size=201", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private PublishedProduct publishWithCategory(
            String codePrefix, List<UUID> fields, String category, String tag) {
        String code = unique(codePrefix);
        UUID productId = createDraftProduct(
                adminToken, code, fields, "API", category, List.of(tag));
        ResponseEntity<Map<String, Object>> submitted = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, adminToken);
        assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.OK);
        UUID versionId = uuidOf(submitted, "pendingVersionId");
        ResponseEntity<Map<String, Object>> reviewed = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE"),
                reviewer().token());
        assertThat(reviewed.getStatusCode()).as("approve: %s", reviewed.getBody()).isEqualTo(HttpStatus.OK);
        return new PublishedProduct(productId, code, versionId, 1);
    }

    private Map<String, Object> productBody(
            String code, UUID datasetIdValue, List<UUID> fields, String deliveryMode) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", "Validation product");
        body.put("description", "Validation description");
        body.put("category", "sales");
        body.put("tags", List.of("validation"));
        body.put("datasetId", datasetIdValue);
        body.put("fieldIds", fields);
        body.put("deliveryMode", deliveryMode);
        return body;
    }

    private static Map<String, Object> withoutKey(Map<String, Object> body, String key) {
        Map<String, Object> copy = new LinkedHashMap<>(body);
        copy.remove(key);
        return copy;
    }

    private void setDatasetEnabled(boolean enabled) {
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId,
                mapOf("enabled", enabled),
                adminToken);
        assertThat(updated.getStatusCode()).as("update dataset enabled=%s: %s", enabled, updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("enabled", enabled);
    }

    private Map<String, Object> versionAt(ResponseEntity<Map<String, Object>> response, int index) {
        return asMap(listOf(response.getBody(), "versions").get(index));
    }

    private static List<String> fieldIdsOf(Map<String, Object> body) {
        return listOf(body, "fieldIds").stream().map(String::valueOf).toList();
    }

    private static List<String> allowedFieldNames(Map<String, Object> body) {
        return listOf(body, "allowedFields").stream()
                .map(entry -> (String) asMap(entry).get("fieldName"))
                .toList();
    }

    private static String adminTokenActor() {
        return MarketTestSupport.ADMIN_USERNAME;
    }
}
