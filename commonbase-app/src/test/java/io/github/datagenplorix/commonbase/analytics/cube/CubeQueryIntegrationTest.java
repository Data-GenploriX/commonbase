package io.github.datagenplorix.commonbase.analytics.cube;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.auditRows;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;

/**
 * Phase 6B cube queries against real PostgreSQL through the Phase 5
 * QueryService: dimension GROUP BY plus all whitelisted aggregations
 * (SUM/COUNT/AVG/MIN/MAX), measures-only/dimensions-only selections, request
 * order, filters on dataset fields with typed binding and injection
 * resistance, deterministic pagination/truncated, disabled gates, validation
 * of cross-cube/unknown/duplicate selections and QueryService audit.
 */
class CubeQueryIntegrationTest extends Analytics6BIntegrationTestBase {

    @Test
    void groupsByDimensionsAndAggregatesEveryFunction() {
        CubeFixture cube = ordersCube();
        UUID customerDimension = cube.dimensions().get("customer_id_dim");
        UUID sum = cube.measures().get("sum_amount");
        UUID count = cube.measures().get("count_orders");
        UUID avg = cube.measures().get("avg_amount");
        UUID min = cube.measures().get("min_amount");
        UUID max = cube.measures().get("max_amount");
        UUID countComments = cube.measures().get("count_comments");

        ResponseEntity<Map<String, Object>> grouped = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum, count, avg, min, max, countComments),
                "page", 1,
                "size", 50));
        assertThat(grouped.getStatusCode()).as("grouped query: %s", grouped.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(grouped.getBody())
                .containsEntry("page", 1)
                .containsEntry("size", 50)
                .containsEntry("truncated", false);
        assertThat(columnNames(grouped)).containsExactly(
                "customer_id_dim", "sum_amount", "count_orders", "avg_amount",
                "min_amount", "max_amount", "count_comments");
        for (Object entry : listOf(grouped.getBody(), "columns")) {
            Map<String, Object> column = asMap(entry);
            assertThat(column).containsEntry("masked", false);
            assertThat(column.get("typeName")).isInstanceOf(String.class);
            assertThat(column.get("jdbcType")).isInstanceOf(Number.class);
        }
        List<List<?>> rows = rows(grouped);
        assertThat(rows).hasSize(2);
        List<?> first = rows.get(0);
        assertThat(((Number) first.get(0)).longValue()).isEqualTo(1L);
        assertThat(((Number) first.get(1)).doubleValue()).isEqualTo(120.5);
        assertThat(((Number) first.get(2)).longValue()).isEqualTo(2L);
        assertThat(((Number) first.get(3)).doubleValue()).isEqualTo(60.25);
        assertThat(((Number) first.get(4)).doubleValue()).isEqualTo(50.0);
        assertThat(((Number) first.get(5)).doubleValue()).isEqualTo(70.5);
        assertThat(((Number) first.get(6)).longValue()).isEqualTo(2L);
        List<?> second = rows.get(1);
        assertThat(((Number) second.get(0)).longValue()).isEqualTo(2L);
        assertThat(((Number) second.get(1)).doubleValue()).isEqualTo(20.0);
        assertThat(((Number) second.get(2)).longValue()).isEqualTo(1L);
        assertThat(((Number) second.get(3)).doubleValue()).isEqualTo(20.0);
        assertThat(((Number) second.get(4)).doubleValue()).isEqualTo(20.0);
        assertThat(((Number) second.get(5)).doubleValue()).isEqualTo(20.0);
        // COUNT(comment) ignores the NULL comment of order 103.
        assertThat(((Number) second.get(6)).longValue()).isZero();

        // Measures-only selection: no GROUP BY, one aggregate row.
        ResponseEntity<Map<String, Object>> totals = query(cube.id(), mapOf(
                "measures", List.of(sum, count)));
        assertThat(totals.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(columnNames(totals)).containsExactly("sum_amount", "count_orders");
        List<List<?>> totalRows = rows(totals);
        assertThat(totalRows).hasSize(1);
        assertThat(((Number) totalRows.get(0).get(0)).doubleValue()).isEqualTo(140.5);
        assertThat(((Number) totalRows.get(0).get(1)).longValue()).isEqualTo(3L);
        assertThat(totals.getBody()).containsEntry("page", 1).containsEntry("size", 50)
                .containsEntry("truncated", false);

        // Dimensions-only selection: grouped rows without aggregates.
        ResponseEntity<Map<String, Object>> dimensionOnly = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension, cube.dimensions().get("order_date_dim"))));
        assertThat(dimensionOnly.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(columnNames(dimensionOnly)).containsExactly("customer_id_dim", "order_date_dim");
        List<List<?>> dimensionRows = rows(dimensionOnly);
        assertThat(dimensionRows).hasSize(3);
        assertThat(dimensionRows.stream().map(row -> ((Number) row.get(0)).longValue()).toList())
                .containsExactly(1L, 1L, 2L);
        assertThat(dimensionRows).allSatisfy(row -> assertThat(row.get(1)).isNotNull());

        // Selection order drives column order and the deterministic ORDER BY.
        ResponseEntity<Map<String, Object>> reordered = query(cube.id(), mapOf(
                "dimensions", List.of(cube.dimensions().get("order_date_dim"), customerDimension),
                "measures", List.of(sum)));
        assertThat(reordered.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(columnNames(reordered)).containsExactly(
                "order_date_dim", "customer_id_dim", "sum_amount");
        List<List<?>> reorderedRows = rows(reordered);
        assertThat(reorderedRows).hasSize(3);
        assertThat(((Number) reorderedRows.get(0).get(1)).longValue()).isEqualTo(1L);
        assertThat(((Number) reorderedRows.get(0).get(2)).doubleValue()).isEqualTo(50.0);
        assertThat(((Number) reorderedRows.get(2).get(1)).longValue()).isEqualTo(2L);
        assertThat(((Number) reorderedRows.get(2).get(2)).doubleValue()).isEqualTo(20.0);
    }

    @Test
    void quotesAliasIdentifiersAndRejectsStoredInvalidAggregation() {
        CubeFixture cube = createCube(
                "cube_alias",
                "Alias cube",
                ordersDatasetId,
                List.of(dimension("weird \"dim\"", orderFields.get("customer_id"))),
                List.of(measure("sum \"amt\"", orderFields.get("amount"), "SUM")));
        UUID dimensionId = cube.dimensions().get("weird \"dim\"");
        UUID measureId = cube.measures().get("sum \"amt\"");
        Map<String, Object> body = mapOf(
                "dimensions", List.of(dimensionId), "measures", List.of(measureId));

        ResponseEntity<Map<String, Object>> quoted = query(cube.id(), body);
        assertThat(quoted.getStatusCode()).as("quoted query: %s", quoted.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(columnNames(quoted)).containsExactly("weird \"dim\"", "sum \"amt\"");
        assertThat(rows(quoted)).hasSize(2);

        // A stored aggregation outside the whitelist fails explicitly with 400
        // instead of being concatenated into SQL.
        jdbcTemplate.update(
                "update ana_cube_measure set aggregation = 'MEDIAN' where id = ?", measureId);
        ResponseEntity<Map<String, Object>> invalid = query(cube.id(), body);
        assertError(invalid, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) invalid.getBody().get("message")).contains("unsupported aggregation");

        // Aggregation values are parsed case-insensitively from storage.
        jdbcTemplate.update("update ana_cube_measure set aggregation = 'sum' where id = ?", measureId);
        ResponseEntity<Map<String, Object>> lowerCase = query(cube.id(), body);
        assertThat(lowerCase.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rows(lowerCase)).hasSize(2);
    }

    @Test
    void filtersUseDatasetFieldsWithTypedParametersAndInjectionResistance() {
        CubeFixture cube = ordersCube();
        UUID customerDimension = cube.dimensions().get("customer_id_dim");
        UUID sum = cube.measures().get("sum_amount");
        UUID count = cube.measures().get("count_orders");

        // Date filter on a dataset field that is not selected (and not a cube
        // dimension for this query).
        ResponseEntity<Map<String, Object>> byDate = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum),
                "filters", List.of(mapOf(
                        "fieldId", orderFields.get("order_date"),
                        "operator", "GTE",
                        "value", "2024-02-01"))));
        assertThat(byDate.getStatusCode()).as("date filter: %s", byDate.getBody())
                .isEqualTo(HttpStatus.OK);
        List<List<?>> dateRows = rows(byDate);
        assertThat(dateRows).hasSize(2);
        assertThat(((Number) dateRows.get(0).get(0)).longValue()).isEqualTo(1L);
        assertThat(((Number) dateRows.get(0).get(1)).doubleValue()).isEqualTo(70.5);
        assertThat(((Number) dateRows.get(1).get(0)).longValue()).isEqualTo(2L);
        assertThat(((Number) dateRows.get(1).get(1)).doubleValue()).isEqualTo(20.0);

        // Numeric filter on a non-selected field; the filter-only field is not
        // returned as a column.
        ResponseEntity<Map<String, Object>> byAmount = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum, count),
                "filters", List.of(mapOf(
                        "fieldId", orderFields.get("amount"), "operator", "GT", "value", 25))));
        assertThat(byAmount.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(columnNames(byAmount)).containsExactly(
                "customer_id_dim", "sum_amount", "count_orders");
        List<List<?>> amountRows = rows(byAmount);
        assertThat(amountRows).hasSize(1);
        assertThat(((Number) amountRows.get(0).get(1)).doubleValue()).isEqualTo(120.5);
        assertThat(((Number) amountRows.get(0).get(2)).longValue()).isEqualTo(2L);

        // IS_NULL / IN / LIKE operators on the cube's dataset fields.
        ResponseEntity<Map<String, Object>> nullComment = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum),
                "filters", List.of(mapOf(
                        "fieldId", orderFields.get("comment"), "operator", "IS_NULL"))));
        List<List<?>> nullRows = rows(nullComment);
        assertThat(nullRows).hasSize(1);
        assertThat(((Number) nullRows.get(0).get(0)).longValue()).isEqualTo(2L);

        ResponseEntity<Map<String, Object>> inAndLike = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum, count),
                "filters", List.of(
                        mapOf("fieldId", orderFields.get("customer_id"), "operator", "IN",
                                "value", List.of(1, 2)),
                        mapOf("fieldId", orderFields.get("comment"), "operator", "LIKE",
                                "value", "f%"))));
        List<List<?>> filteredRows = rows(inAndLike);
        assertThat(filteredRows).hasSize(1);
        assertThat(((Number) filteredRows.get(0).get(0)).longValue()).isEqualTo(1L);
        assertThat(((Number) filteredRows.get(0).get(1)).doubleValue()).isEqualTo(50.0);
        assertThat(((Number) filteredRows.get(0).get(2)).longValue()).isEqualTo(1L);

        // Filters must reference a field of the cube's dataset.
        ResponseEntity<Map<String, Object>> foreignField = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum),
                "filters", List.of(mapOf(
                        "fieldId", customerFields.get("id"), "operator", "EQ", "value", 1))));
        assertError(foreignField, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) foreignField.getBody().get("message"))
                .contains("does not belong to dataset");
        assertError(query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum),
                "filters", List.of(mapOf(
                        "fieldId", orderFields.get("comment"), "operator", "DROP", "value", "x")))),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Filter values are bound parameters, never concatenated into SQL.
        assertThat(rows(query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum),
                "filters", List.of(mapOf(
                        "fieldId", orderFields.get("comment"),
                        "operator", "EQ",
                        "value", "x' OR '1'='1")))))).isEmpty();
        assertThat(rows(query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum),
                "filters", List.of(mapOf(
                        "fieldId", orderFields.get("comment"),
                        "operator", "EQ",
                        "value", "first'; DROP TABLE ana_cube; --")))))).isEmpty();
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate, "select count(*) from ana_cube where id = ?", cube.id())).isEqualTo(1L);
    }

    @Test
    void paginatesDeterministicallyAndReportsTruncated() {
        CubeFixture cube = ordersCube();
        UUID customerDimension = cube.dimensions().get("customer_id_dim");
        UUID sum = cube.measures().get("sum_amount");

        ResponseEntity<Map<String, Object>> page1 = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum),
                "page", 1,
                "size", 1));
        assertThat(page1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page1.getBody()).containsEntry("page", 1).containsEntry("size", 1)
                .containsEntry("truncated", true);
        List<List<?>> page1Rows = rows(page1);
        assertThat(page1Rows).hasSize(1);
        assertThat(((Number) page1Rows.get(0).get(0)).longValue()).isEqualTo(1L);

        ResponseEntity<Map<String, Object>> page2 = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum),
                "page", 2,
                "size", 1));
        assertThat(page2.getBody()).containsEntry("page", 2).containsEntry("truncated", false);
        List<List<?>> page2Rows = rows(page2);
        assertThat(page2Rows).hasSize(1);
        assertThat(((Number) page2Rows.get(0).get(0)).longValue()).isEqualTo(2L);

        ResponseEntity<Map<String, Object>> page3 = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum),
                "page", 3,
                "size", 1));
        assertThat(page3.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page3.getBody()).containsEntry("truncated", false);
        assertThat(rows(page3)).isEmpty();

        ResponseEntity<Map<String, Object>> defaults = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum)));
        assertThat(defaults.getBody()).containsEntry("page", 1).containsEntry("size", 50)
                .containsEntry("truncated", false);
        assertThat(rows(defaults)).hasSize(2);

        ResponseEntity<Map<String, Object>> largest = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum),
                "page", 1,
                "size", 200));
        assertThat(largest.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension), "page", 0)),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension), "size", 201)),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension), "size", 0)),
                HttpStatus.BAD_REQUEST, "bad_request");
    }

    @Test
    void rejectsInvalidSelectionsAndDisabledGates() {
        CubeFixture cube = ordersCube();
        UUID customerDimension = cube.dimensions().get("customer_id_dim");
        UUID sum = cube.measures().get("sum_amount");

        assertError(query(cube.id(), mapOf()), HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(cube.id(), mapOf(
                "dimensions", List.of(), "measures", List.of())),
                HttpStatus.BAD_REQUEST, "bad_request");
        // Dataset field ids are not cube dimension ids.
        assertError(query(cube.id(), mapOf(
                "dimensions", List.of(orderFields.get("customer_id")), "measures", List.of())),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(cube.id(), mapOf(
                "dimensions", List.of(UUID.randomUUID()))), HttpStatus.BAD_REQUEST, "bad_request");
        // Dimension/measure ids are not interchangeable.
        assertError(query(cube.id(), mapOf(
                "dimensions", List.of(sum))), HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(cube.id(), mapOf(
                "measures", List.of(customerDimension))), HttpStatus.BAD_REQUEST, "bad_request");
        // Duplicate selections.
        assertError(query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension, customerDimension))),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(query(cube.id(), mapOf(
                "measures", List.of(sum, sum))), HttpStatus.BAD_REQUEST, "bad_request");

        // A dimension of another cube is rejected.
        CubeFixture other = createCube(
                "cube_other",
                "Other cube",
                customersDatasetId,
                List.of(dimension("status_dim", customerFields.get("status"))),
                List.of());
        ResponseEntity<Map<String, Object>> crossCube = query(cube.id(), mapOf(
                "dimensions", List.of(other.dimensions().get("status_dim"))));
        assertError(crossCube, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) crossCube.getBody().get("message"))
                .contains("does not belong to cube");
        assertError(query(UUID.randomUUID(), mapOf(
                "dimensions", List.of(customerDimension))), HttpStatus.NOT_FOUND, "not_found");

        // Disabled cube, dataset and data source gates reject before the engine.
        assertThat(put(restTemplate, "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("enabled", false), adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> disabledCube = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension), "measures", List.of(sum)));
        assertError(disabledCube, HttpStatus.CONFLICT, "conflict");
        assertThat((String) disabledCube.getBody().get("message")).contains("cube is disabled");
        put(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), mapOf("enabled", true), adminToken);

        put(restTemplate, "/api/v1/analytics/datasets/" + ordersDatasetId,
                mapOf("enabled", false), adminToken);
        ResponseEntity<Map<String, Object>> disabledDataset = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension), "measures", List.of(sum)));
        assertError(disabledDataset, HttpStatus.CONFLICT, "conflict");
        assertThat((String) disabledDataset.getBody().get("message")).contains("dataset is disabled");
        put(restTemplate, "/api/v1/analytics/datasets/" + ordersDatasetId,
                mapOf("enabled", true), adminToken);

        jdbcTemplate.update("update gov_data_source set enabled = false where id = ?", sourceId);
        ResponseEntity<Map<String, Object>> disabledSource = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension), "measures", List.of(sum)));
        assertError(disabledSource, HttpStatus.CONFLICT, "conflict");
        assertThat((String) disabledSource.getBody().get("message"))
                .contains("data source is disabled");
        jdbcTemplate.update("update gov_data_source set enabled = true where id = ?", sourceId);

        // A field whose governance column became inactive is rejected with 409.
        jdbcTemplate.update(
                "update gov_column set active = false where id = ?", orderColumns.get("customer_id"));
        ResponseEntity<Map<String, Object>> inactiveColumn = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension), "measures", List.of()));
        assertError(inactiveColumn, HttpStatus.CONFLICT, "conflict");
        assertThat((String) inactiveColumn.getBody().get("message"))
                .contains("inactive or missing governance column");
        jdbcTemplate.update(
                "update gov_column set active = true where id = ?", orderColumns.get("customer_id"));

        // Nothing reached the engine, so no QUERY audit was written; the cube
        // and its dataset are queryable again.
        assertThat(auditRows(jdbcTemplate, "test-admin", "QUERY", "success")).isEmpty();
        ResponseEntity<Map<String, Object>> working = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension), "measures", List.of(sum)));
        assertThat(working.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void executedQueryIsAuditedByEngineWithSummaryOnly() {
        CubeFixture cube = ordersCube();
        UUID customerDimension = cube.dimensions().get("customer_id_dim");
        UUID sum = cube.measures().get("sum_amount");
        UUID count = cube.measures().get("count_orders");

        ResponseEntity<Map<String, Object>> response = query(cube.id(), mapOf(
                "dimensions", List.of(customerDimension),
                "measures", List.of(sum, count),
                "page", 1,
                "size", 50));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rows(response)).hasSize(2);

        List<Map<String, Object>> audits = auditRows(jdbcTemplate, "test-admin", "QUERY", "success");
        assertThat(audits).hasSize(1);
        Map<String, Object> audit = audits.get(0);
        assertThat(audit)
                .containsEntry("resource_type", "data_source")
                .containsEntry("resource_id", String.valueOf(sourceId));
        String detail = (String) audit.get("detail");
        assertThat(detail)
                .contains("sourceId=" + sourceId)
                .contains("columns=3")
                .contains("maskedColumns=0")
                .contains("rows=2")
                .contains("truncated=false")
                .doesNotContain("120.5")
                .doesNotContain("customer_id_dim")
                .doesNotContain("sum_amount");
    }

    private CubeFixture ordersCube() {
        return createCube(
                "cube_query_orders",
                "Orders cube",
                ordersDatasetId,
                List.of(
                        dimension("customer_id_dim", orderFields.get("customer_id")),
                        dimension("order_date_dim", orderFields.get("order_date"))),
                List.of(
                        measure("sum_amount", orderFields.get("amount"), "SUM"),
                        measure("count_orders", orderFields.get("id"), "COUNT"),
                        measure("avg_amount", orderFields.get("amount"), "AVG"),
                        measure("min_amount", orderFields.get("amount"), "MIN"),
                        measure("max_amount", orderFields.get("amount"), "MAX"),
                        measure("count_comments", orderFields.get("comment"), "COUNT")));
    }

    private ResponseEntity<Map<String, Object>> query(UUID cubeId, Map<String, Object> body) {
        return post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cubeId + "/query",
                body,
                adminToken);
    }

    private List<String> columnNames(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).as("query: %s", response.getBody())
                .isEqualTo(HttpStatus.OK);
        List<String> names = new ArrayList<>();
        for (Object entry : listOf(response.getBody(), "columns")) {
            names.add((String) asMap(entry).get("name"));
        }
        return names;
    }

    private List<List<?>> rows(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).as("query: %s", response.getBody())
                .isEqualTo(HttpStatus.OK);
        List<List<?>> rows = new ArrayList<>();
        for (Object entry : listOf(response.getBody(), "rows")) {
            rows.add((List<?>) entry);
        }
        return rows;
    }
}
