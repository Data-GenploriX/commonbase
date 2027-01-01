package io.github.datagenplorix.commonbase.analytics.dataset;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.delete;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.insertLogicalAsset;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.items;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.stringOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.total;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.uuidOf;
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
import io.github.datagenplorix.commonbase.analytics.query.AnalyticsIntegrationTestBase;

/**
 * Phase 6A dataset CRUD: list/detail shape, base type restrictions
 * (PHYSICAL_TABLE/PHYSICAL_VIEW; Phase 7 also accepts executable logical
 * models and materialized wide tables, unbound/unmaterialized definitions are
 * rejected), field
 * validation and stable UUIDs, update semantics, delete protection and audit.
 */
class DatasetApiIntegrationTest extends AnalyticsIntegrationTestBase {

    @Test
    void listAndDetailReturnAssetInfoAndStableFields() {
        ResponseEntity<Map<String, Object>> list = get(
                restTemplate, "/api/v1/analytics/datasets?keyword=Customers&page=1&size=20", adminToken);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(list)).isGreaterThanOrEqualTo(1);
        Map<String, Object> item = items(list).stream()
                .filter(entry -> customersDatasetId.toString().equals(entry.get("id")))
                .findFirst()
                .orElseThrow();
        assertThat(item)
                .containsEntry("assetId", customersAssetId.toString())
                .containsEntry("assetType", "PHYSICAL_TABLE")
                .containsEntry("assetName", "customers")
                .containsEntry("enabled", true);
        assertThat(((Number) item.get("sourceId")).longValue()).isEqualTo(sourceId);
        assertThat(item.get("code")).isInstanceOf(String.class);
        assertThat(item.get("assetCode")).isInstanceOf(String.class);
        assertThat(item.get("sourceName")).isInstanceOf(String.class);
        assertThat(((Number) item.get("fieldCount")).longValue()).isEqualTo(7L);
        assertThat(item.get("createdAt")).isNotNull();

        ResponseEntity<Map<String, Object>> empty = get(
                restTemplate, "/api/v1/analytics/datasets?keyword=no-such-dataset-" + UUID.randomUUID(),
                adminToken);
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(empty)).isEmpty();
        assertThat(total(empty)).isZero();

        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody())
                .containsEntry("id", customersDatasetId.toString())
                .containsEntry("assetId", customersAssetId.toString())
                .containsEntry("assetType", "PHYSICAL_TABLE")
                .containsEntry("enabled", true);
        assertThat(((Number) detail.getBody().get("sourceId")).longValue()).isEqualTo(sourceId);
        List<?> fields = listOf(detail.getBody(), "fields");
        assertThat(fields).hasSize(7);
        List<String> names = new ArrayList<>();
        for (Object entry : fields) {
            Map<String, Object> field = asMap(entry);
            names.add((String) field.get("name"));
            assertThat(field.get("sourceColumnId")).isInstanceOf(String.class);
            assertThat(field.get("sourceColumnName")).isInstanceOf(String.class);
            assertThat(field.get("sourceColumnPhysicalName")).isInstanceOf(String.class);
            assertThat(field).containsEntry("masked", false);
            assertThat(field.get("maskType")).isNull();
        }
        assertThat(names).containsExactly(
                "id", "customer_name", "phone", "email", "balance", "status", "note");
        Map<String, Object> customerName = asMap(fields.get(1));
        assertThat(customerName)
                .containsEntry("id", customerFields.get("customer_name").toString())
                .containsEntry("sourceColumnId", customerColumns.get("name").toString())
                .containsEntry("sourceColumnName", "name")
                .containsEntry("sourceColumnPhysicalName", "name")
                .containsEntry("ordinalPosition", 2);

        ResponseEntity<Map<String, Object>> missing = get(
                restTemplate, "/api/v1/analytics/datasets/" + UUID.randomUUID(), adminToken);
        assertError(missing, HttpStatus.NOT_FOUND, "not_found");
    }

    @Test
    void rejectsUnexecutableLogicalModelsAndUnmaterializedWideTablesAsBase() {
        UUID logicalModel = insertLogicalAsset(
                jdbcTemplate, "LOGICAL_MODEL", "ana-logical", "Orders logical model");
        UUID wideTable = insertLogicalAsset(
                jdbcTemplate, "WIDE_TABLE", "ana-wide", "Orders wide table");
        extraAssets.add(logicalModel);
        extraAssets.add(wideTable);

        // Phase 7: a logical model without executionSourceId/definitionSql and a
        // wide table that has never been materialized are still not executable.
        ResponseEntity<Map<String, Object>> logical = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("bad_base"),
                        "name", "Bad logical base",
                        "assetId", logicalModel,
                        "fields", List.of(field("x", UUID.randomUUID()))),
                adminToken);
        assertError(logical, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) logical.getBody().get("message"))
                .contains("logical model")
                .contains("executionSourceId");

        ResponseEntity<Map<String, Object>> wide = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("bad_base"),
                        "name", "Bad wide base",
                        "assetId", wideTable,
                        "fields", List.of(field("x", UUID.randomUUID()))),
                adminToken);
        assertError(wide, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) wide.getBody().get("message"))
                .contains("wide table")
                .contains("not materialized");

        assertThat(count("select count(*) from ana_dataset where asset_id in (?, ?)", logicalModel, wideTable))
                .isZero();
    }

    @Test
    void createsDatasetForPhysicalView() {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("contacts_view_ds"),
                        "name", "Contacts view",
                        "assetId", contactsViewAssetId,
                        "enabled", true,
                        "fields", List.of(
                                field("id", viewColumns.get("id")),
                                field("name", viewColumns.get("name")),
                                field("email", viewColumns.get("email")))),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).containsEntry("assetType", "PHYSICAL_VIEW");
        assertThat(listOf(created.getBody(), "fields")).hasSize(3);
        UUID datasetId = uuidOf(created, "id");
        datasetIds.add(datasetId);
        assertThat(count(
                "select count(*) from audit_log where actor = 'test-admin' and action = 'ANA_DATASET_CREATE' "
                        + "and result = 'success' and resource_type = 'dataset' and resource_id = ?",
                datasetId.toString())).isEqualTo(1L);
    }

    @Test
    void validatesCodeAssetFieldsAndDuplicates() {
        // Unknown asset.
        assertError(post(restTemplate, "/api/v1/analytics/datasets", mapOf(
                "code", unique("unknown_asset"),
                "name", "X",
                "assetId", UUID.randomUUID(),
                "fields", List.of(field("x", customerColumns.get("id")))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Invalid code.
        assertError(post(restTemplate, "/api/v1/analytics/datasets", mapOf(
                "code", " bad code!",
                "name", "X",
                "assetId", customersAssetId,
                "fields", List.of(field("x", customerColumns.get("id")))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Missing fields.
        assertError(post(restTemplate, "/api/v1/analytics/datasets", mapOf(
                "code", unique("no_fields"),
                "name", "X",
                "assetId", customersAssetId,
                "fields", List.of()), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Column from another asset.
        ResponseEntity<Map<String, Object>> foreignColumn = post(
                restTemplate, "/api/v1/analytics/datasets", mapOf(
                        "code", unique("foreign_col"),
                        "name", "X",
                        "assetId", customersAssetId,
                        "fields", List.of(field("x", orderColumns.get("id")))), adminToken);
        assertError(foreignColumn, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) foreignColumn.getBody().get("message")).contains("sourceColumnId");

        // Unknown column.
        assertError(post(restTemplate, "/api/v1/analytics/datasets", mapOf(
                "code", unique("unknown_col"),
                "name", "X",
                "assetId", customersAssetId,
                "fields", List.of(field("x", UUID.randomUUID()))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Inactive governance column.
        UUID inactiveColumn = AnalyticsTestSupport.insertColumn(
                jdbcTemplate, customersAssetId, "legacy_col", "legacy_col", "TEXT", 99, false);
        ResponseEntity<Map<String, Object>> inactive = post(
                restTemplate, "/api/v1/analytics/datasets", mapOf(
                        "code", unique("inactive_col"),
                        "name", "X",
                        "assetId", customersAssetId,
                        "fields", List.of(field("legacy", inactiveColumn))), adminToken);
        assertError(inactive, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) inactive.getBody().get("message")).contains("inactive");

        // Duplicate field names (case-insensitive).
        assertError(post(restTemplate, "/api/v1/analytics/datasets", mapOf(
                "code", unique("dup_fields"),
                "name", "X",
                "assetId", customersAssetId,
                "fields", List.of(
                        field("Code", customerColumns.get("id")),
                        field("code", customerColumns.get("name")))), adminToken),
                HttpStatus.CONFLICT, "conflict");

        // Duplicate dataset code.
        String existingCode = stringOf(
                get(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, adminToken), "code");
        ResponseEntity<Map<String, Object>> duplicate = post(
                restTemplate, "/api/v1/analytics/datasets", mapOf(
                        "code", existingCode,
                        "name", "Duplicate",
                        "assetId", customersAssetId,
                        "fields", List.of(field("id", customerColumns.get("id")))), adminToken);
        assertError(duplicate, HttpStatus.CONFLICT, "conflict");
        assertThat((String) duplicate.getBody().get("message")).contains("already exists");
    }

    @Test
    void updateRetainsFieldIdsAndSupportsRenameSwap() {
        UUID idField = customerFields.get("id");
        UUID nameField = customerFields.get("customer_name");
        UUID statusField = customerFields.get("status");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "Customers renamed");
        body.put("description", "");
        body.put("enabled", true);
        body.put("fields", List.of(
                mapOf("id", idField, "name", "id", "sourceColumnId", customerColumns.get("id")),
                mapOf("id", nameField, "name", "name", "sourceColumnId", customerColumns.get("name")),
                mapOf("id", statusField, "name", "status", "sourceColumnId", customerColumns.get("status")),
                mapOf("name", "email_copy", "sourceColumnId", customerColumns.get("email"))));

        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, body, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("name", "Customers renamed")
                .containsEntry("enabled", true);
        assertThat(updated.getBody().get("description")).isNull();
        assertThat(((Number) updated.getBody().get("fieldCount")).longValue()).isEqualTo(4L);
        Map<String, UUID> after = fieldsByName(updated.getBody());
        assertThat(after)
                .containsEntry("id", idField)
                .containsEntry("name", nameField)
                .containsEntry("status", statusField)
                .containsKey("email_copy");
        assertThat(after.get("email_copy")).isNotIn(idField, nameField, statusField);
        assertThat(after).doesNotContainKeys("customer_name", "phone", "email", "balance", "note");

        // Removed fields are really deleted, kept rows keep their UUIDs.
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from ana_dataset_field where dataset_id = ? and id = ?",
                customersDatasetId, nameField)).isEqualTo(1L);
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from ana_dataset_field where dataset_id = ? and name = 'phone'",
                customersDatasetId)).isZero();

        // Swap two names in place: the temporary rename must avoid a unique
        // constraint collision on (dataset_id, name).
        Map<String, Object> swap = new LinkedHashMap<>();
        swap.put("fields", List.of(
                mapOf("id", idField, "name", "identifier", "sourceColumnId", customerColumns.get("id")),
                mapOf("id", nameField, "name", "id", "sourceColumnId", customerColumns.get("name")),
                mapOf("id", statusField, "name", "status", "sourceColumnId", customerColumns.get("status")),
                mapOf("id", after.get("email_copy"), "name", "email", "sourceColumnId", customerColumns.get("email"))));
        ResponseEntity<Map<String, Object>> swapped = put(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, swap, adminToken);
        assertThat(swapped.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fieldsByName(swapped.getBody()))
                .containsEntry("identifier", idField)
                .containsEntry("id", nameField)
                .containsEntry("status", statusField)
                .containsEntry("email", after.get("email_copy"));

        // Invalid field updates.
        assertError(put(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("fields", List.of(mapOf("id", UUID.randomUUID(), "name", "ghost",
                        "sourceColumnId", customerColumns.get("id")))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("fields", List.of()), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("fields", List.of(
                        mapOf("id", idField, "name", "identifier", "sourceColumnId", orderColumns.get("id")))),
                adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("fields", List.of(
                        mapOf("id", idField, "name", "Same", "sourceColumnId", customerColumns.get("id")),
                        mapOf("id", nameField, "name", "same", "sourceColumnId", customerColumns.get("name")))),
                adminToken),
                HttpStatus.CONFLICT, "conflict");
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from audit_log where actor = 'test-admin' and action = 'ANA_DATASET_UPDATE' "
                        + "and result = 'success' and resource_type = 'dataset' and resource_id = ?",
                customersDatasetId.toString())).isGreaterThanOrEqualTo(2L);
    }

    @Test
    void cubeReferencesBlockFieldAndDatasetDeletion() {
        UUID fieldId = customerFields.get("status");
        UUID cubeId = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into ana_cube (id, code, name, dataset_id, enabled, created_by, updated_by) "
                        + "values (?, ?, ?, ?, true, 'analytics-test', 'analytics-test')",
                cubeId, unique("cube"), "Blocking cube", customersDatasetId);
        UUID dimensionId = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into ana_cube_dimension (id, cube_id, field_id, name, ordinal_position) "
                        + "values (?, ?, ?, ?, 1)",
                dimensionId, cubeId, fieldId, "status_dim");

        // A Cube-referenced field may be renamed but must not be remapped to
        // another physical column.
        List<Map<String, Object>> remap = customerFieldRequests();
        replaceField(remap, fieldId, "status", customerColumns.get("note"));
        ResponseEntity<Map<String, Object>> remapped = put(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("fields", remap), adminToken);
        assertError(remapped, HttpStatus.CONFLICT, "conflict");
        assertThat((String) remapped.getBody().get("message"))
                .contains("sourceColumnId cannot be changed")
                .contains("status");
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from ana_dataset_field "
                        + "where dataset_id = ? and id = ? and source_column_id = ?",
                customersDatasetId, fieldId, customerColumns.get("status"))).isEqualTo(1L);

        List<Map<String, Object>> renamed = customerFieldRequests();
        replaceField(renamed, fieldId, "status_renamed", customerColumns.get("status"));
        ResponseEntity<Map<String, Object>> renameResponse = put(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("fields", renamed), adminToken);
        assertThat(renameResponse.getStatusCode())
                .as("rename cube-referenced field: %s", renameResponse.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(fieldsByName(renameResponse.getBody())).containsEntry("status_renamed", fieldId);
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from ana_dataset_field "
                        + "where dataset_id = ? and id = ? and source_column_id = ?",
                customersDatasetId, fieldId, customerColumns.get("status"))).isEqualTo(1L);

        Map<String, Object> removingField = new LinkedHashMap<>();
        removingField.put("fields", List.of(
                mapOf("id", customerFields.get("id"), "name", "id", "sourceColumnId", customerColumns.get("id")),
                mapOf("id", customerFields.get("customer_name"), "name", "customer_name",
                        "sourceColumnId", customerColumns.get("name"))));
        ResponseEntity<Map<String, Object>> removed = put(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, removingField, adminToken);
        assertError(removed, HttpStatus.CONFLICT, "conflict");
        assertThat((String) removed.getBody().get("message"))
                .contains("referenced by a cube")
                .contains("status");

        // The rejected update rolled back: the field is still there.
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from ana_dataset_field where dataset_id = ? and id = ?",
                customersDatasetId, fieldId)).isEqualTo(1L);

        ResponseEntity<String> blocked = delete(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, adminToken);
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody()).contains("referenced by cube");

        jdbcTemplate.update("delete from ana_cube_dimension where cube_id = ?", cubeId);
        jdbcTemplate.update("delete from ana_cube where id = ?", cubeId);

        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertError(get(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, adminToken),
                HttpStatus.NOT_FOUND, "not_found");
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from audit_log where actor = 'test-admin' and action = 'ANA_DATASET_DELETE' "
                        + "and result = 'success' and resource_type = 'dataset' and resource_id = ?",
                customersDatasetId.toString())).isEqualTo(1L);
    }

    @Test
    void accessRequiresAuthenticationAndMethodAuthorities() {
        ResponseEntity<Map<String, Object>> anonymous = get(
                restTemplate, "/api/v1/analytics/datasets", null);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        RestrictedUser reader = createRestrictedUser("analytics:dataset:read");
        assertThat(get(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, reader.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/analytics/datasets", reader.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertError(post(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                mapOf("fields", List.of(customerFields.get("id"))), reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId + "/export",
                mapOf("fields", List.of(customerFields.get("id"))), reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(put(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("name", "Nope"), reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertThat(delete(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, reader.token())
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertError(post(restTemplate, "/api/v1/analytics/datasets", mapOf(
                "code", unique("denied"),
                "name", "Denied",
                "assetId", customersAssetId,
                "fields", List.of(field("id", customerColumns.get("id")))), reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");

        // Query-only authority can run a query but cannot read the dataset
        // detail or export.
        RestrictedUser querier = createRestrictedUser("analytics:dataset:query");
        assertThat(post(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId + "/query",
                mapOf("fields", List.of(customerFields.get("id"))), querier.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId, querier.token())
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(restTemplate, "/api/v1/analytics/datasets/" + customersDatasetId + "/export",
                mapOf("fields", List.of(customerFields.get("id"))), querier.token())
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void restrictedUserCannotSyncFieldsWhenAnExistingFieldIsHidden() {
        RestrictedUser user = createRestrictedUser(
                "analytics:dataset:update", "analytics:dataset:read");
        saveUserPolicy(user, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);

        // Metadata-only updates remain possible for the restricted user.
        ResponseEntity<Map<String, Object>> metadata = put(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("name", "Customers maintained", "description", "metadata only"),
                user.token());
        assertThat(metadata.getStatusCode()).as("metadata update: %s", metadata.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(metadata.getBody()).containsEntry("name", "Customers maintained");
        assertThat(metadata.getBody()).containsEntry("description", "metadata only");
        assertThat(listOf(metadata.getBody(), "fields")).hasSize(6);

        // Any fields sync is rejected as a whole when an existing field is
        // hidden from the current user (even if the request keeps that field).
        ResponseEntity<Map<String, Object>> rejected = put(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("fields", customerFieldRequests()),
                user.token());
        assertError(rejected, HttpStatus.CONFLICT, "conflict");
        assertThat((String) rejected.getBody().get("message"))
                .contains("fields sync rejected")
                .contains("email")
                .contains("QUERY DENY");

        // An attempt to delete the hidden field is rejected by the same guard.
        List<Map<String, Object>> withoutEmail = new ArrayList<>(customerFieldRequests());
        withoutEmail.removeIf(entry -> "email".equals(entry.get("name")));
        ResponseEntity<Map<String, Object>> deleteHidden = put(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("fields", withoutEmail),
                user.token());
        assertError(deleteHidden, HttpStatus.CONFLICT, "conflict");
        assertThat((String) deleteHidden.getBody().get("message")).contains("email");

        // The rejected attempts changed nothing and wrote no update audit row.
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate, "select count(*) from ana_dataset_field where dataset_id = ?",
                customersDatasetId)).isEqualTo(7L);
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from audit_log where actor = ? and action = 'ANA_DATASET_UPDATE' "
                        + "and result = 'success' and resource_type = 'dataset' and resource_id = ?",
                user.username(), customersDatasetId.toString())).isEqualTo(1L);
        String detail = jdbcTemplate.queryForObject(
                "select detail from audit_log where actor = ? and action = 'ANA_DATASET_UPDATE' "
                        + "and result = 'success' and resource_type = 'dataset' and resource_id = ? "
                        + "order by id desc limit 1",
                String.class,
                user.username(),
                customersDatasetId.toString());
        assertThat(detail)
                .contains("fieldAddedCount=0")
                .contains("fieldUpdatedCount=0")
                .contains("fieldRemovedCount=0");
    }

    @Test
    void fieldSyncAuditRecordsAddedUpdatedAndRemovedFieldRefs() {
        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(fieldWithId("id", customerFields.get("id"), customerColumns.get("id")));
        fields.add(fieldWithId(
                "customer_name_v2", customerFields.get("customer_name"), customerColumns.get("name")));
        fields.add(fieldWithId("phone", customerFields.get("phone"), customerColumns.get("phone")));
        fields.add(fieldWithId("status", customerFields.get("status"), customerColumns.get("status")));
        fields.add(fieldWithId("note", customerFields.get("note"), customerColumns.get("note")));
        fields.add(field("email_copy", customerColumns.get("email")));

        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId,
                mapOf("fields", fields),
                adminToken);
        assertThat(updated.getStatusCode()).as("update fields: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        UUID newFieldId = fieldsByName(updated.getBody()).get("email_copy");
        assertThat(newFieldId).isNotNull();

        String detail = jdbcTemplate.queryForObject(
                "select detail from audit_log where actor = 'test-admin' and action = 'ANA_DATASET_UPDATE' "
                        + "and result = 'success' and resource_type = 'dataset' and resource_id = ? "
                        + "order by id desc limit 1",
                String.class,
                customersDatasetId.toString());
        assertThat(detail)
                .contains("fieldAddedCount=1")
                .contains("fieldUpdatedCount=1")
                .contains("fieldRemovedCount=2")
                .contains("fieldAdded=" + newFieldId + ":" + customerColumns.get("email"))
                .contains("fieldUpdated=" + customerFields.get("customer_name") + ":"
                        + customerColumns.get("name"))
                .contains("fieldRemoved=" + customerFields.get("email") + ":"
                        + customerColumns.get("email") + ","
                        + customerFields.get("balance") + ":" + customerColumns.get("balance"));
        assertThat(detail.length()).isLessThanOrEqualTo(1000);
    }

    @Test
    void fieldAliasesAreLimitedTo63Utf8Bytes() {
        String tooLong = "a".repeat(64);
        ResponseEntity<Map<String, Object>> rejected = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("long_alias"),
                        "name", "Long alias",
                        "assetId", customersAssetId,
                        "fields", List.of(mapOf(
                                "name", tooLong,
                                "sourceColumnId", customerColumns.get("id")))),
                adminToken);
        assertError(rejected, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) rejected.getBody().get("message")).contains("63 UTF-8 bytes");

        String multibyteTooLong = "中".repeat(22); // 66 UTF-8 bytes
        ResponseEntity<Map<String, Object>> rejectedMultibyte = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("long_alias_mb"),
                        "name", "Long alias mb",
                        "assetId", customersAssetId,
                        "fields", List.of(mapOf(
                                "name", multibyteTooLong,
                                "sourceColumnId", customerColumns.get("id")))),
                adminToken);
        assertError(rejectedMultibyte, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) rejectedMultibyte.getBody().get("message")).contains("63 UTF-8 bytes");

        // Exactly 63 ASCII bytes is accepted and can be renamed only within
        // the same byte limit.
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("alias63"),
                        "name", "Alias 63",
                        "assetId", customersAssetId,
                        "fields", List.of(mapOf(
                                "name", "a".repeat(63),
                                "sourceColumnId", customerColumns.get("id")))),
                adminToken);
        assertThat(created.getStatusCode()).as("create 63-byte alias: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID datasetId = uuidOf(created, "id");
        datasetIds.add(datasetId);
        UUID fieldId = UUID.fromString((String) asMap(listOf(created.getBody(), "fields").get(0)).get("id"));
        assertError(put(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId,
                mapOf("fields", List.of(mapOf(
                        "id", fieldId,
                        "name", "b".repeat(64),
                        "sourceColumnId", customerColumns.get("id")))),
                adminToken), HttpStatus.BAD_REQUEST, "bad_request");

        // Multi-byte aliases are measured in UTF-8 bytes: 21 CJK characters
        // are exactly 63 bytes and remain queryable as the result label.
        String multibyteExact = "中".repeat(21);
        ResponseEntity<Map<String, Object>> createdMultibyte = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("alias63mb"),
                        "name", "Alias 63 mb",
                        "assetId", customersAssetId,
                        "fields", List.of(mapOf(
                                "name", multibyteExact,
                                "sourceColumnId", customerColumns.get("id")))),
                adminToken);
        assertThat(createdMultibyte.getStatusCode())
                .as("create 63-byte multibyte alias: %s", createdMultibyte.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID multibyteDatasetId = uuidOf(createdMultibyte, "id");
        datasetIds.add(multibyteDatasetId);
        UUID multibyteFieldId = UUID.fromString(
                (String) asMap(listOf(createdMultibyte.getBody(), "fields").get(0)).get("id"));
        ResponseEntity<Map<String, Object>> queried = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + multibyteDatasetId + "/query",
                mapOf(
                        "fields", List.of(multibyteFieldId),
                        "sort", List.of(mapOf("fieldId", multibyteFieldId, "direction", "ASC"))),
                adminToken);
        assertThat(queried.getStatusCode()).as("query multibyte alias: %s", queried.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(asMap(listOf(queried.getBody(), "columns").get(0)))
                .containsEntry("name", multibyteExact);
    }

    @Test
    void createAndUpdateFieldsRejectColumnsDeniedOnTableOrColumnPath() {
        // A column of the orders asset that is not part of the existing
        // orders dataset, so the hidden-field guard does not fire first.
        UUID secretColumn = AnalyticsTestSupport.insertColumn(
                jdbcTemplate, ordersAssetId, "secret_col", "secret_col", "TEXT", 99, true);

        RestrictedUser updater = createRestrictedUser(
                "analytics:dataset:update", "analytics:dataset:read");
        saveUserPolicy(updater, "COLUMN", secretColumn, "QUERY", "DENY", null);
        List<Map<String, Object>> updateFields = new ArrayList<>();
        updateFields.add(fieldWithId("id", orderFields.get("id"), orderColumns.get("id")));
        updateFields.add(fieldWithId(
                "customer_id", orderFields.get("customer_id"), orderColumns.get("customer_id")));
        updateFields.add(fieldWithId("amount", orderFields.get("amount"), orderColumns.get("amount")));
        updateFields.add(fieldWithId(
                "order_date", orderFields.get("order_date"), orderColumns.get("order_date")));
        updateFields.add(fieldWithId("comment", orderFields.get("comment"), orderColumns.get("comment")));
        updateFields.add(field("secret_copy", secretColumn));
        ResponseEntity<Map<String, Object>> deniedUpdate = put(
                restTemplate,
                "/api/v1/analytics/datasets/" + ordersDatasetId,
                mapOf("fields", updateFields),
                updater.token());
        assertError(deniedUpdate, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedUpdate.getBody().get("message"))
                .contains("denied by a data policy")
                .contains("TABLE/COLUMN path")
                .contains(secretColumn.toString());
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate, "select count(*) from ana_dataset_field where dataset_id = ?",
                ordersDatasetId)).isEqualTo(5L);

        // Create path: TABLE-level and COLUMN-level DENY both reject the
        // requested physical column; an allowed column still succeeds.
        RestrictedUser creator = createRestrictedUser(
                "analytics:dataset:create", "analytics:dataset:read");
        saveUserPolicy(creator, "TABLE", ordersAssetId, "QUERY", "DENY", null);
        saveUserPolicy(creator, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);
        ResponseEntity<Map<String, Object>> deniedTable = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("denied_table"),
                        "name", "Denied table",
                        "assetId", ordersAssetId,
                        "fields", List.of(field("id", orderColumns.get("id")))),
                creator.token());
        assertError(deniedTable, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedTable.getBody().get("message"))
                .contains("denied by a data policy")
                .contains("TABLE/COLUMN path");
        ResponseEntity<Map<String, Object>> deniedColumn = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("denied_column"),
                        "name", "Denied column",
                        "assetId", customersAssetId,
                        "fields", List.of(field("email_copy", customerColumns.get("email")))),
                creator.token());
        assertError(deniedColumn, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedColumn.getBody().get("message"))
                .contains(customerColumns.get("email").toString());
        ResponseEntity<Map<String, Object>> allowed = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("allowed_create"),
                        "name", "Allowed",
                        "assetId", customersAssetId,
                        "fields", List.of(field("id", customerColumns.get("id")))),
                creator.token());
        assertThat(allowed.getStatusCode()).as("allowed create: %s", allowed.getBody())
                .isEqualTo(HttpStatus.CREATED);
        datasetIds.add(uuidOf(allowed, "id"));

        // DATASET-level policy is dataset-scoped: it hides the fields of that
        // dataset but cannot stop a user with analytics:dataset:create from
        // creating another dataset from the same physical asset/column. Use
        // TABLE/COLUMN policies to protect dataset builders (documented in
        // phase-6.md).
        RestrictedUser datasetScoped = createRestrictedUser(
                "analytics:dataset:create", "analytics:dataset:read");
        saveUserPolicy(datasetScoped, "DATASET", customersDatasetId, "QUERY", "DENY", null);
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate,
                "/api/v1/analytics/datasets/" + customersDatasetId,
                datasetScoped.token());
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(detail.getBody(), "fields")).isEmpty();
        ResponseEntity<Map<String, Object>> stillAllowed = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("dataset_scope_create"),
                        "name", "Dataset scope",
                        "assetId", customersAssetId,
                        "fields", List.of(field("id", customerColumns.get("id")))),
                datasetScoped.token());
        assertThat(stillAllowed.getStatusCode())
                .as("DATASET policy scope create: %s", stillAllowed.getBody())
                .isEqualTo(HttpStatus.CREATED);
        datasetIds.add(uuidOf(stillAllowed, "id"));
    }

    private List<Map<String, Object>> customerFieldRequests() {
        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(fieldWithId("id", customerFields.get("id"), customerColumns.get("id")));
        fields.add(fieldWithId(
                "customer_name", customerFields.get("customer_name"), customerColumns.get("name")));
        fields.add(fieldWithId("phone", customerFields.get("phone"), customerColumns.get("phone")));
        fields.add(fieldWithId("email", customerFields.get("email"), customerColumns.get("email")));
        fields.add(fieldWithId("balance", customerFields.get("balance"), customerColumns.get("balance")));
        fields.add(fieldWithId("status", customerFields.get("status"), customerColumns.get("status")));
        fields.add(fieldWithId("note", customerFields.get("note"), customerColumns.get("note")));
        return fields;
    }

    private static Map<String, Object> fieldWithId(
            String name, UUID fieldId, UUID sourceColumnId) {
        return mapOf("id", fieldId, "name", name, "sourceColumnId", sourceColumnId);
    }

    private static void replaceField(
            List<Map<String, Object>> fields, UUID fieldId, String name, UUID sourceColumnId) {
        for (int index = 0; index < fields.size(); index++) {
            if (fieldId.equals(fields.get(index).get("id"))) {
                fields.set(index, mapOf(
                        "id", fieldId, "name", name, "sourceColumnId", sourceColumnId));
                return;
            }
        }
        throw new IllegalStateException("field not found in request list: " + fieldId);
    }

    private Map<String, UUID> fieldsByName(Map<String, Object> body) {
        Map<String, UUID> result = new LinkedHashMap<>();
        for (Object entry : listOf(body, "fields")) {
            Map<String, Object> field = asMap(entry);
            result.put((String) field.get("name"), UUID.fromString((String) field.get("id")));
        }
        return result;
    }

    private long count(String sql, Object... args) {
        return AnalyticsTestSupport.count(jdbcTemplate, sql, args);
    }
}
