package io.github.datagenplorix.commonbase.analytics.query;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Phase 6A controlled dataset query against real PostgreSQL through the Phase 5
 * QueryService: selected fields/aliases, all whitelisted filter operators,
 * typed parameter binding, sorting, pagination/truncated, empty results, SQL
 * injection resistance, validation, disabled flags, view bases and audit.
 */
class DatasetQueryIntegrationTest extends AnalyticsIntegrationTestBase {

    @Test
    void queriesAliasedFieldsRowsAndNullsThroughQueryService() {
        ResponseEntity<Map<String, Object>> response = query(customersDatasetId, mapOf(
                "fields", List.of(
                        customerFields.get("id"),
                        customerFields.get("customer_name"),
                        customerFields.get("phone"),
                        customerFields.get("note")),
                "sort", List.of(mapOf("fieldId", customerFields.get("id"), "direction", "ASC"))));
        assertThat(response.getStatusCode()).as("query: %s", response.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("page", 1).containsEntry("size", 50)
                .containsEntry("truncated", false);
        List<?> columns = listOf(response.getBody(), "columns");
        assertThat(columns).hasSize(4);
        List<String> names = new ArrayList<>();
        for (Object entry : columns) {
            Map<String, Object> column = asMap(entry);
            names.add((String) column.get("name"));
            assertThat(column).containsEntry("masked", false);
            assertThat(column.get("typeName")).isInstanceOf(String.class);
            assertThat(column.get("jdbcType")).isInstanceOf(Number.class);
        }
        assertThat(names).containsExactly("id", "customer_name", "phone", "note");

        List<?> rows = listOf(response.getBody(), "rows");
        assertThat(rows).hasSize(5);
        List<?> first = (List<?>) rows.get(0);
        assertThat(((Number) first.get(0)).longValue()).isEqualTo(1L);
        assertThat(first.get(1)).isEqualTo("Alice");
        assertThat(first.get(2)).isEqualTo("13800138000");
        assertThat(first.get(3)).isEqualTo("plain");
        List<?> second = (List<?>) rows.get(1);
        assertThat(((Number) second.get(0)).longValue()).isEqualTo(2L);
        assertThat(second.get(3)).isNull();
        List<?> third = (List<?>) rows.get(2);
        assertThat(third.get(1)).isEqualTo("C, \"quoted\"");
        assertThat(third.get(3)).isEqualTo("line1\nline2");
        List<?> fourth = (List<?>) rows.get(3);
        assertThat(fourth.get(2)).isNull();

        // Exactly one QUERY audit for the admin actor, with summary-only detail.
        List<Map<String, Object>> queryAudits = AnalyticsTestSupport.auditRows(
                jdbcTemplate, "test-admin", "QUERY", "success");
        assertThat(queryAudits).hasSize(1);
        Map<String, Object> audit = queryAudits.get(0);
        assertThat(audit)
                .containsEntry("resource_type", "data_source")
                .containsEntry("resource_id", String.valueOf(sourceId));
        assertThat((String) audit.get("detail"))
                .contains("rows=5")
                .contains("columns=4")
                .contains("truncated=false")
                .doesNotContain("Alice")
                .doesNotContain("13800138000");
    }

    @Test
    void filtersSupportEveryWhitelistedOperatorAndTypedBinding() {
        UUID status = customerFields.get("status");
        UUID name = customerFields.get("customer_name");
        UUID phone = customerFields.get("phone");
        UUID balance = customerFields.get("balance");
        UUID id = customerFields.get("id");

        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", status, "operator", "EQ", "value", "active")),
                "sort", List.of(mapOf("fieldId", id, "direction", "ASC"))))))
                .containsExactly(1L, 3L, 4L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", status, "operator", "NE", "value", "active")),
                "sort", List.of(mapOf("fieldId", id, "direction", "ASC"))))))
                .containsExactly(2L, 5L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", balance, "operator", "GT", "value", 100)),
                "sort", List.of(mapOf("fieldId", id, "direction", "ASC"))))))
                .containsExactly(1L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", balance, "operator", "GTE", "value", 100)),
                "sort", List.of(mapOf("fieldId", id, "direction", "ASC"))))))
                .containsExactly(1L, 4L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", balance, "operator", "LT", "value", "12.34")),
                "sort", List.of(mapOf("fieldId", id, "direction", "ASC"))))))
                .containsExactly(3L, 5L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", balance, "operator", "LTE", "value", "12.34")),
                "sort", List.of(mapOf("fieldId", id, "direction", "ASC"))))))
                .containsExactly(2L, 3L, 5L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", name, "operator", "LIKE", "value", "A%"))))))
                .containsExactly(1L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf(
                        "fieldId", status, "operator", "IN", "value", List.of("active", "pending"))),
                "sort", List.of(mapOf("fieldId", id, "direction", "ASC"))))))
                .containsExactly(1L, 3L, 4L, 5L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", phone, "operator", "IS_NULL"))))))
                .containsExactly(4L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", phone, "operator", "IS_NOT_NULL")),
                "sort", List.of(mapOf("fieldId", id, "direction", "ASC"))))))
                .containsExactly(1L, 2L, 3L, 5L);

        // String values are coerced to the governance column type for numeric
        // comparisons; filter-only fields work without being selected.
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", balance, "operator", "GT", "value", "100.5"))))))
                .containsExactly(1L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", id, "operator", "EQ", "value", "1"))))))
                .containsExactly(1L);
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(
                        mapOf("fieldId", status, "operator", "EQ", "value", "active"),
                        mapOf("fieldId", balance, "operator", "GTE", "value", 50)),
                "sort", List.of(mapOf("fieldId", id, "direction", "ASC"))))))
                .containsExactly(1L, 4L);

        // Date binding against the orders dataset (ISO string -> LocalDate).
        assertThat(ids(query(ordersDatasetId, mapOf(
                "fields", List.of(orderFields.get("id")),
                "filters", List.of(mapOf(
                        "fieldId", orderFields.get("order_date"), "operator", "GTE", "value", "2024-02-01")),
                "sort", List.of(mapOf("fieldId", orderFields.get("id"), "direction", "ASC"))))))
                .containsExactly(102L, 103L);
    }

    @Test
    void sortsPaginatesAndReportsTruncated() {
        UUID id = customerFields.get("id");
        UUID balance = customerFields.get("balance");

        ResponseEntity<Map<String, Object>> page1 = query(customersDatasetId, mapOf(
                "fields", List.of(id, balance),
                "sort", List.of(
                        mapOf("fieldId", balance, "direction", "DESC"),
                        mapOf("fieldId", id, "direction", "ASC")),
                "page", 1,
                "size", 2));
        assertThat(page1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page1.getBody()).containsEntry("page", 1).containsEntry("size", 2)
                .containsEntry("truncated", true);
        assertThat(ids(page1)).containsExactly(1L, 4L);
        assertThat(((Number) ((List<?>) listOf(page1.getBody(), "rows").get(0)).get(1)).doubleValue())
                .isEqualTo(12345.67);

        ResponseEntity<Map<String, Object>> page2 = query(customersDatasetId, mapOf(
                "fields", List.of(id, balance),
                "sort", List.of(
                        mapOf("fieldId", balance, "direction", "DESC"),
                        mapOf("fieldId", id, "direction", "ASC")),
                "page", 2,
                "size", 2));
        assertThat(page2.getBody()).containsEntry("page", 2).containsEntry("truncated", true);
        assertThat(ids(page2)).containsExactly(2L, 5L);

        ResponseEntity<Map<String, Object>> page3 = query(customersDatasetId, mapOf(
                "fields", List.of(id, balance),
                "sort", List.of(
                        mapOf("fieldId", balance, "direction", "DESC"),
                        mapOf("fieldId", id, "direction", "ASC")),
                "page", 3,
                "size", 2));
        assertThat(page3.getBody()).containsEntry("page", 3).containsEntry("truncated", false);
        assertThat(ids(page3)).containsExactly(3L);

        ResponseEntity<Map<String, Object>> outOfRange = query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "sort", List.of(mapOf("fieldId", id, "direction", "ASC")),
                "page", 10,
                "size", 2));
        assertThat(outOfRange.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(outOfRange.getBody(), "rows")).isEmpty();
        assertThat(outOfRange.getBody()).containsEntry("truncated", false);

        // Sort-only field is not returned but participates in binding.
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "sort", List.of(mapOf("fieldId", balance, "direction", "DESC"))))))
                .containsExactly(1L, 4L, 2L, 5L, 3L);
    }

    @Test
    void emptyResultAndDefaultPaging() {
        UUID id = customerFields.get("id");
        UUID status = customerFields.get("status");
        ResponseEntity<Map<String, Object>> empty = query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", status, "operator", "EQ", "value", "no-such-status"))));
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(empty.getBody()).containsEntry("page", 1).containsEntry("size", 50)
                .containsEntry("truncated", false);
        assertThat(listOf(empty.getBody(), "rows")).isEmpty();
        assertThat(listOf(empty.getBody(), "columns")).hasSize(1);

        ResponseEntity<Map<String, Object>> defaults = query(customersDatasetId, mapOf(
                "fields", List.of(id)));
        assertThat(defaults.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(defaults.getBody()).containsEntry("page", 1).containsEntry("size", 50);
        assertThat(listOf(defaults.getBody(), "rows")).hasSize(5);
    }

    @Test
    void rejectsInvalidQueryRequests() {
        UUID id = customerFields.get("id");
        UUID status = customerFields.get("status");
        UUID balance = customerFields.get("balance");
        UUID ordersId = orderFields.get("id");

        assertError(query(customersDatasetId, mapOf("filters", List.of())),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf("fields", List.of())),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf("fields", List.of(id, id))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf("fields", List.of(ordersId))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", ordersId, "operator", "EQ", "value", 1)))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", status, "operator", "DROP", "value", "x")))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "sort", List.of(mapOf("fieldId", id, "direction", "SIDEWAYS")))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf("fields", List.of(id), "page", 0)),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf("fields", List.of(id), "size", 201)),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf("fields", List.of(id), "size", 0)),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", status, "operator", "IN", "value", List.of())))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", status, "operator", "IN", "value", "active")))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf(
                        "fieldId", status, "operator", "IN", "value", java.util.Arrays.asList("active", null))))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", status, "operator", "IS_NULL", "value", "active")))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", status, "operator", "EQ")))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf("fieldId", balance, "operator", "GT", "value", "not-a-number")))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf(
                        "fieldId", status, "operator", "LIKE", "value", List.of("active"))))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                mapOf("fields", java.util.Arrays.asList(id, null)), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // No QUERY audit was written for requests rejected before the engine.
        assertThat(AnalyticsTestSupport.auditRows(jdbcTemplate, "test-admin", "QUERY", "success")).isEmpty();
    }

    @Test
    void filterValuesAreBoundParametersAndNeverConcatenated() {
        UUID id = customerFields.get("id");
        UUID status = customerFields.get("status");
        UUID name = customerFields.get("customer_name");

        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf(
                        "fieldId", status, "operator", "EQ", "value", "active' OR '1'='1"))))))
                .isEmpty();
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf(
                        "fieldId", status, "operator", "EQ", "value", "active'; DROP TABLE ana_dataset; --"))))))
                .isEmpty();
        assertThat(ids(query(customersDatasetId, mapOf(
                "fields", List.of(id),
                "filters", List.of(mapOf(
                        "fieldId", name, "operator", "LIKE", "value", "%' OR 1=1 --"))))))
                .isEmpty();
        Map<String, Object> injectionBody = new LinkedHashMap<>();
        injectionBody.put("fields", List.of(id));
        injectionBody.put("filters", List.of(mapOf(
                "fieldId", status, "operator", "IN",
                "value", List.of("active", "x') OR ('1'='1"))));
        injectionBody.put("sort", List.of(mapOf("fieldId", id, "direction", "ASC")));
        assertThat(ids(query(customersDatasetId, injectionBody))).containsExactly(1L, 3L, 4L);
        // The dataset table is intact.
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate, "select count(*) from ana_dataset where id = ?", customersDatasetId))
                .isEqualTo(1L);
    }

    @Test
    void quotesAliasesAndPhysicalIdentifiersPerDialect() {
        UUID fieldId = UUID.randomUUID();
        // Create a dataset whose field alias contains a double quote; the
        // alias must be quoted as an identifier, not injected into SQL.
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", AnalyticsTestSupport.unique("quote_alias"),
                        "name", "Quoted alias",
                        "assetId", customersAssetId,
                        "fields", List.of(mapOf(
                                "name", "weird \"alias\"",
                                "sourceColumnId", customerColumns.get("id")))),
                adminToken);
        assertThat(created.getStatusCode()).as("create quoted alias: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID datasetId = AnalyticsTestSupport.uuidOf(created, "id");
        datasetIds.add(datasetId);
        UUID aliasFieldId = UUID.fromString((String) asMap(listOf(created.getBody(), "fields").get(0)).get("id"));

        ResponseEntity<Map<String, Object>> response = query(datasetId, mapOf(
                "fields", List.of(aliasFieldId),
                "sort", List.of(mapOf("fieldId", aliasFieldId, "direction", "ASC"))));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> column = asMap(listOf(response.getBody(), "columns").get(0));
        assertThat(column).containsEntry("name", "weird \"alias\"");
        assertThat(listOf(response.getBody(), "rows")).hasSize(5);
    }

    @Test
    void queryingAPhysicalViewDatasetWorks() {
        Map<String, UUID> viewFields = new LinkedHashMap<>();
        UUID viewDatasetId = createDataset(
                "contacts_view_ds",
                "Contacts view dataset",
                contactsViewAssetId,
                List.of(
                        field("id", viewColumns.get("id")),
                        field("name", viewColumns.get("name")),
                        field("email", viewColumns.get("email"))),
                viewFields);
        ResponseEntity<Map<String, Object>> response = query(viewDatasetId, mapOf(
                "fields", List.of(viewFields.get("email"), viewFields.get("id")),
                "sort", List.of(mapOf("fieldId", viewFields.get("id"), "direction", "ASC"))));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<String> names = listOf(response.getBody(), "columns").stream()
                .map(entry -> (String) asMap(entry).get("name"))
                .toList();
        assertThat(names).containsExactly("email", "id");
        assertThat(listOf(response.getBody(), "rows")).hasSize(5);
    }

    @Test
    void disabledDatasetAssetSourceAndInactiveColumnBlockQueries() {
        UUID id = customerFields.get("id");
        UUID phone = customerFields.get("phone");
        Map<String, Object> queryBody = mapOf("fields", List.of(id));

        // Disabled dataset (detail still readable).
        assertThat(put(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("enabled", false), adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> disabledDataset = query(customersDatasetId, queryBody);
        assertError(disabledDataset, HttpStatus.CONFLICT, "conflict");
        assertThat((String) disabledDataset.getBody().get("message")).contains("dataset is disabled");
        assertThat(get(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        put(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("enabled", true), adminToken);

        // Disabled asset.
        jdbcTemplate.update("update gov_asset set enabled = false where id = ?", customersAssetId);
        ResponseEntity<Map<String, Object>> disabledAsset = query(customersDatasetId, queryBody);
        assertError(disabledAsset, HttpStatus.CONFLICT, "conflict");
        assertThat((String) disabledAsset.getBody().get("message")).contains("asset is disabled");
        jdbcTemplate.update("update gov_asset set enabled = true where id = ?", customersAssetId);

        // Inactive asset (for example after a metadata sync no longer sees it).
        jdbcTemplate.update("update gov_asset set active = false where id = ?", customersAssetId);
        ResponseEntity<Map<String, Object>> inactiveAsset = query(customersDatasetId, queryBody);
        assertError(inactiveAsset, HttpStatus.CONFLICT, "conflict");
        assertThat((String) inactiveAsset.getBody().get("message")).contains("asset is inactive");
        jdbcTemplate.update("update gov_asset set active = true where id = ?", customersAssetId);

        // Disabled data source.
        jdbcTemplate.update("update gov_data_source set enabled = false where id = ?", sourceId);
        ResponseEntity<Map<String, Object>> disabledSource = query(customersDatasetId, queryBody);
        assertError(disabledSource, HttpStatus.CONFLICT, "conflict");
        assertThat((String) disabledSource.getBody().get("message")).contains("data source is disabled");
        jdbcTemplate.update("update gov_data_source set enabled = true where id = ?", sourceId);

        // Inactive governance column: queries using it are rejected with 409;
        // unrelated fields remain queryable.
        jdbcTemplate.update("update gov_column set active = false where id = ?", customerColumns.get("phone"));
        ResponseEntity<Map<String, Object>> inactiveColumn = query(customersDatasetId, mapOf(
                "fields", List.of(id, phone)));
        assertError(inactiveColumn, HttpStatus.CONFLICT, "conflict");
        assertThat((String) inactiveColumn.getBody().get("message")).contains("inactive or missing");
        assertThat(ids(query(customersDatasetId, queryBody))).hasSize(5);
        jdbcTemplate.update("update gov_column set active = true where id = ?", customerColumns.get("phone"));

        // Everything works again after re-enabling.
        assertThat(ids(query(customersDatasetId, queryBody))).hasSize(5);
    }

    private ResponseEntity<Map<String, Object>> query(UUID datasetId, Map<String, Object> body) {
        return post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                body,
                adminToken);
    }

    private List<Long> ids(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).as("query: %s", response.getBody()).isEqualTo(HttpStatus.OK);
        List<Long> ids = new ArrayList<>();
        for (Object row : listOf(response.getBody(), "rows")) {
            List<?> values = (List<?>) row;
            ids.add(((Number) values.get(0)).longValue());
        }
        return ids;
    }
}
