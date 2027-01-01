package io.github.datagenplorix.commonbase.analytics.cube;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.auditRows;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.insertPolicy;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;

/**
 * Phase 6B cube definition visibility and write-side data-policy guards.
 *
 * <ul>
 *   <li>Cube detail and the detail returned by create/update hide
 *       {@code fieldName} (returns {@code null}) when the current user has a
 *       QUERY DENY on the referenced field's frozen
 *       {@code [DATASET, TABLE, COLUMN]} path; dimension/measure ids and names
 *       stay in the response so the front-end contract is unchanged. MASK does
 *       not hide metadata field names.</li>
 *   <li>Create/update reject requested fields whose QUERY evaluation is DENY on
 *       the same path with 403 before anything is persisted; metadata-only
 *       updates stay allowed and their response still hides denied field
 *       names.</li>
 * </ul>
 */
class CubeFieldPermissionIntegrationTest extends Analytics6BIntegrationTestBase {

    @Test
    void detailHidesFieldNamesOfDeniedFieldsForCurrentUser() {
        CubeFixture cube = createCube(
                "cube_perm_detail",
                "Permission detail cube",
                customersDatasetId,
                List.of(
                        dimension("status_dim", customerFields.get("status")),
                        dimension("name_dim", customerFields.get("customer_name")),
                        dimension("phone_dim", customerFields.get("phone"))),
                List.of(
                        measure("customer_count", customerFields.get("id"), "COUNT"),
                        measure("balance_sum", customerFields.get("balance"), "SUM")));

        RestrictedUser user = createRestrictedUser("analytics:cube:read");
        saveUserPolicy(user, "COLUMN", customerColumns.get("status"), "QUERY", "DENY", null);
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "ROLE",
                String.valueOf(user.roleId()),
                "COLUMN",
                customerColumns.get("balance").toString(),
                "QUERY",
                "DENY",
                null));
        // MASK is a value-level policy and must not hide metadata field names.
        saveUserPolicy(user, "COLUMN", customerColumns.get("phone"), "QUERY", "MASK", "PARTIAL");

        ResponseEntity<Map<String, Object>> asUser = get(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), user.token());
        assertThat(asUser.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(asUser.getBody())
                .containsEntry("dimensionCount", 3)
                .containsEntry("measureCount", 2);
        // Dimension/measure ids and names stay; only denied fieldName is hidden.
        Map<String, UUID> dimensions = idsByName(asUser.getBody(), "dimensions");
        assertThat(dimensions)
                .containsEntry("status_dim", cube.dimensions().get("status_dim"))
                .containsEntry("name_dim", cube.dimensions().get("name_dim"))
                .containsEntry("phone_dim", cube.dimensions().get("phone_dim"));
        Map<String, UUID> measures = idsByName(asUser.getBody(), "measures");
        assertThat(measures)
                .containsEntry("customer_count", cube.measures().get("customer_count"))
                .containsEntry("balance_sum", cube.measures().get("balance_sum"));
        assertThat(fieldNames(asUser.getBody()))
                .containsEntry("dimension:status_dim", null)
                .containsEntry("dimension:name_dim", "customer_name")
                .containsEntry("dimension:phone_dim", "phone")
                .containsEntry("measure:customer_count", "id")
                .containsEntry("measure:balance_sum", null);

        // The admin is not a policy subject: every field name is visible.
        ResponseEntity<Map<String, Object>> asAdmin = get(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken);
        assertThat(fieldNames(asAdmin.getBody()))
                .containsEntry("dimension:status_dim", "status")
                .containsEntry("dimension:name_dim", "customer_name")
                .containsEntry("dimension:phone_dim", "phone")
                .containsEntry("measure:customer_count", "id")
                .containsEntry("measure:balance_sum", "balance");

        // A reader without policies sees all field names.
        RestrictedUser noPolicy = createRestrictedUser("analytics:cube:read");
        assertThat(fieldNames(get(
                        restTemplate, "/api/v1/analytics/cubes/" + cube.id(), noPolicy.token())
                .getBody()))
                .containsEntry("dimension:status_dim", "status")
                .containsEntry("measure:balance_sum", "balance");

        // A policy on the DATASET or TABLE path segment hides all field names.
        RestrictedUser datasetDenied = createRestrictedUser("analytics:cube:read");
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "USER",
                String.valueOf(datasetDenied.userId()),
                "DATASET",
                customersDatasetId.toString(),
                "QUERY",
                "DENY",
                null));
        Map<String, String> datasetNames = fieldNames(get(
                        restTemplate, "/api/v1/analytics/cubes/" + cube.id(), datasetDenied.token())
                .getBody());
        assertThat(datasetNames).hasSize(5);
        assertThat(datasetNames.values()).allMatch(Objects::isNull);

        RestrictedUser tableDenied = createRestrictedUser("analytics:cube:read");
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "USER",
                String.valueOf(tableDenied.userId()),
                "TABLE",
                customersAssetId.toString(),
                "QUERY",
                "DENY",
                null));
        Map<String, String> tableNames = fieldNames(get(
                        restTemplate, "/api/v1/analytics/cubes/" + cube.id(), tableDenied.token())
                .getBody());
        assertThat(tableNames).hasSize(5);
        assertThat(tableNames.values()).allMatch(Objects::isNull);
    }

    @Test
    void createRejectsDeniedFieldsWithForbidden() {
        UUID statusField = customerFields.get("status");
        UUID nameField = customerFields.get("customer_name");
        UUID idField = customerFields.get("id");
        UUID balanceField = customerFields.get("balance");

        RestrictedUser user = createRestrictedUser("analytics:cube:create");
        saveUserPolicy(user, "COLUMN", customerColumns.get("balance"), "QUERY", "DENY", null);

        String deniedCode = unique("cube_perm_denied");
        ResponseEntity<Map<String, Object>> denied = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", deniedCode,
                        "name", "Denied create",
                        "datasetId", customersDatasetId,
                        "dimensions", List.of(dimension("status_dim", statusField)),
                        "measures", List.of(measure("balance_sum", balanceField, "SUM"))),
                user.token());
        assertError(denied, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) denied.getBody().get("message"))
                .contains("denied by a data policy")
                .contains(balanceField.toString());
        assertThat(count("select count(*) from ana_cube where code = ?", deniedCode)).isZero();
        assertThat(auditRows(jdbcTemplate, user.username(), "ANA_CUBE_CREATE", "success")).isEmpty();

        // Creating a cube from allowed fields succeeds and returns their names.
        String allowedCode = unique("cube_perm_allowed");
        ResponseEntity<Map<String, Object>> allowed = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", allowedCode,
                        "name", "Allowed create",
                        "datasetId", customersDatasetId,
                        "dimensions", List.of(
                                dimension("status_dim", statusField),
                                dimension("name_dim", nameField)),
                        "measures", List.of(measure("customer_count", idField, "COUNT"))),
                user.token());
        assertThat(allowed.getStatusCode()).as("allowed create: %s", allowed.getBody())
                .isEqualTo(HttpStatus.CREATED);
        cubeIds.add(uuidOf(allowed, "id"));
        assertThat(fieldNames(allowed.getBody()))
                .containsEntry("dimension:status_dim", "status")
                .containsEntry("dimension:name_dim", "customer_name")
                .containsEntry("measure:customer_count", "id");
        assertThat(auditRows(jdbcTemplate, user.username(), "ANA_CUBE_CREATE", "success")).hasSize(1);

        // A DENY at the DATASET or TABLE path segment also blocks the write.
        RestrictedUser datasetDenied = createRestrictedUser("analytics:cube:create");
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "USER",
                String.valueOf(datasetDenied.userId()),
                "DATASET",
                customersDatasetId.toString(),
                "QUERY",
                "DENY",
                null));
        ResponseEntity<Map<String, Object>> datasetDeniedCreate = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", unique("cube_perm_dataset_denied"),
                        "name", "Dataset denied create",
                        "datasetId", customersDatasetId,
                        "dimensions", List.of(dimension("status_dim", statusField))),
                datasetDenied.token());
        assertError(datasetDeniedCreate, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) datasetDeniedCreate.getBody().get("message"))
                .contains("denied by a data policy");

        RestrictedUser tableDenied = createRestrictedUser("analytics:cube:create");
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "USER",
                String.valueOf(tableDenied.userId()),
                "TABLE",
                customersAssetId.toString(),
                "QUERY",
                "DENY",
                null));
        ResponseEntity<Map<String, Object>> tableDeniedCreate = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", unique("cube_perm_table_denied"),
                        "name", "Table denied create",
                        "datasetId", customersDatasetId,
                        "measures", List.of(measure("customer_count", idField, "COUNT"))),
                tableDenied.token());
        assertError(tableDeniedCreate, HttpStatus.FORBIDDEN, "forbidden");

        // MASK does not block cube creation.
        RestrictedUser maskedUser = createRestrictedUser("analytics:cube:create");
        saveUserPolicy(maskedUser, "COLUMN", customerColumns.get("phone"), "QUERY", "MASK", "PARTIAL");
        ResponseEntity<Map<String, Object>> masked = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", unique("cube_perm_masked"),
                        "name", "Masked field create",
                        "datasetId", customersDatasetId,
                        "dimensions", List.of(dimension("phone_dim", customerFields.get("phone")))),
                maskedUser.token());
        assertThat(masked.getStatusCode()).as("masked create: %s", masked.getBody())
                .isEqualTo(HttpStatus.CREATED);
        cubeIds.add(uuidOf(masked, "id"));
        assertThat(fieldNames(masked.getBody())).containsEntry("dimension:phone_dim", "phone");

        assertThat(count("select count(*) from ana_cube where dataset_id = ?", customersDatasetId))
                .isEqualTo(2L);
    }

    @Test
    void updateRejectsDeniedFieldsButAllowsMetadataUpdate() {
        CubeFixture cube = createCube(
                "cube_perm_update",
                "Permission update cube",
                customersDatasetId,
                List.of(
                        dimension("status_dim", customerFields.get("status")),
                        dimension("name_dim", customerFields.get("customer_name"))),
                List.of(measure("customer_count", customerFields.get("id"), "COUNT")));
        UUID statusDimensionId = cube.dimensions().get("status_dim");
        UUID nameDimensionId = cube.dimensions().get("name_dim");
        UUID customerCountId = cube.measures().get("customer_count");
        UUID balanceField = customerFields.get("balance");
        UUID statusField = customerFields.get("status");

        RestrictedUser user = createRestrictedUser("analytics:cube:read", "analytics:cube:update");
        saveUserPolicy(user, "COLUMN", customerColumns.get("balance"), "QUERY", "DENY", null);
        saveUserPolicy(user, "COLUMN", customerColumns.get("status"), "QUERY", "DENY", null);

        // Adding a measure on a denied field is rejected with 403 and nothing
        // (not even the name in the same body) is persisted.
        ResponseEntity<Map<String, Object>> deniedMeasure = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf(
                        "name", "Should not be applied",
                        "measures", List.of(
                                measure(customerCountId, "customer_count",
                                        customerFields.get("id"), "COUNT", null),
                                measure(null, "balance_sum", balanceField, "SUM", null))),
                user.token());
        assertError(deniedMeasure, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedMeasure.getBody().get("message"))
                .contains("denied by a data policy")
                .contains(balanceField.toString());
        assertThat(count(
                "select count(*) from ana_cube where id = ? and name = 'Permission update cube'",
                cube.id())).isEqualTo(1L);
        assertThat(count("select count(*) from ana_cube_measure where cube_id = ?", cube.id()))
                .isEqualTo(1L);

        // Updating a dimensions array that includes a denied field is rejected.
        ResponseEntity<Map<String, Object>> deniedDimension = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf(
                        "name", "Should not be applied",
                        "dimensions", List.of(
                                dimension(statusDimensionId, "status_dim", statusField, null),
                                dimension(nameDimensionId, "name_dim",
                                        customerFields.get("customer_name"), null))),
                user.token());
        assertError(deniedDimension, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedDimension.getBody().get("message"))
                .contains("denied by a data policy")
                .contains(statusField.toString());

        // Metadata-only update does not evaluate field policies, succeeds and
        // hides the denied field name in its response.
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("name", "Updated by restricted", "enabled", false),
                user.token());
        assertThat(updated.getStatusCode()).as("metadata update: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("name", "Updated by restricted")
                .containsEntry("enabled", false)
                .containsEntry("dimensionCount", 2)
                .containsEntry("measureCount", 1);
        assertThat(fieldNames(updated.getBody()))
                .containsEntry("dimension:status_dim", null)
                .containsEntry("dimension:name_dim", "customer_name")
                .containsEntry("measure:customer_count", "id");

        // The admin still sees every field name and the committed metadata.
        ResponseEntity<Map<String, Object>> asAdmin = get(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken);
        assertThat(asAdmin.getBody())
                .containsEntry("name", "Updated by restricted")
                .containsEntry("enabled", false);
        assertThat(fieldNames(asAdmin.getBody()))
                .containsEntry("dimension:status_dim", "status")
                .containsEntry("dimension:name_dim", "customer_name")
                .containsEntry("measure:customer_count", "id");

        // Only the successful metadata update was audited.
        assertThat(auditRows(jdbcTemplate, user.username(), "ANA_CUBE_UPDATE", "success")).hasSize(1);
        assertThat((String) auditRows(jdbcTemplate, user.username(), "ANA_CUBE_UPDATE", "success")
                .get(0).get("detail"))
                .contains("code=" + cube.code())
                .contains("enabled=false")
                .contains("dimensionCount=2");
    }

    private Map<String, String> fieldNames(Map<String, Object> cubeBody) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Object entry : listOf(cubeBody, "dimensions")) {
            Map<String, Object> dimension = asMap(entry);
            result.put("dimension:" + dimension.get("name"), (String) dimension.get("fieldName"));
        }
        for (Object entry : listOf(cubeBody, "measures")) {
            Map<String, Object> measure = asMap(entry);
            result.put("measure:" + measure.get("name"), (String) measure.get("fieldName"));
        }
        return result;
    }

    private long count(String sql, Object... args) {
        return AnalyticsTestSupport.count(jdbcTemplate, sql, args);
    }
}
