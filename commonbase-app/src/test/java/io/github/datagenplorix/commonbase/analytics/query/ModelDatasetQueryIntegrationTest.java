package io.github.datagenplorix.commonbase.analytics.query;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.auditRows;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.postForBytes;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsIntegrationTestBase.RestrictedUser;

/**
 * Phase 7C: datasets based on an executable logical model and on a materialized
 * wide table, queried/exported through the Phase 6 QueryService with real
 * PostgreSQL. The physical source column data-policy path (lineage and
 * materialized target column) must still deny/mask, and the model/wide-table
 * asset/field segments of the path apply as well.
 */
class ModelDatasetQueryIntegrationTest extends ModelDatasetTestBase {

    @Test
    void logicalModelDatasetQueriesExecutionSourceAndExportsCsv() {
        ModelFixture model = createCustomerLogicalModel();
        Map<String, UUID> fields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "model_ds",
                "客户模型数据集",
                model.assetId(),
                List.of(
                        field("id", model.fieldIds().get("id")),
                        field("customer", model.fieldIds().get("customer_name")),
                        field("email", model.fieldIds().get("email")),
                        field("phone", model.fieldIds().get("phone")),
                        field("note", model.fieldIds().get("note"))),
                fields);

        // The dataset is bound to the model's execution data source and the
        // model field name is the subquery output column.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody())
                .containsEntry("assetType", "LOGICAL_MODEL")
                .containsEntry("assetId", model.assetId().toString())
                .containsEntry("sourceId", (int) sourceId);
        Map<String, Object> customerField = fieldByName(detail, "customer");
        assertThat(customerField)
                .containsEntry("sourceColumnId", model.fieldIds().get("customer_name").toString())
                .containsEntry("sourceColumnName", "customer_name")
                .containsEntry("sourceColumnPhysicalName", "customer_name")
                .containsEntry("masked", false);

        ResponseEntity<Map<String, Object>> query = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(
                                fields.get("id"), fields.get("customer"),
                                fields.get("phone"), fields.get("note")),
                        "sort", List.of(mapOf("fieldId", fields.get("id"), "direction", "ASC")),
                        "page", 1,
                        "size", 10),
                adminToken);
        assertThat(query.getStatusCode()).as("model query: %s", query.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(columnNames(query)).containsExactly("id", "customer", "phone", "note");
        List<?> rows = listOf(query.getBody(), "rows");
        assertThat(rows).hasSize(5);
        assertRow(rows.get(0), 1, "Alice", "13800138000", "plain");
        assertRow(rows.get(2), 3, "C, \"quoted\"", "13700137000", "line1\nline2");

        // Filtering on a model field uses the subquery output column.
        ResponseEntity<Map<String, Object>> filtered = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(fields.get("id"), fields.get("customer")),
                        "filters", List.of(mapOf(
                                "fieldId", fields.get("customer"), "operator", "EQ", "value", "Alice"))),
                adminToken);
        assertThat(filtered.getStatusCode()).as("model filter: %s", filtered.getBody())
                .isEqualTo(HttpStatus.OK);
        List<?> filteredRows = listOf(filtered.getBody(), "rows");
        assertThat(filteredRows).hasSize(1);
        assertRow(filteredRows.get(0), 1, "Alice");

        ResponseEntity<byte[]> csv = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/export",
                mapOf("fields", List.of(fields.get("id"), fields.get("customer"))),
                adminToken);
        assertThat(csv.getStatusCode()).isEqualTo(HttpStatus.OK);
        String text = new String(csv.getBody(), StandardCharsets.UTF_8);
        assertThat(text).contains("id,customer");
        assertThat(text).contains("1,Alice");
        assertThat(text.lines().count()).isEqualTo(6L);

        // The query ran through the Phase 5 engine with the normal assessment.
        List<Map<String, Object>> audits = auditRows(jdbcTemplate, "test-admin", "QUERY", "success");
        assertThat(audits).isNotEmpty();
        assertThat(audits).anySatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "data_source")
                    .containsEntry("resource_id", String.valueOf(sourceId));
            assertThat((String) row.get("detail")).contains("rows=5");
        });
    }

    @Test
    void logicalModelDatasetAppliesPhysicalColumnAndModelFieldPolicies() {
        ModelFixture model = createCustomerLogicalModel();
        Map<String, UUID> fields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "model_sec_ds",
                "模型权限数据集",
                model.assetId(),
                List.of(
                        field("id", model.fieldIds().get("id")),
                        field("customer", model.fieldIds().get("customer_name")),
                        field("email", model.fieldIds().get("email")),
                        field("phone", model.fieldIds().get("phone")),
                        field("status", model.fieldIds().get("status"))),
                fields);
        RestrictedUser user = createRestrictedUser(
                "analytics:dataset:read", "analytics:dataset:query", "analytics:dataset:export");

        // Physical column policies inherited through the model field lineage.
        saveUserPolicy(user, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);
        saveUserPolicy(user, "COLUMN", customerColumns.get("email"), "EXPORT", "DENY", null);
        saveUserPolicy(user, "COLUMN", customerColumns.get("phone"), "QUERY", "MASK", "PARTIAL");
        saveUserPolicy(user, "COLUMN", customerColumns.get("phone"), "EXPORT", "MASK", "PARTIAL");
        // A policy on the model field itself (second path segment) also applies.
        saveUserPolicy(user, "COLUMN", model.fieldIds().get("status"), "QUERY", "DENY", null);

        // Detail: email hidden via physical column DENY, status hidden via the
        // model field DENY, phone marked as masked.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId, user.token());
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<String> visible = new ArrayList<>();
        for (Object entry : listOf(detail.getBody(), "fields")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> field = (Map<String, Object>) entry;
            String name = (String) field.get("name");
            visible.add(name);
            if ("phone".equals(name)) {
                assertThat(field).containsEntry("masked", true).containsEntry("maskType", "PARTIAL");
            }
            if ("customer".equals(name)) {
                assertThat(field).containsEntry("masked", false);
            }
        }
        assertThat(visible).contains("id", "customer", "phone").doesNotContain("email", "status");

        // Querying through the model is rejected for the physical-denied field.
        ResponseEntity<Map<String, Object>> deniedEmail = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf("fields", List.of(fields.get("id"), fields.get("email"))),
                user.token());
        AnalyticsTestSupport.assertError(deniedEmail, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedEmail.getBody().get("message"))
                .contains(model.fieldIds().get("email").toString());

        // A DENY on the model field itself is enforced as well.
        ResponseEntity<Map<String, Object>> deniedStatus = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf("fields", List.of(fields.get("id"), fields.get("status"))),
                user.token());
        AnalyticsTestSupport.assertError(deniedStatus, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedStatus.getBody().get("message"))
                .contains(model.fieldIds().get("status").toString());

        ResponseEntity<Map<String, Object>> allowed = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(fields.get("id"), fields.get("customer"), fields.get("phone")),
                        "sort", List.of(mapOf("fieldId", fields.get("id"), "direction", "ASC"))),
                user.token());
        assertThat(allowed.getStatusCode()).as("allowed model query: %s", allowed.getBody())
                .isEqualTo(HttpStatus.OK);
        List<?> rows = listOf(allowed.getBody(), "rows");
        assertThat(rows).hasSize(5);
        assertRow(rows.get(0), 1, "Alice", "1*********0");
        assertRow(rows.get(1), 2, "Bob", "1*********0");
        // Dave has no phone number: masking keeps NULL as NULL.
        assertRow(rows.get(3), 4, "Dave", null);

        // CSV export is masked and honors the EXPORT action DENY.
        ResponseEntity<byte[]> maskedCsv = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/export",
                mapOf("fields", List.of(fields.get("id"), fields.get("customer"), fields.get("phone"))),
                user.token());
        assertThat(maskedCsv.getStatusCode()).isEqualTo(HttpStatus.OK);
        String maskedText = new String(maskedCsv.getBody(), StandardCharsets.UTF_8);
        assertThat(maskedText).contains("1*********0").doesNotContain("13800138000");
        ResponseEntity<byte[]> deniedCsv = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/export",
                mapOf("fields", List.of(fields.get("id"), fields.get("email"))),
                user.token());
        assertThat(deniedCsv.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(new String(deniedCsv.getBody(), StandardCharsets.UTF_8)).contains("forbidden");

        // email query, status query and the denied export.
        assertThat(auditRows(jdbcTemplate, user.username(), "POLICY_DENY", "denied")).hasSize(3);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from audit_log where actor = ? and action = 'POLICY_MASK'",
                Long.class,
                user.username())).isGreaterThanOrEqualTo(2L);
    }

    @Test
    void wideTableDatasetQueriesMaterializedTargetAndEnforcesBothPhysicalPaths() throws Exception {
        String targetTable = "wide_customers_" + UUID.randomUUID().toString().substring(0, 8);
        WideFixture wide = createMaterializedCustomerWideTable(targetTable);
        Map<String, UUID> fields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "wide_ds",
                "宽表数据集",
                wide.assetId(),
                List.of(
                        field("id", wide.fieldIds().get("id")),
                        field("customer", wide.fieldIds().get("customer_name")),
                        field("email", wide.fieldIds().get("email")),
                        field("phone", wide.fieldIds().get("phone"))),
                fields);

        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody())
                .containsEntry("assetType", "WIDE_TABLE")
                .containsEntry("assetId", wide.assetId().toString())
                .containsEntry("sourceId", (int) sourceId);
        assertThat(fieldByName(detail, "customer"))
                .containsEntry("sourceColumnName", "customer_name")
                .containsEntry("sourceColumnPhysicalName", "customer_name");

        ResponseEntity<Map<String, Object>> adminQuery = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(
                                fields.get("id"), fields.get("customer"),
                                fields.get("email"), fields.get("phone")),
                        "sort", List.of(mapOf("fieldId", fields.get("id"), "direction", "ASC"))),
                adminToken);
        assertThat(adminQuery.getStatusCode()).as("wide query: %s", adminQuery.getBody())
                .isEqualTo(HttpStatus.OK);
        List<?> adminRows = listOf(adminQuery.getBody(), "rows");
        assertThat(adminRows).hasSize(5);
        assertRow(adminRows.get(0), 1, "Alice", "alice@example.com", "13800138000");

        RestrictedUser user = createRestrictedUser(
                "analytics:dataset:read", "analytics:dataset:query", "analytics:dataset:export");
        // Lineage path: DENY on the source physical email column.
        saveUserPolicy(user, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);
        saveUserPolicy(user, "COLUMN", customerColumns.get("email"), "EXPORT", "DENY", null);
        // Materialized path: DENY on the target physical phone column.
        UUID targetPhoneColumn = materializedColumnId(wide.materializedAssetId(), "phone");
        saveUserPolicy(user, "COLUMN", targetPhoneColumn, "QUERY", "DENY", null);
        // Lineage path MASK on the source physical name column.
        saveUserPolicy(user, "COLUMN", customerColumns.get("name"), "QUERY", "MASK", "PARTIAL");
        saveUserPolicy(user, "COLUMN", customerColumns.get("name"), "EXPORT", "MASK", "PARTIAL");

        ResponseEntity<Map<String, Object>> userDetail = get(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId, user.token());
        assertThat(userDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<String> visible = new ArrayList<>();
        for (Object entry : listOf(userDetail.getBody(), "fields")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> field = (Map<String, Object>) entry;
            visible.add((String) field.get("name"));
            if ("customer".equals(field.get("name"))) {
                assertThat(field).containsEntry("masked", true).containsEntry("maskType", "PARTIAL");
            }
        }
        assertThat(visible).containsExactly("id", "customer");

        ResponseEntity<Map<String, Object>> allowed = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(fields.get("id"), fields.get("customer")),
                        "sort", List.of(mapOf("fieldId", fields.get("id"), "direction", "ASC"))),
                user.token());
        assertThat(allowed.getStatusCode()).as("masked wide query: %s", allowed.getBody())
                .isEqualTo(HttpStatus.OK);
        List<?> rows = listOf(allowed.getBody(), "rows");
        assertThat(rows).hasSize(5);
        assertRow(rows.get(0), 1, "A***e");

        // Filtering on the masked field still works on the raw value.
        ResponseEntity<Map<String, Object>> filtered = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(fields.get("id"), fields.get("customer")),
                        "filters", List.of(mapOf(
                                "fieldId", fields.get("customer"), "operator", "EQ", "value", "Alice"))),
                user.token());
        assertThat(filtered.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<?> filteredRows = listOf(filtered.getBody(), "rows");
        assertThat(filteredRows).hasSize(1);
        assertRow(filteredRows.get(0), 1, "A***e");

        // Source lineage DENY on email.
        ResponseEntity<Map<String, Object>> deniedEmail = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf("fields", List.of(fields.get("id"), fields.get("email"))),
                user.token());
        AnalyticsTestSupport.assertError(deniedEmail, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedEmail.getBody().get("message"))
                .contains(wide.fieldIds().get("email").toString());

        // Materialized target column DENY on phone.
        ResponseEntity<Map<String, Object>> deniedPhone = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf("fields", List.of(fields.get("id"), fields.get("phone"))),
                user.token());
        AnalyticsTestSupport.assertError(deniedPhone, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedPhone.getBody().get("message"))
                .contains(wide.fieldIds().get("phone").toString());

        // CSV export applies the same lineage mask and DENY.
        ResponseEntity<byte[]> maskedCsv = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/export",
                mapOf("fields", List.of(fields.get("id"), fields.get("customer"))),
                user.token());
        assertThat(maskedCsv.getStatusCode()).isEqualTo(HttpStatus.OK);
        String maskedText = new String(maskedCsv.getBody(), StandardCharsets.UTF_8);
        assertThat(maskedText).contains("A***e").doesNotContain("Alice");
        ResponseEntity<byte[]> deniedCsv = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/export",
                mapOf("fields", List.of(fields.get("id"), fields.get("email"))),
                user.token());
        assertThat(deniedCsv.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void wideTableDatasetFollowsCurrentMaterializedAssetAfterRebuild() throws Exception {
        String firstTarget = "wide_first_" + UUID.randomUUID().toString().substring(0, 8);
        WideFixture first = createMaterializedCustomerWideTable(firstTarget);
        Map<String, UUID> fields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "wide_dynamic_ds",
                "宽表动态物化数据集",
                first.assetId(),
                List.of(
                        field("id", first.fieldIds().get("id")),
                        field("customer", first.fieldIds().get("customer_name"))),
                fields);

        // Add a row and rebuild to a DIFFERENT target table; the dataset base
        // (wide table asset) now resolves through the new materialized asset.
        jdbcTemplate.update("insert into analytics_sample.customers"
                + " (id, name, phone, email, balance, status, note)"
                + " values (6, 'Frank', '13500135000', 'frank@example.com', 1.00, 'active', 'new')");
        String secondTarget = "wide_second_" + UUID.randomUUID().toString().substring(0, 8);
        ResponseEntity<Map<String, Object>> updated = AnalyticsTestSupport.put(
                restTemplate,
                "/api/v1/governance/models/" + first.assetId(),
                mapOf("targetTableName", secondTarget),
                adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        UUID secondRun = triggerBuild(first.assetId());
        assertThat(awaitBuild(first.assetId(), secondRun)).containsEntry("status", "SUCCEEDED");
        UUID secondMaterialized = jdbcTemplate.queryForObject(
                "select materialized_asset_id from gov_asset where id = ?", UUID.class, first.assetId());
        assertThat(secondMaterialized).isNotNull().isNotEqualTo(first.materializedAssetId());

        ResponseEntity<Map<String, Object>> query = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(fields.get("id"), fields.get("customer")),
                        "sort", List.of(mapOf("fieldId", fields.get("id"), "direction", "ASC"))),
                adminToken);
        assertThat(query.getStatusCode()).as("dynamic wide query: %s", query.getBody())
                .isEqualTo(HttpStatus.OK);
        List<?> rows = listOf(query.getBody(), "rows");
        assertThat(rows).hasSize(6);
        assertRow(rows.get(5), 6, "Frank");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from " + MODEL_TARGET_SCHEMA + "." + secondTarget, Long.class))
                .isEqualTo(6L);
    }

    @Test
    void logicalModelDatasetFollowsExecutionSourceChange() {
        ModelFixture model = createCustomerLogicalModel();
        Map<String, UUID> fields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "model_source_ds",
                "模型执行源变更数据集",
                model.assetId(),
                List.of(
                        field("id", model.fieldIds().get("id")),
                        field("customer", model.fieldIds().get("customer_name"))),
                fields);

        long secondSource = createSecondRealSource();
        ResponseEntity<Map<String, Object>> updated = AnalyticsTestSupport.put(
                restTemplate,
                "/api/v1/governance/models/" + model.assetId(),
                mapOf("executionSourceId", secondSource),
                adminToken);
        assertThat(updated.getStatusCode()).as("change execution source: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("executionSourceId", (int) secondSource);
        String secondSourceName = jdbcTemplate.queryForObject(
                "select name from gov_data_source where id = ?", String.class, secondSource);

        // The existing dataset is not permanently broken: detail and list
        // report the dynamically resolved source, and the query executes on it.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody())
                .containsEntry("assetType", "LOGICAL_MODEL")
                .containsEntry("sourceId", (int) secondSource)
                .containsEntry("sourceName", secondSourceName);
        Map<String, Object> listItem = datasetListItem(datasetId);
        assertThat(listItem)
                .containsEntry("sourceId", (int) secondSource)
                .containsEntry("sourceName", secondSourceName);

        ResponseEntity<Map<String, Object>> query = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(fields.get("id"), fields.get("customer")),
                        "sort", List.of(mapOf("fieldId", fields.get("id"), "direction", "ASC")),
                        "page", 1,
                        "size", 10),
                adminToken);
        assertThat(query.getStatusCode()).as("query after source change: %s", query.getBody())
                .isEqualTo(HttpStatus.OK);
        List<?> rows = listOf(query.getBody(), "rows");
        assertThat(rows).hasSize(5);
        assertRow(rows.get(0), 1, "Alice");
        // The engine audit proves the query really executed on the new source.
        List<Map<String, Object>> audits = auditRows(jdbcTemplate, "test-admin", "QUERY", "success");
        assertThat(audits).anySatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "data_source")
                    .containsEntry("resource_id", String.valueOf(secondSource));
            assertThat((String) row.get("detail")).contains("rows=5");
        });
    }

    @Test
    void wideTableDatasetFollowsTargetSourceChange() throws Exception {
        String firstTable = "wide_src_one_" + UUID.randomUUID().toString().substring(0, 8);
        String secondTable = "wide_src_two_" + UUID.randomUUID().toString().substring(0, 8);
        WideFixture wide = createMaterializedCustomerWideTable(firstTable);
        Map<String, UUID> fields = new LinkedHashMap<>();
        UUID datasetId = createDataset(
                "wide_source_ds",
                "宽表目标源变更数据集",
                wide.assetId(),
                List.of(
                        field("id", wide.fieldIds().get("id")),
                        field("customer", wide.fieldIds().get("customer_name"))),
                fields);

        long secondSource = createSecondRealSource();
        ResponseEntity<Map<String, Object>> updated = AnalyticsTestSupport.put(
                restTemplate,
                "/api/v1/governance/models/" + wide.assetId(),
                mapOf("targetSourceId", secondSource, "targetTableName", secondTable),
                adminToken);
        assertThat(updated.getStatusCode()).as("change target source: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("targetSourceId", (int) secondSource)
                .containsEntry("targetTableName", secondTable);

        UUID runId = triggerBuild(wide.assetId());
        assertThat(awaitBuild(wide.assetId(), runId)).containsEntry("status", "SUCCEEDED");
        UUID secondMaterialized = jdbcTemplate.queryForObject(
                "select materialized_asset_id from gov_asset where id = ?", UUID.class, wide.assetId());
        assertThat(secondMaterialized).isNotNull().isNotEqualTo(wide.materializedAssetId());
        assertThat(jdbcTemplate.queryForObject(
                "select source_id from gov_asset where id = ?", Long.class, secondMaterialized))
                .isEqualTo(secondSource);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from " + MODEL_TARGET_SCHEMA + "." + secondTable, Long.class))
                .isEqualTo(5L);

        String secondSourceName = jdbcTemplate.queryForObject(
                "select name from gov_data_source where id = ?", String.class, secondSource);
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody())
                .containsEntry("assetType", "WIDE_TABLE")
                .containsEntry("sourceId", (int) secondSource)
                .containsEntry("sourceName", secondSourceName);
        assertThat(datasetListItem(datasetId))
                .containsEntry("sourceId", (int) secondSource)
                .containsEntry("sourceName", secondSourceName);

        ResponseEntity<Map<String, Object>> query = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(fields.get("id"), fields.get("customer")),
                        "sort", List.of(mapOf("fieldId", fields.get("id"), "direction", "ASC"))),
                adminToken);
        assertThat(query.getStatusCode()).as("wide query after target source change: %s", query.getBody())
                .isEqualTo(HttpStatus.OK);
        List<?> rows = listOf(query.getBody(), "rows");
        assertThat(rows).hasSize(5);
        assertRow(rows.get(0), 1, "Alice");
        List<Map<String, Object>> audits = auditRows(jdbcTemplate, "test-admin", "QUERY", "success");
        assertThat(audits).anySatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "data_source")
                    .containsEntry("resource_id", String.valueOf(secondSource));
            assertThat((String) row.get("detail")).contains("rows=5");
        });
    }

    private Map<String, Object> datasetListItem(UUID datasetId) {
        ResponseEntity<Map<String, Object>> list = get(
                restTemplate, "/api/v1/analytics/datasets?page=1&size=200", adminToken);
        assertThat(list.getStatusCode()).as("dataset list: %s", list.getBody()).isEqualTo(HttpStatus.OK);
        return AnalyticsTestSupport.items(list).stream()
                .filter(item -> datasetId.toString().equals(item.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("dataset " + datasetId + " not in list"));
    }

    private static Map<String, Object> fieldByName(ResponseEntity<Map<String, Object>> response, String name) {
        for (Object entry : listOf(response.getBody(), "fields")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> field = (Map<String, Object>) entry;
            if (name.equals(field.get("name"))) {
                return field;
            }
        }
        throw new AssertionError("field " + name + " not found in " + response.getBody());
    }

    private static List<String> columnNames(ResponseEntity<Map<String, Object>> response) {
        List<String> names = new ArrayList<>();
        for (Object entry : listOf(response.getBody(), "columns")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> column = (Map<String, Object>) entry;
            names.add((String) column.get("name"));
        }
        return names;
    }
}
