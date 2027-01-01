package io.github.datagenplorix.commonbase.analytics.cube;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.auditRows;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.delete;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.singleAudit;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;

/**
 * Phase 6B cube CRUD: list/detail shape, dimension/measure validation (field
 * membership, unique names, whitelisted aggregations, at least one entry,
 * measures-only cubes), stable ids and update semantics, delete, audit and
 * method authorities.
 */
class CubeApiIntegrationTest extends Analytics6BIntegrationTestBase {

    @Test
    void createsListsAndGetsCubeWithStableIds() {
        CubeFixture cube = createCube(
                "cube_api",
                "Customer cube",
                customersDatasetId,
                List.of(
                        dimension("status_dim", customerFields.get("status")),
                        dimension("customer", customerFields.get("customer_name"))),
                List.of(
                        measure("balance_total", customerFields.get("balance"), "SUM"),
                        measure("customer_count", customerFields.get("id"), "COUNT")));

        ResponseEntity<Map<String, Object>> detail =
                get(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody())
                .containsEntry("id", cube.id().toString())
                .containsEntry("code", cube.code())
                .containsEntry("name", "Customer cube")
                .containsEntry("description", "Phase 6B test cube")
                .containsEntry("datasetId", customersDatasetId.toString())
                .containsEntry("datasetName", "Customers")
                .containsEntry("enabled", true)
                .containsEntry("dimensionCount", 2)
                .containsEntry("measureCount", 2);
        assertThat(detail.getBody().get("createdAt")).isNotNull();
        assertThat(detail.getBody().get("updatedAt")).isNotNull();

        List<?> dimensions = listOf(detail.getBody(), "dimensions");
        assertThat(dimensions).hasSize(2);
        Map<String, Object> statusDimension = asMap(dimensions.get(0));
        assertThat(statusDimension)
                .containsEntry("id", cube.dimensions().get("status_dim").toString())
                .containsEntry("name", "status_dim")
                .containsEntry("fieldId", customerFields.get("status").toString())
                .containsEntry("fieldName", "status")
                .containsEntry("ordinalPosition", 1);
        assertThat(statusDimension.get("description")).isNull();
        Map<String, Object> customerDimension = asMap(dimensions.get(1));
        assertThat(customerDimension)
                .containsEntry("id", cube.dimensions().get("customer").toString())
                .containsEntry("name", "customer")
                .containsEntry("fieldId", customerFields.get("customer_name").toString())
                .containsEntry("fieldName", "customer_name")
                .containsEntry("ordinalPosition", 2);

        List<?> measures = listOf(detail.getBody(), "measures");
        assertThat(measures).hasSize(2);
        Map<String, Object> balanceMeasure = asMap(measures.get(0));
        assertThat(balanceMeasure)
                .containsEntry("id", cube.measures().get("balance_total").toString())
                .containsEntry("name", "balance_total")
                .containsEntry("fieldId", customerFields.get("balance").toString())
                .containsEntry("fieldName", "balance")
                .containsEntry("aggregation", "SUM")
                .containsEntry("ordinalPosition", 1);
        Map<String, Object> countMeasure = asMap(measures.get(1));
        assertThat(countMeasure)
                .containsEntry("name", "customer_count")
                .containsEntry("aggregation", "COUNT")
                .containsEntry("ordinalPosition", 2);

        ResponseEntity<Map<String, Object>> list = get(
                restTemplate,
                "/api/v1/analytics/cubes?keyword=" + cube.code() + "&enabled=true&page=1&size=20",
                adminToken);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(AnalyticsTestSupport.total(list)).isEqualTo(1);
        Map<String, Object> item = AnalyticsTestSupport.items(list).get(0);
        assertThat(item)
                .containsEntry("id", cube.id().toString())
                .containsEntry("code", cube.code())
                .containsEntry("datasetName", "Customers")
                .containsEntry("enabled", true)
                .containsEntry("dimensionCount", 2)
                .containsEntry("measureCount", 2);

        ResponseEntity<Map<String, Object>> filtered = get(
                restTemplate,
                "/api/v1/analytics/cubes?keyword=" + cube.code() + "&enabled=false",
                adminToken);
        assertThat(AnalyticsTestSupport.total(filtered)).isZero();
        ResponseEntity<Map<String, Object>> pageTwo = get(
                restTemplate,
                "/api/v1/analytics/cubes?keyword=" + cube.code() + "&page=2&size=1",
                adminToken);
        assertThat(AnalyticsTestSupport.total(pageTwo)).isEqualTo(1);
        assertThat(AnalyticsTestSupport.items(pageTwo)).isEmpty();
        assertThat(pageTwo.getBody()).containsEntry("page", 2).containsEntry("size", 1);

        assertError(get(restTemplate, "/api/v1/analytics/cubes?page=0", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/analytics/cubes?size=201", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/analytics/cubes/" + UUID.randomUUID(), adminToken),
                HttpStatus.NOT_FOUND, "not_found");

        Map<String, Object> audit = singleAudit(jdbcTemplate, "test-admin", "ANA_CUBE_CREATE", "success");
        assertThat(audit)
                .containsEntry("resource_type", "cube")
                .containsEntry("resource_id", cube.id().toString());
        assertThat((String) audit.get("detail"))
                .contains("code=" + cube.code())
                .contains("datasetId=" + customersDatasetId)
                .contains("enabled=true")
                .contains("dimensionCount=2")
                .contains("measureCount=2");
        assertThat(count("select count(*) from ana_cube where code = ?", cube.code())).isEqualTo(1L);
    }

    @Test
    void allowsMeasuresOnlyCube() {
        CubeFixture cube = createCube(
                "cube_measures_only",
                "Measures only",
                customersDatasetId,
                List.of(),
                List.of(
                        measure("balance_total", customerFields.get("balance"), "SUM"),
                        measure("customer_count", customerFields.get("id"), "COUNT")));
        ResponseEntity<Map<String, Object>> detail =
                get(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody())
                .containsEntry("dimensionCount", 0)
                .containsEntry("measureCount", 2);
        assertThat(listOf(detail.getBody(), "dimensions")).isEmpty();
        assertThat(listOf(detail.getBody(), "measures")).hasSize(2);
    }

    @Test
    void rejectsInvalidCubeDefinitions() {
        UUID fieldId = customerFields.get("id");
        UUID statusFieldId = customerFields.get("status");

        // Unknown dataset.
        assertError(postCube(unique("bad"), "X", UUID.randomUUID(),
                List.of(dimension("d", fieldId)), List.of()), HttpStatus.BAD_REQUEST, "bad_request");
        // Invalid code / missing name.
        assertError(postCube(" bad code!", "X", customersDatasetId,
                List.of(dimension("d", fieldId)), List.of()), HttpStatus.BAD_REQUEST, "bad_request");
        assertError(postCube(unique("bad"), null, customersDatasetId,
                List.of(dimension("d", fieldId)), List.of()), HttpStatus.BAD_REQUEST, "bad_request");
        // Empty selection (explicit empty lists and omitted arrays).
        assertError(postCube(unique("bad"), "Name", customersDatasetId,
                List.of(), List.of()), HttpStatus.BAD_REQUEST, "bad_request");
        ResponseEntity<Map<String, Object>> omitted = postCube(
                unique("bad"), "Name", customersDatasetId, null, null);
        assertError(omitted, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) omitted.getBody().get("message")).contains("at least one dimension or measure");

        // Field from another dataset / unknown field.
        ResponseEntity<Map<String, Object>> foreignField = postCube(
                unique("bad"), "Name", customersDatasetId,
                List.of(dimension("d", orderFields.get("id"))), List.of());
        assertError(foreignField, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) foreignField.getBody().get("message"))
                .contains("does not belong to dataset");
        assertError(postCube(unique("bad"), "Name", customersDatasetId,
                List.of(dimension("d", UUID.randomUUID())), List.of()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(postCube(unique("bad"), "Name", customersDatasetId, List.of(),
                List.of(measure("m", orderFields.get("amount"), "SUM"))),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Aggregation validation.
        ResponseEntity<Map<String, Object>> badAggregation = postCube(
                unique("bad"), "Name", customersDatasetId, List.of(),
                List.of(measure("m", customerFields.get("balance"), "MEDIAN")));
        assertError(badAggregation, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) badAggregation.getBody().get("message"))
                .contains("unsupported aggregation");
        assertError(postCube(unique("bad"), "Name", customersDatasetId, List.of(),
                List.of(mapOf("name", "m", "fieldId", customerFields.get("balance")))),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Missing name/fieldId and ids on create.
        assertError(postCube(unique("bad"), "Name", customersDatasetId,
                List.of(mapOf("fieldId", fieldId)), List.of()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(postCube(unique("bad"), "Name", customersDatasetId,
                List.of(mapOf("name", "d")), List.of()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(postCube(unique("bad"), "Name", customersDatasetId,
                List.of(mapOf("id", UUID.randomUUID(), "name", "d", "fieldId", fieldId)), List.of()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(postCube(unique("bad"), "Name", customersDatasetId, List.of(),
                List.of(mapOf("id", UUID.randomUUID(), "name", "m", "fieldId", fieldId,
                        "aggregation", "SUM"))),
                HttpStatus.BAD_REQUEST, "bad_request");
        // Dimension/measure names become SQL result column aliases and are
        // bounded to 63 UTF-8 bytes (PostgreSQL identifier limit).
        assertError(postCube(unique("bad"), "Name", customersDatasetId,
                List.of(dimension("x".repeat(64), fieldId)), List.of()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(postCube(unique("bad"), "Name", customersDatasetId, List.of(),
                List.of(measure("m".repeat(64), fieldId, "SUM"))),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Duplicate names: within dimensions, across dimensions/measures and
        // case-insensitive.
        assertError(postCube(unique("bad"), "Name", customersDatasetId,
                List.of(dimension("dup", fieldId), dimension("dup", statusFieldId)), List.of()),
                HttpStatus.CONFLICT, "conflict");
        ResponseEntity<Map<String, Object>> crossDuplicate = postCube(
                unique("bad"), "Name", customersDatasetId,
                List.of(dimension("balance_sum", customerFields.get("balance"))),
                List.of(measure("balance_sum", customerFields.get("balance"), "SUM")));
        assertError(crossDuplicate, HttpStatus.CONFLICT, "conflict");
        assertThat((String) crossDuplicate.getBody().get("message"))
                .contains("duplicate dimension or measure name");
        assertError(postCube(unique("bad"), "Name", customersDatasetId,
                List.of(dimension("Name", fieldId), dimension("name", statusFieldId)), List.of()),
                HttpStatus.CONFLICT, "conflict");

        assertThat(count("select count(*) from ana_cube where dataset_id = ?", customersDatasetId))
                .isZero();
        assertThat(auditRows(jdbcTemplate, "test-admin", "ANA_CUBE_CREATE", "success")).isEmpty();

        // Duplicate cube code.
        CubeFixture existing = createCube(
                "cube_dup",
                "Existing cube",
                customersDatasetId,
                List.of(dimension("status_dim", statusFieldId)),
                List.of());
        ResponseEntity<Map<String, Object>> duplicateCode = postCube(
                existing.code(), "Copy", customersDatasetId,
                List.of(dimension("d", fieldId)), List.of());
        assertError(duplicateCode, HttpStatus.CONFLICT, "conflict");
        assertThat((String) duplicateCode.getBody().get("message")).contains("already exists");
        assertThat(count("select count(*) from ana_cube where dataset_id = ?", customersDatasetId))
                .isEqualTo(1L);
        assertThat(auditRows(jdbcTemplate, "test-admin", "ANA_CUBE_CREATE", "success")).hasSize(1);
    }

    @Test
    void updatesCubePreservingIdsAndManagingChildren() {
        CubeFixture cube = createCube(
                "cube_update",
                "Cube to update",
                customersDatasetId,
                List.of(
                        dimension("status_dim", customerFields.get("status")),
                        dimension("name_dim", customerFields.get("customer_name"))),
                List.of(
                        measure("balance_total", customerFields.get("balance"), "SUM"),
                        measure("customer_count", customerFields.get("id"), "COUNT")));
        UUID statusDimensionId = cube.dimensions().get("status_dim");
        UUID nameDimensionId = cube.dimensions().get("name_dim");
        UUID balanceMeasureId = cube.measures().get("balance_total");
        UUID countMeasureId = cube.measures().get("customer_count");

        Map<String, Object> first = new LinkedHashMap<>();
        first.put("name", "Cube renamed");
        first.put("description", "Updated description");
        first.put("enabled", false);
        first.put("code", "ignored-code");
        first.put("datasetId", ordersDatasetId);
        first.put("dimensions", List.of(
                dimension(statusDimensionId, "status_renamed", customerFields.get("status"),
                        "Status dimension"),
                dimension(null, "status_copy", customerFields.get("status"), null)));
        first.put("measures", List.of(
                measure(balanceMeasureId, "balance_avg", customerFields.get("balance"), "AVG",
                        "Average balance"),
                measure(null, "balance_max", customerFields.get("balance"), "MAX", null)));
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), first, adminToken);
        assertThat(updated.getStatusCode()).as("update cube: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("name", "Cube renamed")
                .containsEntry("description", "Updated description")
                .containsEntry("enabled", false)
                .containsEntry("code", cube.code())
                .containsEntry("datasetId", customersDatasetId.toString())
                .containsEntry("dimensionCount", 2)
                .containsEntry("measureCount", 2);
        Map<String, UUID> dimensionsAfter = idsByName(updated.getBody(), "dimensions");
        Map<String, UUID> measuresAfter = idsByName(updated.getBody(), "measures");
        assertThat(dimensionsAfter)
                .containsEntry("status_renamed", statusDimensionId)
                .doesNotContainKey("name_dim")
                .containsKey("status_copy");
        assertThat(dimensionsAfter.get("status_copy")).isNotIn(statusDimensionId, nameDimensionId);
        assertThat(measuresAfter)
                .containsEntry("balance_avg", balanceMeasureId)
                .doesNotContainKey("customer_count")
                .containsKey("balance_max");
        assertThat(measuresAfter.get("balance_max")).isNotIn(balanceMeasureId, countMeasureId);
        assertThat(asMap(listOf(updated.getBody(), "dimensions").get(0)))
                .containsEntry("ordinalPosition", 1)
                .containsEntry("description", "Status dimension");
        assertThat(asMap(listOf(updated.getBody(), "dimensions").get(1)))
                .containsEntry("ordinalPosition", 2);
        assertThat(asMap(listOf(updated.getBody(), "measures").get(0)))
                .containsEntry("ordinalPosition", 1)
                .containsEntry("aggregation", "AVG")
                .containsEntry("description", "Average balance");
        assertThat(count("select count(*) from ana_cube_dimension where cube_id = ?", cube.id()))
                .isEqualTo(2L);
        assertThat(count(
                "select count(*) from ana_cube_dimension where cube_id = ? and name = 'name_dim'",
                cube.id())).isZero();
        assertThat(count(
                "select count(*) from ana_cube_measure where cube_id = ? and name = 'customer_count'",
                cube.id())).isZero();

        // Swap two dimension names in place; omitted measures stay untouched.
        UUID statusCopyId = dimensionsAfter.get("status_copy");
        ResponseEntity<Map<String, Object>> swapped = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("dimensions", List.of(
                        dimension(statusDimensionId, "status_copy", customerFields.get("status"),
                                "Status dimension"),
                        dimension(statusCopyId, "status_renamed", customerFields.get("status"),
                                null))),
                adminToken);
        assertThat(swapped.getStatusCode()).as("swap names: %s", swapped.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(idsByName(swapped.getBody(), "dimensions"))
                .containsEntry("status_copy", statusDimensionId)
                .containsEntry("status_renamed", statusCopyId);
        assertThat(idsByName(swapped.getBody(), "measures"))
                .containsEntry("balance_avg", balanceMeasureId)
                .containsKey("balance_max");

        // Omitted dimensions/measures keep the existing entries.
        ResponseEntity<Map<String, Object>> renamed = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("name", "Cube renamed again"),
                adminToken);
        assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(renamed.getBody())
                .containsEntry("name", "Cube renamed again")
                .containsEntry("description", "Updated description")
                .containsEntry("enabled", false)
                .containsEntry("dimensionCount", 2)
                .containsEntry("measureCount", 2);
        assertThat(idsByName(renamed.getBody(), "dimensions"))
                .containsEntry("status_copy", statusDimensionId)
                .containsEntry("status_renamed", statusCopyId);

        // Empty dimensions array deletes all dimensions but keeps measures.
        ResponseEntity<Map<String, Object>> noDimensions = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("dimensions", List.of()),
                adminToken);
        assertThat(noDimensions.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(noDimensions.getBody())
                .containsEntry("dimensionCount", 0)
                .containsEntry("measureCount", 2);
        assertThat(count("select count(*) from ana_cube_dimension where cube_id = ?", cube.id()))
                .isZero();
        Map<String, UUID> remainingMeasures = idsByName(noDimensions.getBody(), "measures");
        assertThat(remainingMeasures).containsEntry("balance_avg", balanceMeasureId);
        UUID maxMeasureId = remainingMeasures.get("balance_max");

        // Removing the last measures too would leave an empty cube: 400 and
        // the update is rolled back.
        assertError(put(restTemplate, "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("dimensions", List.of(), "measures", List.of()), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        ResponseEntity<Map<String, Object>> unchanged =
                get(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken);
        assertThat(unchanged.getBody()).containsEntry("measureCount", 2);

        // Invalid child updates.
        assertError(put(restTemplate, "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("dimensions", List.of(
                        dimension(UUID.randomUUID(), "ghost", customerFields.get("id"), null))),
                adminToken), HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("measures", List.of(
                        measure(balanceMeasureId, "dup", customerFields.get("balance"), "SUM", null),
                        measure(balanceMeasureId, "dup2", customerFields.get("balance"), "SUM", null))),
                adminToken), HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("measures", List.of(
                        measure(balanceMeasureId, "same", customerFields.get("balance"), "SUM", null),
                        measure(maxMeasureId, "same", customerFields.get("balance"), "MAX", null))),
                adminToken), HttpStatus.CONFLICT, "conflict");
        assertError(put(restTemplate, "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("measures", List.of(
                        measure(balanceMeasureId, "balance_avg", orderFields.get("amount"), "SUM", null))),
                adminToken), HttpStatus.BAD_REQUEST, "bad_request");

        List<Map<String, Object>> updates =
                auditRows(jdbcTemplate, "test-admin", "ANA_CUBE_UPDATE", "success");
        assertThat(updates).hasSize(4);
        assertThat(updates.stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(detail -> detail.contains("name=Cube renamed")
                        && detail.contains("dimensionCount=2")
                        && detail.contains("measureCount=2"))
                .anyMatch(detail -> detail.contains("dimensionCount=0")
                        && detail.contains("measureCount=2"));
        assertThat(updates).allSatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "cube")
                    .containsEntry("resource_id", cube.id().toString());
        });
    }

    @Test
    void deletesCubeAndAudits() {
        CubeFixture cube = createCube(
                "cube_delete",
                "Delete cube",
                customersDatasetId,
                List.of(dimension("status_dim", customerFields.get("status"))),
                List.of(measure("customer_count", customerFields.get("id"), "COUNT")));

        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertError(get(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken),
                HttpStatus.NOT_FOUND, "not_found");
        assertThat(count("select count(*) from ana_cube where id = ?", cube.id())).isZero();
        assertThat(count("select count(*) from ana_cube_dimension where cube_id = ?", cube.id()))
                .isZero();
        assertThat(count("select count(*) from ana_cube_measure where cube_id = ?", cube.id()))
                .isZero();

        Map<String, Object> audit =
                singleAudit(jdbcTemplate, "test-admin", "ANA_CUBE_DELETE", "success");
        assertThat(audit)
                .containsEntry("resource_type", "cube")
                .containsEntry("resource_id", cube.id().toString());
        assertThat((String) audit.get("detail"))
                .contains("code=" + cube.code())
                .contains("dimensionCount=1")
                .contains("measureCount=1");

        ResponseEntity<String> missingDelete = delete(
                restTemplate, "/api/v1/analytics/cubes/" + UUID.randomUUID(), adminToken);
        assertThat(missingDelete.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missingDelete.getBody()).contains("not_found");
    }

    @Test
    void accessRequiresAuthenticationAndCubeAuthorities() {
        ResponseEntity<Map<String, Object>> anonymous =
                get(restTemplate, "/api/v1/analytics/cubes", null);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        CubeFixture cube = createCube(
                "cube_access",
                "Access cube",
                customersDatasetId,
                List.of(dimension("status_dim", customerFields.get("status"))),
                List.of(measure("customer_count", customerFields.get("id"), "COUNT")));
        Map<String, Object> queryBody = cubeQueryBody(
                List.of(cube.dimensions().get("status_dim")),
                List.of(cube.measures().get("customer_count")));

        RestrictedUser reader = createRestrictedUser("analytics:cube:read");
        assertThat(get(restTemplate, "/api/v1/analytics/cubes", reader.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), reader.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(post(restTemplate, "/api/v1/analytics/cubes", mapOf(
                "code", unique("denied"),
                "name", "Denied",
                "datasetId", customersDatasetId,
                "dimensions", List.of(dimension("d", customerFields.get("id"))),
                "measures", List.of()), reader.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(put(restTemplate, "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("name", "Nope"), reader.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertThat(delete(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), reader.token())
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertError(post(restTemplate, "/api/v1/analytics/cubes/" + cube.id() + "/query",
                queryBody, reader.token()), HttpStatus.FORBIDDEN, "forbidden");

        RestrictedUser querier = createRestrictedUser("analytics:cube:query");
        assertThat(post(restTemplate, "/api/v1/analytics/cubes/" + cube.id() + "/query",
                queryBody, querier.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(get(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), querier.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertThat(post(restTemplate, "/api/v1/analytics/cubes/" + cube.id() + "/query",
                queryBody, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private ResponseEntity<Map<String, Object>> postCube(
            String code, String name, UUID datasetId, Object dimensions, Object measures) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", name);
        body.put("datasetId", datasetId);
        if (dimensions != null) {
            body.put("dimensions", dimensions);
        }
        if (measures != null) {
            body.put("measures", measures);
        }
        return post(restTemplate, "/api/v1/analytics/cubes", body, adminToken);
    }

    private long count(String sql, Object... args) {
        return AnalyticsTestSupport.count(jdbcTemplate, sql, args);
    }
}
