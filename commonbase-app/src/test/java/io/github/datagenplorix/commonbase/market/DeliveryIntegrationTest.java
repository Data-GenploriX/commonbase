package io.github.datagenplorix.commonbase.market;

import static io.github.datagenplorix.commonbase.market.MarketTestSupport.asMap;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.assertError;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.get;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.listOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.post;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.postForBytes;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.put;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.unique;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.GrantFixture;
import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.MarketActor;
import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.PublishedProduct;

/**
 * Phase 8 product delivery against real PostgreSQL: active-grant checks, API
 * query, FILE CSV export, whitelist enforcement for fields/filters/sort,
 * pagination, mode/offline/dataset/field-state conflicts, data policy
 * DENY/MASK (enforced by the engine), buffered JSON errors and audits.
 */
class DeliveryIntegrationTest extends MarketIntegrationTestBase {

    private static final String QUERY = "MKT_DELIVERY_QUERY";
    private static final String EXPORT = "MKT_DELIVERY_EXPORT";

    // ------------------------------------------------------------------
    // API query
    // ------------------------------------------------------------------

    @Test
    void apiQueryRequiresGrantAndEnforcesWhitelistFiltersSortAndPaging() {
        PublishedProduct product = publishProduct(
                "market-dq",
                List.of(fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("phone"),
                        fieldIds.get("email"), fieldIds.get("balance"), fieldIds.get("status")),
                "API");
        MarketActor consumer = consumer();
        MarketActor approver = approver();

        // No grant yet: 403 before the engine runs; no data and no engine QUERY audit.
        ResponseEntity<Map<String, Object>> noGrant = post(
                restTemplate,
                "/api/v1/market/products/" + product.id() + "/query",
                mapOf("fields", List.of(fieldIds.get("id"))),
                consumer.token());
        assertError(noGrant, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) noGrant.getBody().get("message")).contains("no active grant");
        assertThat(noGrant.getBody().toString()).doesNotContain("Alice").doesNotContain("12345.67");
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "success")).isEmpty();
        assertDeliveryAudit(consumer.username(), QUERY, "failed", product.id(), "no_grant");

        // The consumer has no analytics authority at all, yet product delivery works.
        assertError(get(restTemplate, "/api/v1/analytics/datasets/" + datasetId, consumer.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        grantFor(product.id(), consumer, approver);

        // fields omitted => every allowed field of the published version, in snapshot order.
        ResponseEntity<Map<String, Object>> defaultQuery = post(
                restTemplate, "/api/v1/market/products/" + product.id() + "/query", mapOf(), consumer.token());
        assertThat(defaultQuery.getStatusCode()).as("default query: %s", defaultQuery.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(defaultQuery.getBody())
                .containsEntry("page", 1)
                .containsEntry("size", 50)
                .containsEntry("truncated", false);
        assertThat(columnNames(defaultQuery)).containsExactly(
                "id", "customer_name", "phone", "email", "balance", "status");
        assertThat(columnMasked(defaultQuery)).containsExactly(false, false, false, false, false, false);
        assertThat(listOf(defaultQuery.getBody(), "rows")).hasSize(5);

        // Explicit fields + filter + sort + paging; filter-only status is evaluated.
        ResponseEntity<Map<String, Object>> page1 = post(
                restTemplate,
                "/api/v1/market/products/" + product.id() + "/query",
                mapOf(
                        "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name"),
                                fieldIds.get("balance")),
                        "filters", List.of(mapOf(
                                "fieldId", fieldIds.get("status"), "operator", "EQ", "value", "active")),
                        "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC")),
                        "page", 1,
                        "size", 2),
                consumer.token());
        assertThat(page1.getStatusCode()).as("explicit query: %s", page1.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(page1.getBody())
                .containsEntry("page", 1)
                .containsEntry("size", 2)
                .containsEntry("truncated", true);
        assertThat(columnNames(page1)).containsExactly("id", "customer_name", "balance");
        List<?> rows = listOf(page1.getBody(), "rows");
        assertThat(rows).hasSize(2);
        List<?> firstRow = (List<?>) rows.get(0);
        assertThat(((Number) firstRow.get(0)).longValue()).isEqualTo(1L);
        assertThat(firstRow.get(1)).isEqualTo("Alice");
        assertThat(((Number) firstRow.get(2)).doubleValue()).isEqualTo(12345.67);
        List<?> secondRow = (List<?>) rows.get(1);
        assertThat(((Number) secondRow.get(0)).longValue()).isEqualTo(3L);
        assertThat(secondRow.get(1)).isEqualTo("C, \"quoted\"");
        assertThat(((Number) secondRow.get(2)).doubleValue()).isEqualTo(0.0);

        // Second page returns the remaining active customer, not truncated.
        ResponseEntity<Map<String, Object>> page2 = post(
                restTemplate,
                "/api/v1/market/products/" + product.id() + "/query",
                mapOf(
                        "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name")),
                        "filters", List.of(mapOf(
                                "fieldId", fieldIds.get("status"), "operator", "EQ", "value", "active")),
                        "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC")),
                        "page", 2,
                        "size", 2),
                consumer.token());
        assertThat(page2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page2.getBody()).containsEntry("page", 2).containsEntry("truncated", false);
        List<?> page2Rows = listOf(page2.getBody(), "rows");
        assertThat(page2Rows).hasSize(1);
        assertThat(((List<?>) page2Rows.get(0)).get(0)).isEqualTo(4);

        // Filter values are bound parameters (no raw SQL): a quote/OR payload matches nothing.
        ResponseEntity<Map<String, Object>> injection = post(
                restTemplate,
                "/api/v1/market/products/" + product.id() + "/query",
                mapOf(
                        "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name")),
                        "filters", List.of(mapOf(
                                "fieldId", fieldIds.get("customer_name"),
                                "operator", "EQ",
                                "value", "Alice' OR '1'='1"))),
                consumer.token());
        assertThat(injection.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(injection.getBody(), "rows")).isEmpty();

        // --- field whitelist: note is in the dataset but not allowed by the product.
        assertWhitelistRejected(product, consumer, "fields", List.of(fieldIds.get("note")), "field_not_allowed");
        assertWhitelistRejected(product, consumer, "fields",
                List.of(fieldIds.get("id"), fieldIds.get("note")), "field_not_allowed");
        assertWhitelistRejected(product, consumer, "fields",
                List.of(fieldIds.get("id"), UUID.randomUUID()), "field_not_allowed");
        assertWhitelistRejected(product, consumer, "fields", List.of(), "fields_empty");
        assertWhitelistRejected(product, consumer, "fields",
                List.of(fieldIds.get("id"), fieldIds.get("id")), "fields_duplicate");
        assertWhitelistRejected(product, consumer, "fields",
                Arrays.asList(fieldIds.get("id"), null), "field_not_allowed");
        assertWhitelistRejected(product, consumer, "filters",
                List.of(mapOf("fieldId", fieldIds.get("note"), "operator", "EQ", "value", "plain")),
                "filter_field_not_allowed");
        assertWhitelistRejected(product, consumer, "sort",
                List.of(mapOf("fieldId", fieldIds.get("note"), "direction", "ASC")),
                "sort_field_not_allowed");
        assertWhitelistRejected(product, consumer, "filters",
                List.of(mapOf("fieldId", fieldIds.get("id"), "operator", "DROP", "value", 1)),
                "bad_request");
        assertWhitelistRejected(product, consumer, "sort",
                List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "SIDEWAYS")),
                "bad_request");
        assertWhitelistRejected(product, consumer, "page", 0, "bad_request");
        assertWhitelistRejected(product, consumer, "size", 201, "bad_request");
        assertWhitelistRejected(product, consumer, "size", 0, "bad_request");
        // The whitelist rejection message names the product boundary.
        ResponseEntity<Map<String, Object>> disallowed = post(
                restTemplate,
                "/api/v1/market/products/" + product.id() + "/query",
                mapOf("fields", List.of(fieldIds.get("note"))),
                consumer.token());
        assertError(disallowed, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) disallowed.getBody().get("message"))
                .contains("not allowed by this product").contains(fieldIds.get("note").toString());

        // --- audits: 4 successful deliveries, failures recorded with reason codes only.
        List<Map<String, Object>> consumerAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username());
        List<Map<String, Object>> querySuccess = consumerAudits.stream()
                .filter(row -> QUERY.equals(row.get("action")) && "success".equals(row.get("result")))
                .toList();
        assertThat(querySuccess).hasSize(4);
        assertThat(querySuccess).allSatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "product")
                    .containsEntry("resource_id", product.id().toString());
            String detail = (String) row.get("detail");
            assertThat(detail).contains("productId=").contains("productCode=").contains("versionNo=1")
                    .contains("fields=");
        });
        List<Map<String, Object>> rejected = consumerAudits.stream()
                .filter(row -> QUERY.equals(row.get("action")) && "failed".equals(row.get("result")))
                .toList();
        assertThat(rejected).isNotEmpty();
        assertThat(rejected).allSatisfy(row -> assertThat((String) row.get("detail")).contains("reason="));
        List<String> failedDetails = rejected.stream().map(row -> (String) row.get("detail")).toList();
        assertThat(failedDetails)
                .anyMatch(detail -> detail.contains("reason=no_grant"))
                .anyMatch(detail -> detail.contains("reason=field_not_allowed"))
                .anyMatch(detail -> detail.contains("reason=fields_duplicate"))
                .anyMatch(detail -> detail.contains("reason=fields_empty"))
                .anyMatch(detail -> detail.contains("reason=filter_field_not_allowed"))
                .anyMatch(detail -> detail.contains("reason=sort_field_not_allowed"))
                .anyMatch(detail -> detail.contains("reason=bad_request"));
        // The engine ran only for the 4 successful queries and wrote its own audit rows.
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "success"))
                .hasSize(4);
        // No audit detail contains result values.
        for (Map<String, Object> row : consumerAudits) {
            String detail = String.valueOf(row.get("detail"));
            assertThat(detail).doesNotContain("Alice").doesNotContain("12345.67").doesNotContain("Alice' OR");
        }
    }

    // ------------------------------------------------------------------
    // Grant states
    // ------------------------------------------------------------------

    @Test
    void revokedExpiredAndNotStartedGrantsAreRejected() {
        PublishedProduct product = publishProduct(
                "market-grantstate", List.of(fieldIds.get("id"), fieldIds.get("customer_name")), "API");
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        GrantFixture first = grantFor(product.id(), consumer, approver);

        // Active grant works.
        assertThat(queryOk(consumer, product.id(), List.of(fieldIds.get("id")))).isTrue();

        // Revoked -> 403, no data, reason grant_revoked.
        ResponseEntity<Map<String, Object>> revoked = post(
                restTemplate, "/api/v1/market/grants/" + first.grantId() + "/revoke", null, approver.token());
        assertThat(revoked.getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> afterRevoke = post(
                restTemplate, "/api/v1/market/products/" + product.id() + "/query",
                mapOf("fields", List.of(fieldIds.get("id"))), consumer.token());
        assertError(afterRevoke, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) afterRevoke.getBody().get("message")).contains("revoked");
        assertThat(afterRevoke.getBody().toString()).doesNotContain("Alice");
        assertDeliveryAudit(consumer.username(), QUERY, "failed", product.id(), "grant_revoked");

        // The user can apply again; a new grant re-enables delivery.
        GrantFixture second = grantFor(product.id(), consumer, approver);
        assertThat(queryOk(consumer, product.id(), List.of(fieldIds.get("id")))).isTrue();

        // Expired -> 403, reason grant_expired.
        expireGrant(second.grantId());
        ResponseEntity<Map<String, Object>> afterExpiry = post(
                restTemplate, "/api/v1/market/products/" + product.id() + "/query",
                mapOf("fields", List.of(fieldIds.get("id"))), consumer.token());
        assertError(afterExpiry, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) afterExpiry.getBody().get("message")).contains("expired");
        assertThat(afterExpiry.getBody().toString()).doesNotContain("Alice");
        assertDeliveryAudit(consumer.username(), QUERY, "failed", product.id(), "grant_expired");

        // Not started yet -> 403, reason grant_not_started (future starts_at).
        GrantFixture third = grantFor(product.id(), consumer, approver);
        Instant futureStart = Instant.now().plus(1, ChronoUnit.HOURS);
        jdbcTemplate.update(
                "update mkt_product_grant set starts_at = ?, expires_at = ? where id = ?",
                java.sql.Timestamp.from(futureStart),
                java.sql.Timestamp.from(futureStart.plus(1, ChronoUnit.HOURS)),
                third.grantId());
        ResponseEntity<Map<String, Object>> notStarted = post(
                restTemplate, "/api/v1/market/products/" + product.id() + "/query",
                mapOf("fields", List.of(fieldIds.get("id"))), consumer.token());
        assertError(notStarted, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) notStarted.getBody().get("message")).contains("not active yet");
        assertDeliveryAudit(consumer.username(), QUERY, "failed", product.id(), "grant_not_started");

        // A different user with delivery authority but no grant is rejected even
        // though the product has grants for the applicant.
        MarketActor outsider = actor("market:delivery:query");
        ResponseEntity<Map<String, Object>> outsiderQuery = post(
                restTemplate, "/api/v1/market/products/" + product.id() + "/query",
                mapOf("fields", List.of(fieldIds.get("id"))), outsider.token());
        assertError(outsiderQuery, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) outsiderQuery.getBody().get("message")).contains("no active grant");
        assertDeliveryAudit(outsider.username(), QUERY, "failed", product.id(), "no_grant");
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, outsider.username(), "QUERY", "success")).isEmpty();
    }

    // ------------------------------------------------------------------
    // Mode / offline / dataset state
    // ------------------------------------------------------------------

    @Test
    void modeMismatchOfflineAndDatasetStateAreEnforced() {
        PublishedProduct apiProduct = publishProduct(
                "market-mode-api", List.of(fieldIds.get("id"), fieldIds.get("customer_name")), "API");
        PublishedProduct fileProduct = publishProduct(
                "market-mode-file", List.of(fieldIds.get("id"), fieldIds.get("customer_name")), "FILE");
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        grantFor(apiProduct.id(), consumer, approver);
        grantFor(fileProduct.id(), consumer, approver);

        // Correct modes work.
        assertThat(queryOk(consumer, apiProduct.id(), List.of(fieldIds.get("id")))).isTrue();
        assertThat(exportOk(consumer, fileProduct.id(), mapOf(
                "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name")),
                "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC"))))).isTrue();

        // Wrong endpoint for the published version's mode -> 409.
        ResponseEntity<byte[]> apiExport = exportRaw(consumer, apiProduct.id(), mapOf());
        assertThat(apiExport.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(apiExport.getHeaders().getContentType().toString()).contains("application/json");
        assertThat(new String(apiExport.getBody(), StandardCharsets.UTF_8))
                .contains("\"error\":\"conflict\"")
                .contains("delivery mode is API")
                .doesNotContain("Alice");
        assertDeliveryAudit(consumer.username(), EXPORT, "failed", apiProduct.id(), "mode_mismatch");
        ResponseEntity<Map<String, Object>> fileQuery = post(
                restTemplate, "/api/v1/market/products/" + fileProduct.id() + "/query",
                mapOf("fields", List.of(fieldIds.get("id"))), consumer.token());
        assertError(fileQuery, HttpStatus.CONFLICT, "conflict");
        assertThat((String) fileQuery.getBody().get("message"))
                .contains("delivery mode is FILE").contains("export endpoint");
        assertDeliveryAudit(consumer.username(), QUERY, "failed", fileProduct.id(), "mode_mismatch");

        // Disabled dataset -> 409 for query and export; no data is returned.
        setDatasetEnabled(false);
        try {
            ResponseEntity<Map<String, Object>> disabledQuery = post(
                    restTemplate, "/api/v1/market/products/" + apiProduct.id() + "/query",
                    mapOf("fields", List.of(fieldIds.get("id"))), consumer.token());
            assertError(disabledQuery, HttpStatus.CONFLICT, "conflict");
            assertThat((String) disabledQuery.getBody().get("message")).contains("dataset is disabled");
            assertThat(disabledQuery.getBody().toString()).doesNotContain("Alice");
            assertDeliveryAudit(consumer.username(), QUERY, "failed", apiProduct.id(), "dataset_unavailable");
            ResponseEntity<byte[]> disabledExport = exportRaw(consumer, fileProduct.id(), mapOf());
            assertThat(disabledExport.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(disabledExport.getHeaders().getContentType().toString()).contains("application/json");
            assertThat(new String(disabledExport.getBody(), StandardCharsets.UTF_8))
                    .contains("\"error\":\"conflict\"").contains("dataset is disabled");
            assertDeliveryAudit(consumer.username(), EXPORT, "failed", fileProduct.id(), "dataset_unavailable");
        } finally {
            setDatasetEnabled(true);
        }
        assertThat(queryOk(consumer, apiProduct.id(), List.of(fieldIds.get("id")))).isTrue();
        assertThat(exportOk(consumer, fileProduct.id(), mapOf(
                "fields", List.of(fieldIds.get("id"))))).isTrue();

        // An inactive governance column makes the snapshot field unusable -> 409.
        jdbcTemplate.update("update gov_column set active = false where id = ?", customerColumns.get("name"));
        try {
            ResponseEntity<Map<String, Object>> inactive = post(
                    restTemplate, "/api/v1/market/products/" + apiProduct.id() + "/query",
                    mapOf("fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name"))),
                    consumer.token());
            assertError(inactive, HttpStatus.CONFLICT, "conflict");
            assertThat((String) inactive.getBody().get("message"))
                    .contains("inactive or missing governance column");
            assertDeliveryAudit(consumer.username(), QUERY, "failed", apiProduct.id(), "dataset_field_unusable");
        } finally {
            jdbcTemplate.update("update gov_column set active = true where id = ?", customerColumns.get("name"));
        }
        assertThat(queryOk(consumer, apiProduct.id(),
                List.of(fieldIds.get("id"), fieldIds.get("customer_name")))).isTrue();

        // Offline product -> 403 for both query and export and audit records the reason.
        offlineProduct(adminToken, fileProduct.id());
        ResponseEntity<Map<String, Object>> offlineQuery = post(
                restTemplate, "/api/v1/market/products/" + fileProduct.id() + "/query",
                mapOf("fields", List.of(fieldIds.get("id"))), consumer.token());
        assertError(offlineQuery, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) offlineQuery.getBody().get("message")).contains("not published");
        assertDeliveryAudit(consumer.username(), QUERY, "failed", fileProduct.id(), "product_not_published");
        ResponseEntity<byte[]> offlineExport = exportRaw(consumer, fileProduct.id(), mapOf());
        assertThat(offlineExport.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(offlineExport.getHeaders().getContentType().toString()).contains("application/json");
        assertThat(new String(offlineExport.getBody(), StandardCharsets.UTF_8))
                .contains("\"error\":\"forbidden\"").contains("not published");
        assertDeliveryAudit(consumer.username(), EXPORT, "failed", fileProduct.id(), "product_not_published");

        // A field removed from the dataset after publication makes the published
        // snapshot stale; delivery fails closed (409) instead of serving partial data.
        List<Map<String, Object>> keptFields = new ArrayList<>();
        for (String name : List.of("id", "phone", "email", "balance", "status", "note")) {
            keptFields.add(mapOf(
                    "id", fieldIds.get(name),
                    "name", name,
                    "sourceColumnId", customerColumns.get(name)));
        }
        ResponseEntity<Map<String, Object>> datasetUpdate = put(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId,
                mapOf("fields", keptFields), adminToken);
        assertThat(datasetUpdate.getStatusCode()).as("remove dataset field: %s", datasetUpdate.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(((Number) datasetUpdate.getBody().get("fieldCount")).longValue()).isEqualTo(6L);
        ResponseEntity<Map<String, Object>> stale = post(
                restTemplate, "/api/v1/market/products/" + apiProduct.id() + "/query",
                mapOf("fields", List.of(fieldIds.get("id"))), consumer.token());
        assertError(stale, HttpStatus.CONFLICT, "conflict");
        assertThat((String) stale.getBody().get("message")).contains("no longer belongs to the dataset");
        assertDeliveryAudit(consumer.username(), QUERY, "failed", apiProduct.id(), "dataset_field_missing");

        // Successful vs failed MKT delivery audit counts.
        List<Map<String, Object>> consumerAudits = MarketTestSupport.auditRows(jdbcTemplate, consumer.username());
        assertThat(consumerAudits.stream()
                .filter(row -> QUERY.equals(row.get("action")) && "success".equals(row.get("result"))).count())
                .isEqualTo(3);
        assertThat(consumerAudits.stream()
                .filter(row -> EXPORT.equals(row.get("action")) && "success".equals(row.get("result"))).count())
                .isEqualTo(2);
        assertThat(consumerAudits.stream()
                .filter(row -> QUERY.equals(row.get("action")) && "failed".equals(row.get("result"))).count())
                .isEqualTo(5);
        assertThat(consumerAudits.stream()
                .filter(row -> EXPORT.equals(row.get("action")) && "failed".equals(row.get("result"))).count())
                .isEqualTo(3);
        for (Map<String, Object> row : consumerAudits) {
            String detail = String.valueOf(row.get("detail"));
            assertThat(detail).doesNotContain("Alice").doesNotContain("12345.67").doesNotContain("13800138000");
        }
    }

    // ------------------------------------------------------------------
    // FILE export
    // ------------------------------------------------------------------

    @Test
    void fileExportSetsHeadersNeutralizesCsvAndBuffersJsonErrors() {
        PublishedProduct product = publishProduct(
                "market-file", List.of(fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("note")),
                "FILE");
        MarketActor consumer = consumer();
        MarketActor approver = approver();

        // No grant: the export endpoint still returns the JSON error body, not CSV.
        ResponseEntity<byte[]> noGrant = exportRaw(consumer, product.id(), mapOf());
        assertThat(noGrant.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(noGrant.getHeaders().getContentType().toString()).contains("application/json");
        String noGrantBody = new String(noGrant.getBody(), StandardCharsets.UTF_8);
        assertThat(noGrantBody).contains("\"error\":\"forbidden\"").contains("no active grant")
                .doesNotContain("id,customer_name,note");
        assertDeliveryAudit(consumer.username(), EXPORT, "failed", product.id(), "no_grant");

        grantFor(product.id(), consumer, approver);

        // Fields/filters/sort outside the product whitelist are rejected with JSON.
        assertExportError(consumer, product.id(), mapOf("fields", List.of(fieldIds.get("phone"))),
                HttpStatus.BAD_REQUEST, "bad_request", "field_not_allowed");
        assertExportError(consumer, product.id(), mapOf("fields", List.of()),
                HttpStatus.BAD_REQUEST, "bad_request", "fields_empty");
        assertExportError(consumer, product.id(), mapOf(
                "filters", List.of(mapOf("fieldId", fieldIds.get("phone"), "operator", "EQ", "value", "x"))),
                HttpStatus.BAD_REQUEST, "bad_request", "filter_field_not_allowed");
        assertExportError(consumer, product.id(), mapOf(
                "sort", List.of(mapOf("fieldId", fieldIds.get("phone"), "direction", "ASC"))),
                HttpStatus.BAD_REQUEST, "bad_request", "sort_field_not_allowed");

        // Valid export: headers, filename, row cap, CSV quoting + formula neutralization.
        ResponseEntity<byte[]> exported = exportRaw(
                consumer,
                product.id(),
                mapOf(
                        "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("note")),
                        "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC"))));
        assertThat(exported.getStatusCode()).as("export status").isEqualTo(HttpStatus.OK);
        String contentType = exported.getHeaders().getContentType().toString();
        assertThat(contentType).contains("text/csv").contains("charset=UTF-8");
        String disposition = exported.getHeaders().getFirst("Content-Disposition");
        assertThat(disposition).contains("attachment")
                .contains("product-" + product.code() + "-v1.csv");
        assertThat(exported.getHeaders().getFirst("X-Export-Max-Rows")).isEqualTo("1000");
        assertThat(exported.getHeaders().getContentLength()).isEqualTo(exported.getBody().length);
        String csv = new String(exported.getBody(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("id,customer_name,note\r\n");
        assertThat(csv).contains("1,Alice,plain\r\n");
        assertThat(csv).contains("2,Bob,\r\n");
        assertThat(csv).contains("3,\"C, \"\"quoted\"\"\",\"line1\nline2\"\r\n");
        assertThat(csv).contains("4,Dave,x\r\n");
        assertThat(csv).contains("5,Eve,'=SUM(A1)\r\n");
        assertThat(csv).doesNotContain(",=SUM(A1)");

        // fields omitted on export => all allowed fields; filters still apply.
        ResponseEntity<byte[]> filtered = exportRaw(
                consumer,
                product.id(),
                mapOf(
                        "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name")),
                        "filters", List.of(mapOf(
                                "fieldId", fieldIds.get("customer_name"), "operator", "EQ", "value", "Eve")),
                        "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC"))));
        assertThat(filtered.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(new String(filtered.getBody(), StandardCharsets.UTF_8))
                .startsWith("id,customer_name\r\n")
                .contains("5,Eve\r\n");
        // page/size are ignored for exports (even values a query would reject).
        ResponseEntity<byte[]> exportWithPaging = exportRaw(
                consumer, product.id(), mapOf("page", 0, "size", 999));
        assertThat(exportWithPaging.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(new String(exportWithPaging.getBody(), StandardCharsets.UTF_8))
                .startsWith("id,customer_name,note\r\n");

        // Audit closure: 3 successful exports (explicit, filtered, paged-ignored),
        // 5 rejected attempts, engine EXPORT rows only for the successful ones.
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), EXPORT, "success")).hasSize(3);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), EXPORT, "failed")).hasSize(5);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "EXPORT", "success")).hasSize(3);
        List<String> failedDetails = MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), EXPORT, "failed")
                .stream().map(row -> (String) row.get("detail")).toList();
        assertThat(failedDetails)
                .anyMatch(detail -> detail.contains("reason=no_grant"))
                .anyMatch(detail -> detail.contains("reason=field_not_allowed"))
                .anyMatch(detail -> detail.contains("reason=fields_empty"))
                .anyMatch(detail -> detail.contains("reason=filter_field_not_allowed"))
                .anyMatch(detail -> detail.contains("reason=sort_field_not_allowed"));
        for (Map<String, Object> row : MarketTestSupport.auditRows(jdbcTemplate, consumer.username())) {
            String detail = String.valueOf(row.get("detail"));
            assertThat(detail).doesNotContain("Alice").doesNotContain("SUM(A1)").doesNotContain("quoted");
        }
    }

    // ------------------------------------------------------------------
    // Data policies stay authoritative
    // ------------------------------------------------------------------

    @Test
    void dataPoliciesDenyMaskAndDefaultFieldsStayAuthoritative() {
        PublishedProduct product = publishProduct(
                "market-policy",
                List.of(fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("phone"),
                        fieldIds.get("email"), fieldIds.get("balance")),
                "API");
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        createColumnPolicy(consumer.userId(), customerColumns.get("email"), "QUERY", "DENY", null);
        createColumnPolicy(consumer.userId(), customerColumns.get("phone"), "QUERY", "MASK", "PARTIAL");
        grantFor(product.id(), consumer, approver);

        // Catalog detail filters DENY fields and marks MASK fields for this user;
        // the visible field IDs are what the UI can send as an explicit subset.
        ResponseEntity<Map<String, Object>> catalogDetail = get(
                restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token());
        assertThat(catalogDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> allowed = listOf(catalogDetail.getBody(), "allowedFields").stream()
                .map(MarketTestSupport::asMap)
                .toList();
        assertThat(allowed.stream().map(field -> field.get("fieldName")).toList())
                .containsExactly("id", "customer_name", "phone", "balance");
        Map<String, Object> phoneField = allowed.stream()
                .filter(field -> "phone".equals(field.get("fieldName"))).findFirst().orElseThrow();
        assertThat(phoneField).containsEntry("masked", true).containsEntry("maskType", "PARTIAL");
        assertThat(allowed.stream().filter(field -> "phone".equals(field.get("fieldName"))).count())
                .isEqualTo(1L);
        assertThat(allowed.stream().filter(field -> "email".equals(field.get("fieldName")))).isEmpty();
        assertThat(allowed.stream().filter(field -> !"phone".equals(field.get("fieldName"))))
                .allSatisfy(field -> assertThat(field.get("masked")).isEqualTo(false));
        assertThat(listOf(catalogDetail.getBody(), "fieldIds").stream().map(String::valueOf).toList())
                .containsExactly(
                        fieldIds.get("id").toString(), fieldIds.get("customer_name").toString(),
                        fieldIds.get("phone").toString(), fieldIds.get("balance").toString());

        // fields omitted = all allowed fields of the version -> includes the DENY
        // email column, so the engine rejects the whole query (403).
        ResponseEntity<Map<String, Object>> defaultQuery = post(
                restTemplate, "/api/v1/market/products/" + product.id() + "/query", mapOf(), consumer.token());
        assertError(defaultQuery, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) defaultQuery.getBody().get("message"))
                .contains("column access denied").contains(customerColumns.get("email").toString());
        assertThat(defaultQuery.getBody().toString()).doesNotContain("alice@example.com");

        // Explicit visible subset succeeds; phone is masked by the engine.
        ResponseEntity<Map<String, Object>> maskedQuery = post(
                restTemplate,
                "/api/v1/market/products/" + product.id() + "/query",
                mapOf(
                        "fields", List.of(fieldIds.get("id"), fieldIds.get("customer_name"),
                                fieldIds.get("phone"), fieldIds.get("balance")),
                        "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC"))),
                consumer.token());
        assertThat(maskedQuery.getStatusCode()).as("masked query: %s", maskedQuery.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(columnNames(maskedQuery)).containsExactly("id", "customer_name", "phone", "balance");
        assertThat(columnMasked(maskedQuery)).containsExactly(false, false, true, false);
        String maskedPhone = "1" + "*".repeat(9) + "0";
        List<?> rows = listOf(maskedQuery.getBody(), "rows");
        assertThat(rows).hasSize(5);
        assertThat(((List<?>) rows.get(0)).get(2)).isEqualTo(maskedPhone);
        assertThat(((List<?>) rows.get(0)).get(1)).isEqualTo("Alice");
        assertThat(maskedQuery.getBody().toString())
                .doesNotContain("13800138000").doesNotContain("alice@example.com");

        // A DENY column cannot be selected or used as a filter, even though it is
        // in the product's allowed field list.
        ResponseEntity<Map<String, Object>> deniedSelection = post(
                restTemplate, "/api/v1/market/products/" + product.id() + "/query",
                mapOf("fields", List.of(fieldIds.get("id"), fieldIds.get("email"))), consumer.token());
        assertError(deniedSelection, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedSelection.getBody().get("message"))
                .contains("column access denied").contains(customerColumns.get("email").toString());
        ResponseEntity<Map<String, Object>> deniedFilter = post(
                restTemplate, "/api/v1/market/products/" + product.id() + "/query",
                mapOf(
                        "fields", List.of(fieldIds.get("id")),
                        "filters", List.of(mapOf(
                                "fieldId", fieldIds.get("email"),
                                "operator", "EQ",
                                "value", "alice@example.com"))),
                consumer.token());
        assertError(deniedFilter, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedFilter.getBody().get("message")).contains("column access denied");
        assertThat(deniedFilter.getBody().toString()).doesNotContain("alice@example.com");

        // Audit closure: MKT_DELIVERY_QUERY records success/failures, the engine
        // records QUERY success/failure, POLICY_DENY and POLICY_MASK.
        List<Map<String, Object>> consumerAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username());
        assertThat(consumerAudits.stream()
                .filter(row -> QUERY.equals(row.get("action")) && "success".equals(row.get("result"))).count())
                .isEqualTo(1);
        List<Map<String, Object>> failedDelivery = consumerAudits.stream()
                .filter(row -> QUERY.equals(row.get("action")) && "failed".equals(row.get("result")))
                .toList();
        assertThat(failedDelivery).hasSize(3);
        assertThat(failedDelivery).allSatisfy(row ->
                assertThat((String) row.get("detail")).contains("reason=engine_permission_denied"));
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "success")).hasSize(1);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "failed")).hasSize(3);
        List<Map<String, Object>> denyAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username(), "POLICY_DENY", "denied");
        assertThat(denyAudits).hasSize(3);
        assertThat(denyAudits).allSatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "data_source")
                    .containsEntry("resource_id", String.valueOf(sourceId));
            String detail = (String) row.get("detail");
            assertThat(detail).contains("action=QUERY").contains("columnIds=" + customerColumns.get("email"));
        });
        List<Map<String, Object>> maskAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username(), "POLICY_MASK", "success");
        assertThat(maskAudits).hasSize(1);
        assertThat((String) maskAudits.get(0).get("detail"))
                .contains("action=QUERY").contains("maskedColumns=1");
        for (Map<String, Object> row : consumerAudits) {
            String detail = String.valueOf(row.get("detail"));
            assertThat(detail)
                    .doesNotContain("13800138000")
                    .doesNotContain("alice@example.com")
                    .doesNotContain("Alice")
                    .doesNotContain("12345.67");
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    @Test
    void malformedDeliveryRequestsAreAuditedBeforeBusinessChecks() {
        PublishedProduct product = publishProduct(
                "market-malformed", List.of(fieldIds.get("id"), fieldIds.get("customer_name")), "API");
        MarketActor consumer = consumer();

        // Invalid UUID inside the body fails JSON argument resolution before the
        // delivery service runs (no grant is needed to reach this failure) and is
        // audited as a failed delivery with a safe reason code.
        assertError(post(restTemplate, "/api/v1/market/products/" + product.id() + "/query",
                mapOf("fields", List.of("not-a-uuid")), consumer.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products/" + product.id() + "/export",
                mapOf("fields", List.of("not-a-uuid")), consumer.token()),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Invalid product UUID in the path fails argument conversion; audited
        // without echoing the raw malformed segment into the audit detail.
        assertError(post(restTemplate, "/api/v1/market/products/not-a-uuid/query", mapOf(), consumer.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/products/not-a-uuid/export", mapOf(), consumer.token()),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Malformed non-delivery requests (product create) are not delivery audits.
        assertError(post(restTemplate, "/api/v1/market/products", "not-an-object", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, MarketTestSupport.ADMIN_USERNAME)
                .stream()
                .filter(row -> String.valueOf(row.get("action")).startsWith("MKT_DELIVERY_"))
                .toList()).isEmpty();

        List<Map<String, Object>> failures = MarketTestSupport.auditRows(jdbcTemplate, consumer.username())
                .stream()
                .filter(row -> "failed".equals(row.get("result")))
                .filter(row -> String.valueOf(row.get("action")).startsWith("MKT_DELIVERY_"))
                .toList();
        assertThat(failures).hasSize(4);
        assertThat(failures.stream().filter(row -> "MKT_DELIVERY_QUERY".equals(row.get("action"))).count())
                .isEqualTo(2);
        assertThat(failures.stream().filter(row -> "MKT_DELIVERY_EXPORT".equals(row.get("action"))).count())
                .isEqualTo(2);
        assertThat(failures).allSatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "product");
            assertThat((String) row.get("detail"))
                    .contains("reason=malformed_request")
                    .doesNotContain("not-a-uuid")
                    .doesNotContain("not-an-object");
        });
        // Valid product IDs are recorded as the audit resource and detail; an
        // unparseable path UUID yields a null resource with "productId=invalid".
        assertThat(failures.stream().filter(row -> product.id().toString().equals(row.get("resource_id"))).count())
                .isEqualTo(2);
        assertThat(failures.stream().filter(row -> row.get("resource_id") == null).count()).isEqualTo(2);
        assertThat(failures.stream().filter(row -> row.get("resource_id") == null)
                .map(row -> (String) row.get("detail")).toList())
                .allSatisfy(detail -> assertThat(detail).contains("productId=invalid"));
        // Nothing reached the engine and no business failure was recorded.
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "success")).isEmpty();
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "failed")).isEmpty();
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "EXPORT", "success")).isEmpty();
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "EXPORT", "failed")).isEmpty();
    }

    private boolean queryOk(MarketActor actor, UUID productId, List<UUID> fields) {
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/query",
                mapOf("fields", fields),
                actor.token());
        return response.getStatusCode() == HttpStatus.OK;
    }

    private boolean exportOk(MarketActor actor, UUID productId, Map<String, Object> body) {
        ResponseEntity<byte[]> response = exportRaw(actor, productId, body);
        return response.getStatusCode() == HttpStatus.OK;
    }

    private ResponseEntity<byte[]> exportRaw(MarketActor actor, UUID productId, Object body) {
        return postForBytes(
                restTemplate,
                "/api/v1/market/products/" + productId + "/export",
                body,
                actor.token());
    }

    private void assertWhitelistRejected(
            PublishedProduct product, MarketActor actor, String key, Object value, String reason) {
        Map<String, Object> body = mapOf(
                "fields", List.of(fieldIds.get("id")),
                "filters", List.of(),
                "sort", List.of());
        body.put(key, value);
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate,
                "/api/v1/market/products/" + product.id() + "/query",
                body,
                actor.token());
        assertThat(response.getStatusCode()).as("query with %s=%s: %s", key, value, response.getBody())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).containsKey("message");
        assertDeliveryAudit(actor.username(), QUERY, "failed", product.id(), reason);
    }

    private void assertExportError(
            MarketActor actor, UUID productId, Object body, HttpStatus status, String error, String reason) {
        ResponseEntity<byte[]> response = exportRaw(actor, productId, body);
        assertThat(response.getStatusCode()).as("export error body: %s",
                response.getBody() == null ? null : new String(response.getBody(), StandardCharsets.UTF_8))
                .isEqualTo(status);
        assertThat(response.getHeaders().getContentType().toString()).contains("application/json");
        String bodyText = new String(response.getBody(), StandardCharsets.UTF_8);
        assertThat(bodyText).contains("\"error\":\"" + error + "\"").doesNotContain("id,customer_name");
        assertDeliveryAudit(actor.username(), EXPORT, "failed", productId, reason);
    }

    private void assertDeliveryAudit(
            String actor, String action, String result, UUID productId, String reason) {
        List<Map<String, Object>> rows = MarketTestSupport.auditRows(jdbcTemplate, actor).stream()
                .filter(row -> action.equals(row.get("action")) && result.equals(row.get("result")))
                .filter(row -> productId.toString().equals(row.get("resource_id")))
                .filter(row -> String.valueOf(row.get("detail")).contains("reason=" + reason))
                .toList();
        assertThat(rows)
                .as("%s %s/%s for %s reason=%s", actor, action, result, productId, reason)
                .isNotEmpty();
        assertThat(rows).allSatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "product");
            assertThat((String) row.get("detail")).doesNotContain("Alice").doesNotContain("13800138000");
        });
    }

    private List<String> columnNames(ResponseEntity<Map<String, Object>> response) {
        return listOf(response.getBody(), "columns").stream()
                .map(entry -> (String) asMap(entry).get("name"))
                .toList();
    }

    private List<Object> columnMasked(ResponseEntity<Map<String, Object>> response) {
        return listOf(response.getBody(), "columns").stream()
                .map(entry -> asMap(entry).get("masked"))
                .toList();
    }

    private void setDatasetEnabled(boolean enabled) {
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId,
                mapOf("enabled", enabled), adminToken);
        assertThat(updated.getStatusCode()).as("set dataset enabled=%s: %s", enabled, updated.getBody())
                .isEqualTo(HttpStatus.OK);
    }
}
