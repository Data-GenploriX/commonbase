package io.github.datagenplorix.commonbase.analytics.query;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.insertPolicy;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.postForBytes;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;
import io.github.datagenplorix.commonbase.analytics.query.AnalyticsIntegrationTestBase.RestrictedUser;
import io.github.datagenplorix.commonbase.engine.QueryProperties;

/**
 * Phase 6A data permission behaviour through the real Phase 2 policy
 * evaluator and Phase 5 engine: dataset detail filters DENY/MASK fields,
 * queries and exports reject DENY columns (also filter/sort-only fields),
 * MASK NULL/PARTIAL is applied identically to JSON rows and CSV, EXPORT is
 * evaluated independently from QUERY, CSV formula values are neutralized and
 * POLICY_DENY/POLICY_MASK/QUERY/EXPORT audits are written.
 */
class DatasetQuerySecurityIntegrationTest extends AnalyticsIntegrationTestBase {

    @Autowired
    private QueryProperties queryProperties;

    @Test
    void detailHidesDeniedFieldsAndMarksMaskedFieldsForCurrentUser() {
        RestrictedUser user = createRestrictedUser("analytics:dataset:read");
        saveUserPolicy(user, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);
        saveUserPolicy(user, "COLUMN", customerColumns.get("phone"), "QUERY", "MASK", "PARTIAL");
        saveUserPolicy(user, "COLUMN", customerColumns.get("note"), "QUERY", "MASK", "NULL");

        ResponseEntity<Map<String, Object>> asUser = get(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, user.token());
        assertThat(asUser.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(asUser.getBody()).containsEntry("fieldCount", 7);
        List<String> visible = new ArrayList<>();
        for (Object entry : listOf(asUser.getBody(), "fields")) {
            Map<String, Object> field = asMap(entry);
            String name = (String) field.get("name");
            visible.add(name);
            switch (name) {
                case "phone" -> {
                    assertThat(field).containsEntry("masked", true)
                            .containsEntry("maskType", "PARTIAL");
                }
                case "note" -> assertThat(field).containsEntry("masked", true)
                        .containsEntry("maskType", "NULL");
                default -> {
                    assertThat(field).containsEntry("masked", false);
                    assertThat(field.get("maskType")).isNull();
                }
            }
        }
        assertThat(visible).containsExactly("id", "customer_name", "phone", "balance", "status", "note");
        assertThat(visible).doesNotContain("email");

        // The admin is not the policy subject: all fields unmasked.
        ResponseEntity<Map<String, Object>> asAdmin = get(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, adminToken);
        assertThat(asAdmin.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(asAdmin.getBody(), "fields")).hasSize(7);
        for (Object entry : listOf(asAdmin.getBody(), "fields")) {
            assertThat(asMap(entry)).containsEntry("masked", false);
        }
    }

    @Test
    void denyPolicyRejectsQueriesIncludingFilterOnlyFieldsAndAudits() {
        RestrictedUser user = createRestrictedUser(
                "analytics:dataset:read", "analytics:dataset:query", "analytics:dataset:export");
        UUID emailColumn = customerColumns.get("email");
        UUID noteColumn = customerColumns.get("note");
        saveUserPolicy(user, "COLUMN", emailColumn, "QUERY", "DENY", null);
        saveUserPolicy(user, "COLUMN", noteColumn, "QUERY", "DENY", null);

        ResponseEntity<Map<String, Object>> denied = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                mapOf("fields", List.of(customerFields.get("id"), customerFields.get("email"))),
                user.token());
        assertError(denied, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) denied.getBody().get("message"))
                .contains("column access denied")
                .contains(emailColumn.toString());

        // DENY also applies to a field used only in a filter (outputName=null).
        ResponseEntity<Map<String, Object>> deniedFilter = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                mapOf(
                        "fields", List.of(customerFields.get("id")),
                        "filters", List.of(mapOf(
                                "fieldId", customerFields.get("note"), "operator", "EQ", "value", "plain"))),
                user.token());
        assertError(deniedFilter, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedFilter.getBody().get("message")).contains(noteColumn.toString());

        // The same applies to a field used only for sorting (outputName=null).
        ResponseEntity<Map<String, Object>> deniedSort = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                mapOf(
                        "fields", List.of(customerFields.get("id")),
                        "sort", List.of(mapOf(
                                "fieldId", customerFields.get("note"), "direction", "ASC"))),
                user.token());
        assertError(deniedSort, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedSort.getBody().get("message")).contains(noteColumn.toString());

        // A query not touching denied columns succeeds.
        ResponseEntity<Map<String, Object>> allowed = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                mapOf(
                        "fields", List.of(customerFields.get("id"), customerFields.get("customer_name")),
                        "sort", List.of(mapOf("fieldId", customerFields.get("id"), "direction", "ASC")),
                        "page", 1,
                        "size", 10),
                user.token());
        assertThat(allowed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(allowed.getBody(), "rows")).hasSize(5);
        assertThat((String) allowed.getBody().toString()).doesNotContain("alice@example.com");

        List<Map<String, Object>> denyAudits = AnalyticsTestSupport.auditRows(
                jdbcTemplate, user.username(), "POLICY_DENY", "denied");
        assertThat(denyAudits).hasSize(3);
        assertThat(denyAudits).allSatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "data_source")
                    .containsEntry("resource_id", String.valueOf(sourceId));
            assertThat((String) row.get("detail")).contains("action=QUERY").contains("deniedColumns=1");
        });
        assertThat((String) denyAudits.get(0).get("detail")).contains(emailColumn.toString());
        assertThat((String) denyAudits.get(1).get("detail")).contains(noteColumn.toString());
        assertThat((String) denyAudits.get(2).get("detail")).contains(noteColumn.toString());
        assertThat(AnalyticsTestSupport.auditRows(jdbcTemplate, user.username(), "QUERY", "failed"))
                .hasSize(3);
        assertThat(AnalyticsTestSupport.auditRows(jdbcTemplate, user.username(), "QUERY", "success"))
                .hasSize(1);

        // Detail hides the denied fields as well.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, user.token());
        List<String> visible = listOf(detail.getBody(), "fields").stream()
                .map(entry -> (String) asMap(entry).get("name"))
                .toList();
        assertThat(visible).doesNotContain("email", "note").contains("id", "phone");
    }

    @Test
    void maskPoliciesApplyToQueryAndCsvWithRoleAndUserSubjects() {
        RestrictedUser user = createRestrictedUser(
                "analytics:dataset:read", "analytics:dataset:query", "analytics:dataset:export");
        UUID phoneColumn = customerColumns.get("phone");
        UUID noteColumn = customerColumns.get("note");
        // ROLE subject for PARTIAL masking, USER subject for NULL masking.
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "ROLE",
                String.valueOf(user.roleId()),
                "COLUMN",
                phoneColumn.toString(),
                "QUERY",
                "MASK",
                "PARTIAL"));
        // Export is evaluated with the EXPORT action, so the masking policy
        // must also exist for EXPORT to keep CSV output consistent.
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "ROLE",
                String.valueOf(user.roleId()),
                "COLUMN",
                phoneColumn.toString(),
                "EXPORT",
                "MASK",
                "PARTIAL"));
        saveUserPolicy(user, "COLUMN", noteColumn, "QUERY", "MASK", "NULL");
        saveUserPolicy(user, "COLUMN", noteColumn, "EXPORT", "MASK", "NULL");

        String maskedPhone = "1" + "*".repeat(9) + "0";
        Map<String, Object> body = mapOf(
                "fields", List.of(
                        customerFields.get("id"),
                        customerFields.get("phone"),
                        customerFields.get("note")),
                "sort", List.of(mapOf("fieldId", customerFields.get("id"), "direction", "ASC")),
                "page", 1,
                "size", 50);
        ResponseEntity<Map<String, Object>> queried = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                body,
                user.token());
        assertThat(queried.getStatusCode()).as("query: %s", queried.getBody()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> columns = listOf(queried.getBody(), "columns").stream()
                .map(AnalyticsTestSupport::asMap)
                .toList();
        assertThat(columns).hasSize(3);
        assertThat(columns.get(0)).containsEntry("name", "id").containsEntry("masked", false);
        assertThat(columns.get(1)).containsEntry("name", "phone").containsEntry("masked", true);
        assertThat(columns.get(2)).containsEntry("name", "note").containsEntry("masked", true);
        List<?> rows = listOf(queried.getBody(), "rows");
        assertThat(rows).hasSize(5);
        List<?> first = (List<?>) rows.get(0);
        assertThat(first.get(1)).isEqualTo(maskedPhone);
        assertThat(first.get(2)).isNull();
        List<?> fourth = (List<?>) rows.get(3);
        assertThat(fourth.get(1)).isNull();
        assertThat((String) queried.getBody().toString())
                .contains(maskedPhone)
                .doesNotContain("13800138000");

        List<Map<String, Object>> queryMaskAudits = AnalyticsTestSupport.auditRows(
                jdbcTemplate, user.username(), "POLICY_MASK", "success");
        assertThat(queryMaskAudits).hasSize(1);
        assertThat((String) queryMaskAudits.get(0).get("detail"))
                .contains("action=QUERY")
                .contains("maskedBindings=2")
                .contains("maskedColumns=2")
                .contains("PARTIAL")
                .contains("NULL");
        assertThat((String) AnalyticsTestSupport.auditRows(
                jdbcTemplate, user.username(), "QUERY", "success").get(0).get("detail"))
                .contains("maskedColumns=2")
                .contains("rows=5");

        // Export: same masked values, CSV headers, UTF-8, attachment header.
        ResponseEntity<byte[]> exported = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/export",
                body,
                user.token());
        assertThat(exported.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exported.getHeaders().getContentType()).isNotNull();
        assertThat(exported.getHeaders().getContentType().toString()).contains("text/csv");
        assertThat(exported.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .contains("attachment")
                .contains("dataset-" + customersDatasetId + ".csv");
        String csv = new String(exported.getBody(), StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        assertThat(lines[0]).isEqualTo("id,phone,note");
        assertThat(lines).hasSize(6);
        assertThat(lines[1]).startsWith("1," + maskedPhone + ",");
        assertThat(lines[4]).endsWith(",,");
        assertThat(csv).doesNotContain("13800138000");

        List<Map<String, Object>> maskAudits = AnalyticsTestSupport.auditRows(
                jdbcTemplate, user.username(), "POLICY_MASK", "success");
        assertThat(maskAudits).hasSize(2);
        assertThat(maskAudits.stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(detail -> detail.contains("action=EXPORT") && detail.contains("maskedColumns=2"));
        List<Map<String, Object>> exportAudits = AnalyticsTestSupport.auditRows(
                jdbcTemplate, user.username(), "EXPORT", "success");
        assertThat(exportAudits).hasSize(1);
        assertThat((String) exportAudits.get(0).get("detail"))
                .contains("sourceId=" + sourceId)
                .contains("maskedColumns=2")
                .contains("rows=5")
                .doesNotContain("13800138000");
    }

    @Test
    void exportEvaluatesExportActionIndependentlyFromQuery() {
        RestrictedUser user = createRestrictedUser(
                "analytics:dataset:read", "analytics:dataset:query", "analytics:dataset:export");
        saveUserPolicy(user, "COLUMN", customerColumns.get("balance"), "EXPORT", "DENY", null);

        Map<String, Object> body = mapOf(
                "fields", List.of(customerFields.get("id"), customerFields.get("balance")),
                "sort", List.of(mapOf("fieldId", customerFields.get("id"), "direction", "ASC")));
        // QUERY action is allowed.
        ResponseEntity<Map<String, Object>> queried = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                body,
                user.token());
        assertThat(queried.getStatusCode()).isEqualTo(HttpStatus.OK);

        // EXPORT action is denied by the engine before any CSV byte is written;
        // the API still returns the uniform JSON error body.
        ResponseEntity<byte[]> denied = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/export",
                body,
                user.token());
        assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(denied.getHeaders().getContentType()).isNotNull();
        assertThat(denied.getHeaders().getContentType().toString()).contains("application/json");
        String errorBody = new String(denied.getBody(), StandardCharsets.UTF_8);
        assertThat(errorBody).contains("\"error\":\"forbidden\"").doesNotContain("12345.67");

        List<Map<String, Object>> denyAudits = AnalyticsTestSupport.auditRows(
                jdbcTemplate, user.username(), "POLICY_DENY", "denied");
        assertThat(denyAudits).hasSize(1);
        assertThat((String) denyAudits.get(0).get("detail"))
                .contains("action=EXPORT")
                .contains("columnIds=" + customerColumns.get("balance"));
        List<Map<String, Object>> exportFailures = AnalyticsTestSupport.auditRows(
                jdbcTemplate, user.username(), "EXPORT", "failed");
        assertThat(exportFailures).hasSize(1);
        assertThat((String) exportFailures.get(0).get("detail")).contains("error=PERMISSION_DENIED");
        assertThat(AnalyticsTestSupport.auditRows(jdbcTemplate, user.username(), "QUERY", "success"))
                .hasSize(1);

        // Exporting other fields still works.
        ResponseEntity<byte[]> allowed = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/export",
                mapOf(
                        "fields", List.of(customerFields.get("id"), customerFields.get("customer_name")),
                        "sort", List.of(mapOf("fieldId", customerFields.get("id"), "direction", "ASC"))),
                user.token());
        assertThat(allowed.getStatusCode()).isEqualTo(HttpStatus.OK);
        String csv = new String(allowed.getBody(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("id,customer_name\r\n").contains("1,Alice\r\n");
        assertThat(AnalyticsTestSupport.auditRows(jdbcTemplate, user.username(), "EXPORT", "success"))
                .hasSize(1);
    }

    @Test
    void csvExportNeutralizesFormulaValuesAndEscapesRfc4180() {
        ResponseEntity<byte[]> exported = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/export",
                mapOf(
                        "fields", List.of(customerFields.get("id"), customerFields.get("note")),
                        "sort", List.of(mapOf("fieldId", customerFields.get("id"), "direction", "ASC"))),
                adminToken);
        assertThat(exported.getStatusCode()).isEqualTo(HttpStatus.OK);
        // The engine row cap applied to exports is exposed in a response
        // header; whether rows were dropped is recorded as truncated in the
        // engine's EXPORT audit detail.
        assertThat(exported.getHeaders().getFirst("X-Export-Max-Rows"))
                .isEqualTo(String.valueOf(queryProperties.getMaxRows()));
        String csv = new String(exported.getBody(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("id,note\r\n");
        assertThat(csv).contains("'=SUM(A1)");
        assertThat(csv).contains("\"line1\nline2\"");
        assertThat(csv).contains("1,plain\r\n");
        assertThat(csv).contains("2,\r\n");
        List<Map<String, Object>> exportAudits = AnalyticsTestSupport.auditRows(
                jdbcTemplate, "test-admin", "EXPORT", "success");
        assertThat(exportAudits).hasSize(1);
        assertThat((String) exportAudits.get(0).get("detail"))
                .contains("columns=2")
                .contains("rows=5")
                .contains("truncated=false")
                .doesNotContain("SUM(A1)");
    }

    @Test
    void disabledDatasetIsNotExportable() {
        put(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("enabled", false), adminToken);
        ResponseEntity<byte[]> denied = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/export",
                mapOf("fields", List.of(customerFields.get("id"))),
                adminToken);
        assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(denied.getHeaders().getContentType()).isNotNull();
        assertThat(denied.getHeaders().getContentType().toString()).contains("application/json");
        assertThat(new String(denied.getBody(), StandardCharsets.UTF_8))
                .contains("\"error\":\"conflict\"")
                .contains("dataset is disabled");
        put(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("enabled", true), adminToken);
    }

    @Test
    void datasetAndTableLevelPoliciesMatchTheFrozenPath() {
        UUID idField = customerFields.get("id");
        UUID idColumn = customerColumns.get("id");

        // Policy attached to the DATASET path segment denies every field.
        RestrictedUser datasetDenied = createRestrictedUser(
                "analytics:dataset:read", "analytics:dataset:query");
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "USER",
                String.valueOf(datasetDenied.userId()),
                "DATASET",
                customersDatasetId.toString(),
                "QUERY",
                "DENY",
                null));
        ResponseEntity<Map<String, Object>> datasetDetail = get(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, datasetDenied.token());
        assertThat(datasetDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(datasetDetail.getBody(), "fields")).isEmpty();
        assertThat(datasetDetail.getBody()).containsEntry("fieldCount", 7);
        ResponseEntity<Map<String, Object>> datasetQuery = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                mapOf("fields", List.of(idField)),
                datasetDenied.token());
        assertError(datasetQuery, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) AnalyticsTestSupport.auditRows(
                jdbcTemplate, datasetDenied.username(), "POLICY_DENY", "denied").get(0).get("detail"))
                .contains("columnIds=" + idColumn);

        // Policy attached to the TABLE (physical asset) path segment does the same.
        RestrictedUser tableDenied = createRestrictedUser(
                "analytics:dataset:read", "analytics:dataset:query");
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "USER",
                String.valueOf(tableDenied.userId()),
                "TABLE",
                customersAssetId.toString(),
                "QUERY",
                "DENY",
                null));
        ResponseEntity<Map<String, Object>> tableDetail = get(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, tableDenied.token());
        assertThat(tableDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(tableDetail.getBody(), "fields")).isEmpty();
        ResponseEntity<Map<String, Object>> tableQuery = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                mapOf("fields", List.of(idField)),
                tableDenied.token());
        assertError(tableQuery, HttpStatus.FORBIDDEN, "forbidden");
        assertThat(AnalyticsTestSupport.auditRows(
                jdbcTemplate, tableDenied.username(), "POLICY_DENY", "denied")).hasSize(1);
    }
}
