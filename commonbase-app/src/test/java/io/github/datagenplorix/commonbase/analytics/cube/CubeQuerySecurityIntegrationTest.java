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
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Phase 6B cube query data security through the real Phase 2 policy evaluator
 * and Phase 5 engine: the frozen {@code [DATASET, TABLE, COLUMN]} path is sent
 * for selected dimensions, measures and filter-only fields; DENY rejects with
 * 403 and POLICY_DENY audits, MASK is applied to the aggregated/dimension
 * result columns and reported with {@code masked=true}, and QUERY audits carry
 * only summaries. Cube query permission alone is sufficient (dataset API
 * permissions are independent).
 */
class CubeQuerySecurityIntegrationTest extends Analytics6BIntegrationTestBase {

    @Test
    void maskPoliciesApplyToCubeDimensionsMeasuresAndResultColumns() {
        CubeFixture cube = customersCube();
        String maskedPhone = "1" + "*".repeat(9) + "0";
        RestrictedUser user = createRestrictedUser("analytics:cube:read", "analytics:cube:query");
        saveUserPolicy(user, "COLUMN", customerColumns.get("phone"), "QUERY", "MASK", "PARTIAL");
        saveUserPolicy(user, "COLUMN", customerColumns.get("balance"), "QUERY", "MASK", "NULL");
        // ROLE subject for the name dimension masking.
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "ROLE",
                String.valueOf(user.roleId()),
                "COLUMN",
                customerColumns.get("name").toString(),
                "QUERY",
                "MASK",
                "NULL"));

        Map<String, Object> body = mapOf(
                "dimensions", List.of(
                        cube.dimensions().get("phone_dim"), cube.dimensions().get("name_dim")),
                "measures", List.of(
                        cube.measures().get("balance_sum"), cube.measures().get("customer_count")),
                "page", 1,
                "size", 50);
        ResponseEntity<Map<String, Object>> queried = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                body,
                user.token());
        assertThat(queried.getStatusCode()).as("query: %s", queried.getBody())
                .isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> columns = listOf(queried.getBody(), "columns").stream()
                .map(entry -> asMap(entry))
                .toList();
        assertThat(columns).hasSize(4);
        assertThat(columns.get(0)).containsEntry("name", "phone_dim").containsEntry("masked", true);
        assertThat(columns.get(1)).containsEntry("name", "name_dim").containsEntry("masked", true);
        assertThat(columns.get(2)).containsEntry("name", "balance_sum").containsEntry("masked", true);
        assertThat(columns.get(3)).containsEntry("name", "customer_count").containsEntry("masked", false);
        List<List<?>> rows = rows(queried);
        assertThat(rows).hasSize(5);
        for (int index = 0; index < 4; index++) {
            List<?> row = rows.get(index);
            assertThat(row.get(0)).isEqualTo(maskedPhone);
            assertThat(row.get(1)).isNull();
            assertThat(row.get(2)).isNull();
            assertThat(((Number) row.get(3)).longValue()).isEqualTo(1L);
        }
        List<?> last = rows.get(4);
        assertThat(last.get(0)).isNull();
        assertThat(last.get(1)).isNull();
        assertThat(((Number) last.get(3)).longValue()).isEqualTo(1L);
        String bodyText = queried.getBody().toString();
        assertThat(bodyText)
                .contains(maskedPhone)
                .doesNotContain("13800138000")
                .doesNotContain("Alice")
                .doesNotContain("12345.67");

        List<Map<String, Object>> maskAudits =
                auditRows(jdbcTemplate, user.username(), "POLICY_MASK", "success");
        assertThat(maskAudits).hasSize(1);
        assertThat((String) maskAudits.get(0).get("detail"))
                .contains("action=QUERY")
                .contains("maskedBindings=3")
                .contains("maskedColumns=3")
                .contains("PARTIAL")
                .contains("NULL");
        List<Map<String, Object>> queryAudits =
                auditRows(jdbcTemplate, user.username(), "QUERY", "success");
        assertThat(queryAudits).hasSize(1);
        assertThat((String) queryAudits.get(0).get("detail"))
                .contains("sourceId=" + sourceId)
                .contains("columns=4")
                .contains("maskedColumns=3")
                .contains("rows=5");

        // A query that does not touch masked columns is not masked.
        ResponseEntity<Map<String, Object>> unmasked = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                mapOf(
                        "dimensions", List.of(cube.dimensions().get("status_dim")),
                        "measures", List.of(cube.measures().get("customer_count"))),
                user.token());
        assertThat(unmasked.getStatusCode()).isEqualTo(HttpStatus.OK);
        for (Object entry : listOf(unmasked.getBody(), "columns")) {
            assertThat(asMap(entry)).containsEntry("masked", false);
        }
        List<List<?>> statusRows = rows(unmasked);
        assertThat(statusRows).hasSize(3);
        assertThat(statusRows.get(0).get(0)).isEqualTo("active");
        assertThat(((Number) statusRows.get(0).get(1)).longValue()).isEqualTo(3L);
        assertThat(auditRows(jdbcTemplate, user.username(), "POLICY_MASK", "success")).hasSize(1);
        assertThat(auditRows(jdbcTemplate, user.username(), "QUERY", "success")).hasSize(2);

        // The admin is not a policy subject: raw values and masked=false.
        ResponseEntity<Map<String, Object>> asAdmin = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                mapOf(
                        "dimensions", List.of(cube.dimensions().get("phone_dim")),
                        "measures", List.of(cube.measures().get("customer_count"))),
                adminToken);
        assertThat(asAdmin.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(asAdmin.getBody().toString()).contains("13800138000");
        for (Object entry : listOf(asAdmin.getBody(), "columns")) {
            assertThat(asMap(entry)).containsEntry("masked", false);
        }
    }

    @Test
    void denyPoliciesRejectCubeQueriesIncludingFilterOnlyFields() {
        CubeFixture cube = customersCube();
        RestrictedUser user = createRestrictedUser("analytics:cube:read", "analytics:cube:query");
        UUID balanceColumn = customerColumns.get("balance");
        UUID emailColumn = customerColumns.get("email");
        saveUserPolicy(user, "COLUMN", balanceColumn, "QUERY", "DENY", null);

        // DENY on the column behind a selected measure.
        ResponseEntity<Map<String, Object>> deniedMeasure = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                mapOf(
                        "dimensions", List.of(cube.dimensions().get("status_dim")),
                        "measures", List.of(cube.measures().get("balance_sum"))),
                user.token());
        assertError(deniedMeasure, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedMeasure.getBody().get("message"))
                .contains("column access denied")
                .contains(balanceColumn.toString());

        // DENY applies to a field used only in a filter (outputName=null).
        saveUserPolicy(user, "COLUMN", emailColumn, "QUERY", "DENY", null);
        ResponseEntity<Map<String, Object>> deniedFilter = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                mapOf(
                        "dimensions", List.of(cube.dimensions().get("status_dim")),
                        "measures", List.of(cube.measures().get("customer_count")),
                        "filters", List.of(mapOf(
                                "fieldId", customerFields.get("email"),
                                "operator", "EQ",
                                "value", "alice@example.com"))),
                user.token());
        assertError(deniedFilter, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedFilter.getBody().get("message")).contains(emailColumn.toString());

        // A query not touching denied columns succeeds.
        ResponseEntity<Map<String, Object>> allowed = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                mapOf(
                        "dimensions", List.of(cube.dimensions().get("status_dim")),
                        "measures", List.of(cube.measures().get("customer_count")),
                        "filters", List.of(mapOf(
                                "fieldId", customerFields.get("status"),
                                "operator", "EQ",
                                "value", "active"))),
                user.token());
        assertThat(allowed.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<List<?>> allowedRows = rows(allowed);
        assertThat(allowedRows).hasSize(1);
        assertThat(allowedRows.get(0).get(0)).isEqualTo("active");
        assertThat(((Number) allowedRows.get(0).get(1)).longValue()).isEqualTo(3L);
        assertThat(allowed.getBody().toString()).doesNotContain("alice@example.com");

        List<Map<String, Object>> denyAudits =
                auditRows(jdbcTemplate, user.username(), "POLICY_DENY", "denied");
        assertThat(denyAudits).hasSize(2);
        assertThat(denyAudits).allSatisfy(row -> {
            assertThat(row)
                    .containsEntry("resource_type", "data_source")
                    .containsEntry("resource_id", String.valueOf(sourceId));
            assertThat((String) row.get("detail"))
                    .contains("action=QUERY")
                    .contains("deniedColumns=1");
        });
        assertThat((String) denyAudits.get(0).get("detail"))
                .contains("columnIds=" + balanceColumn);
        assertThat((String) denyAudits.get(1).get("detail"))
                .contains("columnIds=" + emailColumn);
        assertThat(auditRows(jdbcTemplate, user.username(), "QUERY", "failed")).hasSize(2);
        assertThat(auditRows(jdbcTemplate, user.username(), "QUERY", "success")).hasSize(1);

        // A policy on the DATASET path segment also governs cube queries: the
        // frozen [DATASET, TABLE, COLUMN] path is reused.
        RestrictedUser datasetDenied = createRestrictedUser("analytics:cube:query");
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "USER",
                String.valueOf(datasetDenied.userId()),
                "DATASET",
                customersDatasetId.toString(),
                "QUERY",
                "DENY",
                null));
        ResponseEntity<Map<String, Object>> datasetDeniedResponse = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                mapOf(
                        "dimensions", List.of(cube.dimensions().get("status_dim")),
                        "measures", List.of(cube.measures().get("customer_count"))),
                datasetDenied.token());
        assertError(datasetDeniedResponse, HttpStatus.FORBIDDEN, "forbidden");
        List<Map<String, Object>> datasetDenyAudits =
                auditRows(jdbcTemplate, datasetDenied.username(), "POLICY_DENY", "denied");
        assertThat(datasetDenyAudits).hasSize(1);
        assertThat((String) datasetDenyAudits.get(0).get("detail"))
                .contains("action=QUERY")
                .contains(customerColumns.get("status").toString());

        // The admin is not a policy subject.
        ResponseEntity<Map<String, Object>> asAdmin = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                mapOf(
                        "dimensions", List.of(cube.dimensions().get("status_dim")),
                        "measures", List.of(cube.measures().get("balance_sum"))),
                adminToken);
        assertThat(asAdmin.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rows(asAdmin)).hasSize(3);
    }

    @Test
    void cubeQueryRequiresOnlyCubeQueryAuthorityAndIsAuditedByEngine() {
        CubeFixture cube = customersCube();
        RestrictedUser cubeOnly = createRestrictedUser("analytics:cube:query");
        Map<String, Object> body = mapOf(
                "dimensions", List.of(cube.dimensions().get("status_dim")),
                "measures", List.of(cube.measures().get("customer_count")));

        ResponseEntity<Map<String, Object>> queried = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                body,
                cubeOnly.token());
        assertThat(queried.getStatusCode()).as("query: %s", queried.getBody())
                .isEqualTo(HttpStatus.OK);
        List<List<?>> rows = rows(queried);
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0).get(0)).isEqualTo("active");
        assertThat(((Number) rows.get(0).get(1)).longValue()).isEqualTo(3L);

        // Cube query authority does not grant dataset API access and vice versa.
        assertError(get(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                cubeOnly.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                mapOf("fields", List.of(customerFields.get("id"))), cubeOnly.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        RestrictedUser readerOnly = createRestrictedUser("analytics:cube:read");
        assertError(post(restTemplate, "/api/v1/analytics/cubes/" + cube.id() + "/query",
                body, readerOnly.token()), HttpStatus.FORBIDDEN, "forbidden");

        List<Map<String, Object>> audits =
                auditRows(jdbcTemplate, cubeOnly.username(), "QUERY", "success");
        assertThat(audits).hasSize(1);
        assertThat(audits.get(0))
                .containsEntry("resource_type", "data_source")
                .containsEntry("resource_id", String.valueOf(sourceId));
        assertThat((String) audits.get(0).get("detail"))
                .contains("sourceId=" + sourceId)
                .contains("columns=2")
                .contains("maskedColumns=0")
                .contains("rows=3")
                .contains("truncated=false")
                .doesNotContain("active")
                .doesNotContain("customer_count");
    }

    private CubeFixture customersCube() {
        return createCube(
                "cube_sec",
                "Customers cube",
                customersDatasetId,
                List.of(
                        dimension("phone_dim", customerFields.get("phone")),
                        dimension("name_dim", customerFields.get("customer_name")),
                        dimension("status_dim", customerFields.get("status"))),
                List.of(
                        measure("customer_count", customerFields.get("id"), "COUNT"),
                        measure("balance_sum", customerFields.get("balance"), "SUM")));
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
