package io.github.datagenplorix.commonbase.market;

import static io.github.datagenplorix.commonbase.market.MarketTestSupport.asMap;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.assertError;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.get;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.items;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.listOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.post;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.postForBytes;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.put;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.total;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.unique;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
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

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsSampleSchema;
import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;
import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;

/**
 * Phase 8 acceptance closure against real PostgreSQL, using only real APIs for
 * the business flow:
 *
 * <pre>
 * governance data source API -> metadata sync -> catalog asset
 * -> analytics dataset API -> product create/submit -> independent review/publish
 * -> consumer catalog (DENY hidden / MASK marked)
 * -> application -> approval -> grant
 * -> API query through the engine (DENY 403 / MASK applied)
 * -> offline + new FILE version + approval -> CSV export (masked, neutralized)
 * -> revoke -> query/export rejected -> audit closure
 * </pre>
 *
 * <p>The consumer role holds only market permissions and no analytics
 * authority; delivery works through the product endpoints while column data
 * policies are still enforced by the analytics/engine path. The test cleans up
 * every row it creates (products, policies, dataset, users/roles, source,
 * schema).</p>
 */
@MarketIntegrationTest
class MarketEndToEndIntegrationTest {

    private static final String USER_PASSWORD = MarketTestSupport.USER_PASSWORD;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private PasswordCipher passwordCipher;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private long sourceId;
    private UUID datasetId;
    private final Map<String, UUID> columnIds = new LinkedHashMap<>();
    private final Map<String, UUID> fieldIds = new LinkedHashMap<>();
    private final List<UUID> productIds = new ArrayList<>();
    private final List<UUID> datasetIds = new ArrayList<>();
    private final List<Long> policyIds = new ArrayList<>();
    private final List<Long> roleIds = new ArrayList<>();
    private final List<Long> userIds = new ArrayList<>();
    private final List<String> usernames = new ArrayList<>();

    private record Actor(long userId, String username, long roleId, String token) {
    }

    @BeforeEach
    void setUp() {
        AnalyticsSampleSchema.create(jdbcTemplate);
        adminToken = MarketTestSupport.adminToken(restTemplate);
        createGovernanceSourceAndDataset();
    }

    @AfterEach
    void tearDown() {
        try {
            for (UUID dataset : datasetIds) {
                for (UUID productId : jdbcTemplate.queryForList(
                        "select id from mkt_product where dataset_id = ?", UUID.class, dataset)) {
                    if (!productIds.contains(productId)) {
                        productIds.add(productId);
                    }
                }
            }
            for (UUID productId : productIds) {
                MarketTestSupport.cleanupProduct(jdbcTemplate, productId);
            }
            productIds.clear();
            for (Long policyId : policyIds) {
                AnalyticsTestSupport.deletePolicy(jdbcTemplate, policyId);
            }
            policyIds.clear();
            for (UUID dataset : datasetIds) {
                AnalyticsTestSupport.cleanupDataset(jdbcTemplate, dataset);
            }
            datasetIds.clear();
            AnalyticsTestSupport.cleanupUserAndRole(jdbcTemplate, userIds, usernames, roleIds);
            userIds.clear();
            usernames.clear();
            roleIds.clear();
            if (sourceId > 0) {
                AnalyticsTestSupport.cleanupSource(jdbcTemplate, sourceId);
                sourceId = 0;
            }
        } finally {
            AnalyticsSampleSchema.drop(jdbcTemplate);
        }
    }

    @Test
    void marketEndToEndFromDatasetToAuditedDeliveryAndRevocation() {
        Actor publisher = actor(
                "market:product:create",
                "market:product:update",
                "market:product:submit",
                "market:product:offline",
                "market:product:read");
        Actor reviewer = actor("market:product:review");
        Actor approver = actor(
                "market:request:approve",
                "market:request:reject",
                "market:grant:read",
                "market:grant:revoke");
        Actor consumer = actor(
                "market:product:read",
                "market:request:create",
                "market:request:read",
                "market:request:cancel",
                "market:grant:read",
                "market:delivery:query",
                "market:delivery:export");

        // The consumer has no analytics authority at all.
        ResponseEntity<Map<String, Object>> me = get(restTemplate, "/api/v1/auth/me", consumer.token());
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(me.getBody(), "permissions").stream().map(String::valueOf).toList())
                .noneMatch(permission -> permission.startsWith("analytics:"));
        assertError(get(restTemplate, "/api/v1/analytics/datasets/" + datasetId, consumer.token()),
                HttpStatus.FORBIDDEN, "forbidden");

        // Data policies for the consumer: QUERY denies email/note, masks phone;
        // EXPORT denies email/balance and masks phone. note stays exportable.
        createPolicy(consumer.userId(), columnIds.get("email"), "QUERY", "DENY", null);
        createPolicy(consumer.userId(), columnIds.get("note"), "QUERY", "DENY", null);
        createPolicy(consumer.userId(), columnIds.get("phone"), "QUERY", "MASK", "PARTIAL");
        createPolicy(consumer.userId(), columnIds.get("email"), "EXPORT", "DENY", null);
        createPolicy(consumer.userId(), columnIds.get("balance"), "EXPORT", "DENY", null);
        createPolicy(consumer.userId(), columnIds.get("phone"), "EXPORT", "MASK", "PARTIAL");

        // --- product: create -> submit v1 (API) -> independent review -> publish
        List<UUID> allFields = List.of(
                fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("phone"),
                fieldIds.get("email"), fieldIds.get("balance"), fieldIds.get("status"),
                fieldIds.get("note"));
        String productCode = unique("market_e2e");
        String productName = "E2E customer 360 " + productCode;
        ResponseEntity<Map<String, Object>> createdProduct = post(
                restTemplate,
                "/api/v1/market/products",
                mapOf(
                        "code", productCode,
                        "name", productName,
                        "description", "End-to-end market product",
                        "category", "customer-360",
                        "tags", List.of("customer", "e2e"),
                        "datasetId", datasetId,
                        "fieldIds", allFields,
                        "deliveryMode", "API"),
                publisher.token());
        assertThat(createdProduct.getStatusCode()).as("create product: %s", createdProduct.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID productId = uuidOf(createdProduct, "id");
        productIds.add(productId);
        assertThat(createdProduct.getBody())
                .containsEntry("status", "DRAFT")
                .containsEntry("createdBy", publisher.username());

        ResponseEntity<Map<String, Object>> submittedV1 = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, publisher.token());
        assertThat(submittedV1.getStatusCode()).as("submit v1: %s", submittedV1.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(submittedV1.getBody())
                .containsEntry("status", "PENDING_REVIEW")
                .containsEntry("latestVersionNo", 1);
        UUID version1 = uuidOf(submittedV1, "pendingVersionId");
        // Self-created/submitted: the publisher cannot approve its own product.
        assertThat(publisher.username()).isNotEqualTo(reviewer.username());
        ResponseEntity<Map<String, Object>> approvedV1 = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE", "comment", "v1 approved"),
                reviewer.token());
        assertThat(approvedV1.getStatusCode()).as("approve v1: %s", approvedV1.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approvedV1.getBody())
                .containsEntry("status", "PUBLISHED")
                .containsEntry("publishedVersionId", version1.toString())
                .containsEntry("publishedVersionNo", 1);
        assertThat(versionAt(approvedV1, 0)).containsEntry("status", "PUBLISHED");

        // --- consumer catalog: DENY fields hidden, MASK field marked -----------
        ResponseEntity<Map<String, Object>> catalog = get(
                restTemplate, "/api/v1/market/catalog?keyword=" + productCode, consumer.token());
        assertThat(catalog.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(catalog)).isEqualTo(1L);
        Map<String, Object> catalogItem = items(catalog).get(0);
        assertThat(catalogItem)
                .containsEntry("id", productId.toString())
                .containsEntry("code", productCode)
                .containsEntry("name", productName)
                .containsEntry("category", "customer-360")
                .containsEntry("deliveryMode", "API")
                .containsEntry("status", "PUBLISHED")
                .containsEntry("versionNo", 1);
        assertThat(catalogItem.get("tags")).isEqualTo(List.of("customer", "e2e"));
        List<Map<String, Object>> catalogFields = allowedFields(catalogItem);
        assertThat(catalogFields.stream().map(field -> field.get("fieldName")).toList())
                .containsExactly("id", "customer_name", "phone", "balance", "status");
        Map<String, Object> catalogPhone = catalogFields.stream()
                .filter(field -> "phone".equals(field.get("fieldName"))).findFirst().orElseThrow();
        assertThat(catalogPhone).containsEntry("masked", true).containsEntry("maskType", "PARTIAL");
        assertThat(catalogFields.stream().filter(field -> !"phone".equals(field.get("fieldName"))))
                .allSatisfy(field -> assertThat(field.get("masked")).isEqualTo(false));
        assertThat(listOf(catalogItem, "fieldIds").stream().map(String::valueOf).toList()).containsExactly(
                fieldIds.get("id").toString(), fieldIds.get("customer_name").toString(),
                fieldIds.get("phone").toString(), fieldIds.get("balance").toString(),
                fieldIds.get("status").toString());
        ResponseEntity<Map<String, Object>> catalogDetail = get(
                restTemplate, "/api/v1/market/catalog/" + productId, consumer.token());
        assertThat(catalogDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalogDetail.getBody())
                .containsEntry("datasetId", datasetId.toString())
                .containsEntry("versionNo", 1)
                .containsEntry("deliveryMode", "API");
        assertThat(allowedFields(catalogDetail.getBody()).stream().map(field -> field.get("fieldName")).toList())
                .containsExactly("id", "customer_name", "phone", "balance", "status");

        // --- consumer applies; approver approves; grant uses requested expiry ---
        OffsetDateTime requestedExpiry = OffsetDateTime.now(ZoneOffset.UTC).plusDays(14)
                .truncatedTo(ChronoUnit.SECONDS);
        String purpose = "E2E customer insight analysis";
        ResponseEntity<Map<String, Object>> applied = post(
                restTemplate,
                "/api/v1/market/applications",
                mapOf(
                        "productId", productId,
                        "purpose", purpose,
                        "requestedExpiresAt", requestedExpiry.toString()),
                consumer.token());
        assertThat(applied.getStatusCode()).as("apply: %s", applied.getBody()).isEqualTo(HttpStatus.CREATED);
        UUID applicationId = uuidOf(applied, "id");
        assertThat(applied.getBody())
                .containsEntry("status", "PENDING")
                .containsEntry("applicant", consumer.username())
                .containsEntry("productCode", productCode)
                .containsEntry("productStatus", "PUBLISHED");
        assertThat(applied.getBody().get("grantId")).isNull();
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", productId, "purpose", "duplicate pending"), consumer.token()),
                HttpStatus.CONFLICT, "conflict");

        ResponseEntity<Map<String, Object>> queue = get(
                restTemplate, "/api/v1/market/applications?status=PENDING&productId=" + productId,
                approver.token());
        assertThat(total(queue)).isEqualTo(1L);
        assertThat(items(queue).get(0))
                .containsEntry("id", applicationId.toString())
                .containsEntry("applicant", consumer.username())
                .containsEntry("productStatus", "PUBLISHED");
        assertError(post(restTemplate, "/api/v1/market/applications/" + applicationId + "/approve",
                mapOf("comment", "self approval is not allowed"), consumer.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        ResponseEntity<Map<String, Object>> approvedApplication = post(
                restTemplate,
                "/api/v1/market/applications/" + applicationId + "/approve",
                mapOf("comment", "approved for customer insight"),
                approver.token());
        assertThat(approvedApplication.getStatusCode()).as("approve application: %s",
                approvedApplication.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(approvedApplication.getBody())
                .containsEntry("status", "APPROVED")
                .containsEntry("reviewer", approver.username())
                .containsEntry("reviewComment", "approved for customer insight");
        UUID grantId = uuidOf(approvedApplication, "grantId");
        assertThat(grantId).isNotNull();
        ResponseEntity<Map<String, Object>> mineGrants = get(
                restTemplate, "/api/v1/market/grants/mine", consumer.token());
        assertThat(total(mineGrants)).isEqualTo(1L);
        Map<String, Object> grant = items(mineGrants).get(0);
        assertThat(grant)
                .containsEntry("id", grantId.toString())
                .containsEntry("applicationId", applicationId.toString())
                .containsEntry("subjectType", "USER")
                .containsEntry("subjectId", consumer.username())
                .containsEntry("status", "ACTIVE")
                .containsEntry("grantedBy", approver.username());
        assertThat(Instant.parse((String) grant.get("expiresAt"))).isEqualTo(requestedExpiry.toInstant());
        assertThat(Instant.parse((String) grant.get("startsAt")))
                .isBeforeOrEqualTo(Instant.now().plusSeconds(1));

        // --- API delivery: query with DENY/MASK enforced by the engine ----------
        ResponseEntity<Map<String, Object>> maskedQuery = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/query",
                mapOf(
                        "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name"),
                                fieldIds.get("phone"), fieldIds.get("balance")),
                        "filters", List.of(mapOf(
                                "fieldId", fieldIds.get("status"), "operator", "EQ", "value", "active")),
                        "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC")),
                        "page", 1,
                        "size", 10),
                consumer.token());
        assertThat(maskedQuery.getStatusCode()).as("masked query: %s", maskedQuery.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(maskedQuery.getBody())
                .containsEntry("page", 1)
                .containsEntry("size", 10)
                .containsEntry("truncated", false);
        assertThat(columnNames(maskedQuery)).containsExactly("id", "customer_name", "phone", "balance");
        assertThat(columnMasked(maskedQuery)).containsExactly(false, false, true, false);
        List<?> queryRows = listOf(maskedQuery.getBody(), "rows");
        assertThat(queryRows).hasSize(3);
        List<?> firstRow = (List<?>) queryRows.get(0);
        assertThat(((Number) firstRow.get(0)).longValue()).isEqualTo(1L);
        assertThat(firstRow.get(1)).isEqualTo("Alice");
        assertThat(firstRow.get(2)).isEqualTo("1*********0");
        assertThat(((Number) firstRow.get(3)).doubleValue()).isEqualTo(12345.67);
        List<?> secondRow = (List<?>) queryRows.get(1);
        assertThat(((Number) secondRow.get(0)).longValue()).isEqualTo(3L);
        assertThat(secondRow.get(1)).isEqualTo("C, \"quoted\"");
        assertThat(secondRow.get(2)).isEqualTo("1*********0");
        List<?> thirdRow = (List<?>) queryRows.get(2);
        assertThat(((Number) thirdRow.get(0)).longValue()).isEqualTo(4L);
        assertThat(thirdRow.get(1)).isEqualTo("Dave");
        assertThat(thirdRow.get(2)).isNull();
        assertThat(maskedQuery.getBody().toString())
                .doesNotContain("13800138000").doesNotContain("13900139000")
                .doesNotContain("13700137000").doesNotContain("alice@example.com")
                .doesNotContain("bob@example.com");

        // fields omitted = all allowed fields; email/note are DENY -> engine 403.
        ResponseEntity<Map<String, Object>> defaultQuery = post(
                restTemplate, "/api/v1/market/products/" + productId + "/query", mapOf(), consumer.token());
        assertError(defaultQuery, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) defaultQuery.getBody().get("message"))
                .contains("column access denied")
                .contains(columnIds.get("email").toString())
                .contains(columnIds.get("note").toString());
        assertThat(defaultQuery.getBody().toString()).doesNotContain("alice@example.com");
        // Selecting or filtering a DENY column is denied as well.
        ResponseEntity<Map<String, Object>> deniedSelection = post(
                restTemplate, "/api/v1/market/products/" + productId + "/query",
                mapOf("fields", List.of(fieldIds.get("id"), fieldIds.get("email"))), consumer.token());
        assertError(deniedSelection, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedSelection.getBody().get("message"))
                .contains("column access denied").contains(columnIds.get("email").toString());
        ResponseEntity<Map<String, Object>> deniedNoteFilter = post(
                restTemplate, "/api/v1/market/products/" + productId + "/query",
                mapOf(
                        "fields", List.of(fieldIds.get("id")),
                        "filters", List.of(mapOf(
                                "fieldId", fieldIds.get("note"), "operator", "EQ", "value", "plain"))),
                consumer.token());
        assertError(deniedNoteFilter, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedNoteFilter.getBody().get("message"))
                .contains("column access denied").contains(columnIds.get("note").toString());
        ResponseEntity<Map<String, Object>> deniedEmailFilter = post(
                restTemplate, "/api/v1/market/products/" + productId + "/query",
                mapOf(
                        "fields", List.of(fieldIds.get("id")),
                        "filters", List.of(mapOf(
                                "fieldId", fieldIds.get("email"), "operator", "EQ", "value", "alice@example.com"))),
                consumer.token());
        assertError(deniedEmailFilter, HttpStatus.FORBIDDEN, "forbidden");
        assertThat(deniedEmailFilter.getBody().toString()).doesNotContain("alice@example.com");

        // The v1 product is API-only: export is a mode conflict (JSON, no data).
        ResponseEntity<byte[]> exportWhileApi = exportRaw(
                consumer, productId, mapOf("fields", List.of(fieldIds.get("id"))));
        assertThat(exportWhileApi.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(exportWhileApi.getHeaders().getContentType().toString()).contains("application/json");
        assertThat(new String(exportWhileApi.getBody(), StandardCharsets.UTF_8))
                .contains("\"error\":\"conflict\"").contains("delivery mode is API");

        // --- offline, edit in OFFLINE, submit v2 (FILE), approve -> publish -----
        ResponseEntity<Map<String, Object>> offline = post(
                restTemplate, "/api/v1/market/products/" + productId + "/offline", null, publisher.token());
        assertThat(offline.getStatusCode()).as("offline: %s", offline.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(offline.getBody()).containsEntry("status", "OFFLINE");
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + productCode, consumer.token())))
                .isZero();

        String v2Name = productName + " (v2 file)";
        ResponseEntity<Map<String, Object>> updatedV2 = put(
                restTemplate,
                "/api/v1/market/products/" + productId,
                mapOf(
                        "name", v2Name,
                        "description", "End-to-end market product v2 CSV",
                        "category", "customer-360",
                        "tags", List.of("customer", "e2e", "csv"),
                        "datasetId", datasetId,
                        "fieldIds", allFields,
                        "deliveryMode", "FILE"),
                publisher.token());
        assertThat(updatedV2.getStatusCode()).as("update v2: %s", updatedV2.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updatedV2.getBody())
                .containsEntry("status", "OFFLINE")
                .containsEntry("deliveryMode", "FILE");
        ResponseEntity<Map<String, Object>> submittedV2 = post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, publisher.token());
        assertThat(submittedV2.getStatusCode()).as("submit v2: %s", submittedV2.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(submittedV2.getBody())
                .containsEntry("status", "PENDING_REVIEW")
                .containsEntry("latestVersionNo", 2);
        UUID version2 = uuidOf(submittedV2, "pendingVersionId");
        assertThat(version2).isNotEqualTo(version1);
        ResponseEntity<Map<String, Object>> approvedV2 = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                mapOf("decision", "APPROVE", "comment", "v2 CSV approved"),
                reviewer.token());
        assertThat(approvedV2.getStatusCode()).as("approve v2: %s", approvedV2.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approvedV2.getBody())
                .containsEntry("status", "PUBLISHED")
                .containsEntry("publishedVersionId", version2.toString())
                .containsEntry("publishedVersionNo", 2);
        assertThat(versionAt(approvedV2, 0)).containsEntry("id", version2.toString())
                .containsEntry("deliveryMode", "FILE").containsEntry("status", "PUBLISHED");
        assertThat(versionAt(approvedV2, 1)).containsEntry("id", version1.toString())
                .containsEntry("status", "SUPERSEDED");
        // The existing grant is per product, not per version: still usable.
        ResponseEntity<Map<String, Object>> catalogV2 = get(
                restTemplate, "/api/v1/market/catalog/" + productId, consumer.token());
        assertThat(catalogV2.getBody())
                .containsEntry("name", v2Name)
                .containsEntry("deliveryMode", "FILE")
                .containsEntry("versionNo", 2);
        assertThat(allowedFields(catalogV2.getBody()).stream().map(field -> field.get("fieldName")).toList())
                .containsExactly("id", "customer_name", "phone", "balance", "status");

        // v2 is FILE-only: query is now a mode conflict.
        ResponseEntity<Map<String, Object>> queryAfterV2 = post(
                restTemplate, "/api/v1/market/products/" + productId + "/query",
                mapOf("fields", List.of(fieldIds.get("id"))), consumer.token());
        assertError(queryAfterV2, HttpStatus.CONFLICT, "conflict");
        assertThat((String) queryAfterV2.getBody().get("message"))
                .contains("delivery mode is FILE").contains("export endpoint");

        // --- CSV export: masked phone, neutralized formula, clean filename -----
        ResponseEntity<byte[]> csvResponse = exportRaw(
                consumer,
                productId,
                mapOf(
                        "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name"),
                                fieldIds.get("phone"), fieldIds.get("note")),
                        "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC"))));
        assertThat(csvResponse.getStatusCode()).as("csv status").isEqualTo(HttpStatus.OK);
        assertThat(csvResponse.getHeaders().getContentType().toString())
                .contains("text/csv").contains("charset=UTF-8");
        assertThat(csvResponse.getHeaders().getFirst("Content-Disposition"))
                .contains("attachment").contains("product-" + productCode + "-v2.csv");
        assertThat(csvResponse.getHeaders().getFirst("X-Export-Max-Rows")).isEqualTo("1000");
        assertThat(csvResponse.getHeaders().getContentLength()).isEqualTo(csvResponse.getBody().length);
        String csv = new String(csvResponse.getBody(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("id,customer_name,phone,note\r\n");
        assertThat(csv).contains("1,Alice,1*********0,plain\r\n");
        assertThat(csv).contains("2,Bob,1*********0,\r\n");
        assertThat(csv).contains("3,\"C, \"\"quoted\"\"\",1*********0,\"line1\nline2\"\r\n");
        assertThat(csv).contains("4,Dave,,x\r\n");
        assertThat(csv).contains("5,Eve,1*********0,'=SUM(A1)\r\n");
        assertThat(csv)
                .doesNotContain("13800138000").doesNotContain("13900139000")
                .doesNotContain("13700137000").doesNotContain("13600136000")
                .doesNotContain("alice@example.com").doesNotContain(",=SUM(A1)");

        // EXPORT policies differ from QUERY: note stays exportable, email and
        // balance are denied, phone is masked. The error body is still JSON.
        ResponseEntity<byte[]> deniedDefaultExport = exportRaw(consumer, productId, mapOf());
        assertThat(deniedDefaultExport.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(deniedDefaultExport.getHeaders().getContentType().toString()).contains("application/json");
        String deniedDefaultBody = new String(deniedDefaultExport.getBody(), StandardCharsets.UTF_8);
        assertThat(deniedDefaultBody)
                .contains("\"error\":\"forbidden\"").contains("column access denied")
                .contains(columnIds.get("email").toString())
                .contains(columnIds.get("balance").toString())
                .doesNotContain("1*********0");
        ResponseEntity<byte[]> deniedBalanceExport = exportRaw(
                consumer, productId, mapOf("fields", List.of(fieldIds.get("id"), fieldIds.get("balance"))));
        assertThat(deniedBalanceExport.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(new String(deniedBalanceExport.getBody(), StandardCharsets.UTF_8))
                .contains("column access denied").contains(columnIds.get("balance").toString())
                .doesNotContain("12345.67");
        ResponseEntity<byte[]> deniedEmailExport = exportRaw(
                consumer, productId, mapOf("fields", List.of(fieldIds.get("id"), fieldIds.get("email"))));
        assertThat(deniedEmailExport.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(new String(deniedEmailExport.getBody(), StandardCharsets.UTF_8))
                .contains("column access denied").contains(columnIds.get("email").toString())
                .doesNotContain("alice@example.com");

        // --- revoke: delivery is rejected immediately; catalog stays visible ----
        ResponseEntity<Map<String, Object>> revoked = post(
                restTemplate, "/api/v1/market/grants/" + grantId + "/revoke", null, approver.token());
        assertThat(revoked.getStatusCode()).as("revoke: %s", revoked.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(revoked.getBody())
                .containsEntry("status", "REVOKED")
                .containsEntry("revokedBy", approver.username());
        assertThat(revoked.getBody().get("revokedAt")).isNotNull();
        ResponseEntity<Map<String, Object>> queryAfterRevoke = post(
                restTemplate, "/api/v1/market/products/" + productId + "/query",
                mapOf("fields", List.of(fieldIds.get("id"))), consumer.token());
        assertError(queryAfterRevoke, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) queryAfterRevoke.getBody().get("message")).contains("revoked");
        ResponseEntity<byte[]> exportAfterRevoke = exportRaw(
                consumer, productId, mapOf("fields", List.of(fieldIds.get("id"))));
        assertThat(exportAfterRevoke.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(exportAfterRevoke.getHeaders().getContentType().toString()).contains("application/json");
        assertThat(new String(exportAfterRevoke.getBody(), StandardCharsets.UTF_8))
                .contains("\"error\":\"forbidden\"").contains("revoked")
                .doesNotContain("id,customer_name");
        assertThat(total(get(restTemplate, "/api/v1/market/grants/mine?status=REVOKED", consumer.token())))
                .isEqualTo(1L);
        assertThat(total(get(restTemplate, "/api/v1/market/catalog?keyword=" + productCode, consumer.token())))
                .isEqualTo(1L);

        // --- audit closure -------------------------------------------------------
        assertThat(count(publisher.username(), "MKT_PRODUCT_CREATE", "success")).isEqualTo(1);
        assertThat(count(publisher.username(), "MKT_PRODUCT_UPDATE", "success")).isEqualTo(1);
        assertThat(count(publisher.username(), "MKT_PRODUCT_SUBMIT", "success")).isEqualTo(2);
        assertThat(count(publisher.username(), "MKT_PRODUCT_OFFLINE", "success")).isEqualTo(1);
        List<Map<String, Object>> productAudits = MarketTestSupport.auditRows(jdbcTemplate, publisher.username())
                .stream()
                .filter(row -> String.valueOf(row.get("action")).startsWith("MKT_PRODUCT_"))
                .toList();
        assertThat(productAudits).hasSize(5);
        assertThat(productAudits).allSatisfy(row -> {
            assertThat(row).containsEntry("result", "success").containsEntry("resource_type", "product");
            assertThat(row.get("resource_id")).isEqualTo(productId.toString());
        });
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, reviewer.username(), "MKT_PRODUCT_REVIEW", "success"))
                .hasSize(2);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, reviewer.username(), "MKT_PRODUCT_REVIEW", "success")
                .stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(detail -> detail.contains("versionNo=1") && detail.contains("decision=APPROVE"))
                .anyMatch(detail -> detail.contains("versionNo=2") && detail.contains("decision=APPROVE"));

        assertThat(count(consumer.username(), "MKT_APPLICATION_CREATE", "success")).isEqualTo(1);
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "success")).isEqualTo(1);
        assertThat(count(consumer.username(), "MKT_DELIVERY_QUERY", "failed")).isEqualTo(6);
        assertThat(count(consumer.username(), "MKT_DELIVERY_EXPORT", "success")).isEqualTo(1);
        assertThat(count(consumer.username(), "MKT_DELIVERY_EXPORT", "failed")).isEqualTo(5);
        List<String> deliveryFailures = MarketTestSupport.auditRows(jdbcTemplate, consumer.username()).stream()
                .filter(row -> "failed".equals(row.get("result")))
                .map(row -> (String) row.get("detail"))
                .toList();
        assertThat(deliveryFailures)
                .anyMatch(detail -> detail.contains("reason=engine_permission_denied"))
                .anyMatch(detail -> detail.contains("reason=mode_mismatch"))
                .anyMatch(detail -> detail.contains("reason=grant_revoked"));

        assertThat(count(approver.username(), "MKT_APPLICATION_APPROVE", "success")).isEqualTo(1);
        assertThat(count(approver.username(), "MKT_GRANT_CREATE", "success")).isEqualTo(1);
        assertThat(count(approver.username(), "MKT_GRANT_REVOKE", "success")).isEqualTo(1);
        Map<String, Object> approveAudit = MarketTestSupport.auditRows(
                jdbcTemplate, approver.username(), "MKT_APPLICATION_APPROVE", "success").get(0);
        assertThat(approveAudit)
                .containsEntry("resource_type", "application")
                .containsEntry("resource_id", applicationId.toString());
        assertThat((String) approveAudit.get("detail"))
                .contains("grantId=" + grantId).contains("productId=" + productId)
                .contains("expiresAt=" + requestedExpiry.toInstant());
        Map<String, Object> grantCreateAudit = MarketTestSupport.auditRows(
                jdbcTemplate, approver.username(), "MKT_GRANT_CREATE", "success").get(0);
        assertThat(grantCreateAudit)
                .containsEntry("resource_type", "grant")
                .containsEntry("resource_id", grantId.toString());
        assertThat((String) grantCreateAudit.get("detail"))
                .contains("subjectType=USER").contains("subjectId=" + consumer.username())
                .contains("applicationId=" + applicationId);
        Map<String, Object> grantRevokeAudit = MarketTestSupport.auditRows(
                jdbcTemplate, approver.username(), "MKT_GRANT_REVOKE", "success").get(0);
        assertThat(grantRevokeAudit)
                .containsEntry("resource_type", "grant")
                .containsEntry("resource_id", grantId.toString());
        assertThat((String) grantRevokeAudit.get("detail"))
                .contains("subjectId=" + consumer.username()).contains("status=REVOKED");

        // Engine-level audits: QUERY/EXPORT success and failure, POLICY_DENY for
        // QUERY (email, note) and EXPORT (email, balance), POLICY_MASK for the
        // masked phone in both actions.
        assertThat(count(consumer.username(), "QUERY", "success")).isEqualTo(1);
        assertThat(count(consumer.username(), "QUERY", "failed")).isEqualTo(4);
        assertThat(count(consumer.username(), "EXPORT", "success")).isEqualTo(1);
        assertThat(count(consumer.username(), "EXPORT", "failed")).isEqualTo(3);
        List<Map<String, Object>> denyAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username(), "POLICY_DENY", "denied");
        assertThat(denyAudits).hasSize(7);
        assertThat(denyAudits).allSatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "data_source")
                    .containsEntry("resource_id", String.valueOf(sourceId));
            assertThat((String) row.get("detail")).contains("sourceId=" + sourceId);
        });
        List<String> denyDetails = denyAudits.stream().map(row -> (String) row.get("detail")).toList();
        assertThat(denyDetails)
                .anyMatch(detail -> detail.contains("action=QUERY") && detail.contains("deniedColumns=2")
                        && detail.contains("columnIds=" + columnIds.get("email") + "," + columnIds.get("note")))
                .anyMatch(detail -> detail.contains("action=QUERY") && detail.contains("columnIds=" + columnIds.get("email"))
                        && !detail.contains("deniedColumns=2"))
                .anyMatch(detail -> detail.contains("action=QUERY") && detail.contains("columnIds=" + columnIds.get("note"))
                        && !detail.contains("deniedColumns=2"))
                .anyMatch(detail -> detail.contains("action=EXPORT") && detail.contains("deniedColumns=2")
                        && detail.contains("columnIds=" + columnIds.get("email") + "," + columnIds.get("balance")))
                .anyMatch(detail -> detail.contains("action=EXPORT") && detail.contains("columnIds=" + columnIds.get("balance"))
                        && !detail.contains("deniedColumns=2"))
                .anyMatch(detail -> detail.contains("action=EXPORT") && detail.contains("columnIds=" + columnIds.get("email"))
                        && !detail.contains("deniedColumns=2"));
        assertThat(denyAudits.stream().filter(row -> ((String) row.get("detail")).contains("action=QUERY")).count())
                .isEqualTo(4);
        assertThat(denyAudits.stream().filter(row -> ((String) row.get("detail")).contains("action=EXPORT")).count())
                .isEqualTo(3);
        List<Map<String, Object>> maskAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username(), "POLICY_MASK", "success");
        assertThat(maskAudits).hasSize(2);
        assertThat(maskAudits.stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(detail -> detail.contains("action=QUERY") && detail.contains("maskedColumns=1")
                        && detail.contains("maskTypes=PARTIAL"))
                .anyMatch(detail -> detail.contains("action=EXPORT") && detail.contains("maskedColumns=1")
                        && detail.contains("maskTypes=PARTIAL"));

        // MKT delivery rows point at the product and never contain data values.
        List<Map<String, Object>> consumerAudits = MarketTestSupport.auditRows(jdbcTemplate, consumer.username());
        for (Map<String, Object> row : consumerAudits) {
            String detail = String.valueOf(row.get("detail"));
            assertThat(detail)
                    .doesNotContain("13800138000")
                    .doesNotContain("13900139000")
                    .doesNotContain("13700137000")
                    .doesNotContain("13600136000")
                    .doesNotContain("alice@example.com")
                    .doesNotContain("bob@example.com")
                    .doesNotContain("12345.67")
                    .doesNotContain("SUM(A1)")
                    .doesNotContain("Alice")
                    .doesNotContain("plain");
            if ("MKT_DELIVERY_QUERY".equals(row.get("action")) || "MKT_DELIVERY_EXPORT".equals(row.get("action"))) {
                assertThat(row).containsEntry("resource_type", "product")
                        .containsEntry("resource_id", productId.toString());
            }
        }
        // The consumer never gained analytics authority; nothing bypassed the product grant.
        assertThat(jdbcTemplate.queryForList(
                "select id from mkt_product_grant where product_id = ? and subject_id = ?",
                UUID.class, productId, consumer.username())).hasSize(1);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from mkt_product_grant where product_id = ?", Long.class, productId)).isEqualTo(1L);
    }

    // ------------------------------------------------------------------
    // Real API fixtures
    // ------------------------------------------------------------------

    private void createGovernanceSourceAndDataset() {
        ResponseEntity<Map<String, Object>> createdSource = post(
                restTemplate,
                "/api/v1/governance/data-sources",
                mapOf(
                        "code", unique("market_e2e_src"),
                        "name", "Market E2E source",
                        "sourceType", "POSTGRESQL",
                        "jdbcUrl", testJdbcUrl,
                        "username", testDbUsername,
                        "password", testDbPassword,
                        "description", "Phase 8 market E2E source",
                        "enabled", true),
                adminToken);
        assertThat(createdSource.getStatusCode()).as("create source: %s", createdSource.getBody())
                .isEqualTo(HttpStatus.CREATED);
        sourceId = MarketTestSupport.idOf(createdSource);
        assertThat(createdSource.getBody()).doesNotContainKey("password").doesNotContainKey("passwordCipher");

        ResponseEntity<Map<String, Object>> sync = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId + "/sync",
                mapOf("schemas", List.of(AnalyticsSampleSchema.SCHEMA)),
                adminToken);
        assertThat(sync.getStatusCode()).as("sync: %s", sync.getBody()).isEqualTo(HttpStatus.CREATED);
        assertThat(sync.getBody()).containsEntry("status", "SUCCEEDED");

        ResponseEntity<Map<String, Object>> assets = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId
                        + "&assetType=PHYSICAL_TABLE&keyword=customers&size=50",
                adminToken);
        assertThat(assets.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> customersAsset = items(assets).stream()
                .filter(asset -> "customers".equals(asset.get("physicalName")))
                .findFirst()
                .orElseThrow();
        UUID assetId = UUID.fromString((String) customersAsset.get("id"));
        ResponseEntity<Map<String, Object>> assetDetail = get(
                restTemplate, "/api/v1/governance/assets/" + assetId, adminToken);
        assertThat(assetDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        for (Object entry : listOf(assetDetail.getBody(), "columns")) {
            Map<String, Object> column = asMap(entry);
            columnIds.put((String) column.get("name"), UUID.fromString((String) column.get("id")));
        }
        assertThat(columnIds).containsKeys("id", "name", "phone", "email", "balance", "status", "note");

        List<Map<String, Object>> fields = List.of(
                mapOf("name", "id", "sourceColumnId", columnIds.get("id")),
                mapOf("name", "customer_name", "sourceColumnId", columnIds.get("name")),
                mapOf("name", "phone", "sourceColumnId", columnIds.get("phone")),
                mapOf("name", "email", "sourceColumnId", columnIds.get("email")),
                mapOf("name", "balance", "sourceColumnId", columnIds.get("balance")),
                mapOf("name", "status", "sourceColumnId", columnIds.get("status")),
                mapOf("name", "note", "sourceColumnId", columnIds.get("note")));
        ResponseEntity<Map<String, Object>> createdDataset = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("market_e2e_ds"),
                        "name", "Market E2E customers",
                        "description", "Phase 8 E2E dataset from synced physical asset",
                        "assetId", assetId,
                        "enabled", true,
                        "fields", fields),
                adminToken);
        assertThat(createdDataset.getStatusCode()).as("create dataset: %s", createdDataset.getBody())
                .isEqualTo(HttpStatus.CREATED);
        datasetId = uuidOf(createdDataset, "id");
        datasetIds.add(datasetId);
        for (Object entry : listOf(createdDataset.getBody(), "fields")) {
            Map<String, Object> field = asMap(entry);
            fieldIds.put((String) field.get("name"), UUID.fromString((String) field.get("id")));
        }
        assertThat(fieldIds).containsKeys(
                "id", "customer_name", "phone", "email", "balance", "status", "note");
    }

    private Actor actor(String... permissions) {
        String username = unique("market-e2e-user");
        long roleId = AnalyticsTestSupport.createRole(restTemplate, adminToken, permissions);
        long userId = AnalyticsTestSupport.createUser(restTemplate, adminToken, username, USER_PASSWORD, roleId);
        roleIds.add(roleId);
        userIds.add(userId);
        usernames.add(username);
        String token = MarketTestSupport.loginAndGetToken(restTemplate, username, USER_PASSWORD);
        return new Actor(userId, username, roleId, token);
    }

    private void createPolicy(
            long userId, UUID columnId, String action, String effect, String maskType) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/data-policies",
                mapOf(
                        "subjectType", "USER",
                        "subjectId", String.valueOf(userId),
                        "resourceType", "COLUMN",
                        "resourceId", columnId.toString(),
                        "action", action,
                        "effect", effect,
                        "maskType", maskType,
                        "enabled", true),
                adminToken);
        assertThat(created.getStatusCode()).as("create policy: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        policyIds.add(MarketTestSupport.idOf(created));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private ResponseEntity<byte[]> exportRaw(Actor actor, UUID productId, Object body) {
        return postForBytes(
                restTemplate,
                "/api/v1/market/products/" + productId + "/export",
                body,
                actor.token());
    }

    private long count(String actor, String action, String result) {
        return MarketTestSupport.auditRows(jdbcTemplate, actor).stream()
                .filter(row -> action.equals(row.get("action")) && result.equals(row.get("result")))
                .count();
    }

    private Map<String, Object> versionAt(ResponseEntity<Map<String, Object>> response, int index) {
        return asMap(listOf(response.getBody(), "versions").get(index));
    }

    private static List<Map<String, Object>> allowedFields(Map<String, Object> body) {
        return listOf(body, "allowedFields").stream().map(MarketTestSupport::asMap).toList();
    }

    private static List<String> columnNames(ResponseEntity<Map<String, Object>> response) {
        return listOf(response.getBody(), "columns").stream()
                .map(entry -> (String) asMap(entry).get("name"))
                .toList();
    }

    private static List<Object> columnMasked(ResponseEntity<Map<String, Object>> response) {
        return listOf(response.getBody(), "columns").stream()
                .map(entry -> asMap(entry).get("masked"))
                .toList();
    }
}
