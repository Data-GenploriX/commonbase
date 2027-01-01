package io.github.datagenplorix.commonbase.analytics.template;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.delete;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.items;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.total;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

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
 * Phase 6A query template CRUD: definition JSON validation against dataset
 * fields (whitelisted operators, sort direction, unknown fields/properties),
 * dataset binding, name uniqueness per dataset, delete, audit and access
 * control. Templates never execute SQL.
 */
class QueryTemplateApiIntegrationTest extends AnalyticsIntegrationTestBase {

    @Test
    void createsListsUpdatesAndDeletesTemplateWithValidatedDefinition() {
        UUID idField = customerFields.get("id");
        UUID statusField = customerFields.get("status");
        Map<String, Object> createBody = mapOf(
                "datasetId", customersDatasetId,
                "name", "Active customers",
                "description", "Active customers by id",
                "definition", mapOf(
                        "fields", List.of(idField, customerFields.get("customer_name")),
                        "filters", List.of(mapOf(
                                "fieldId", statusField, "operator", "EQ", "value", "active")),
                        "sort", List.of(mapOf("fieldId", idField, "direction", "DESC"))));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/analytics/templates", createBody, adminToken);
        assertThat(created.getStatusCode()).as("create template: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID templateId = uuidOf(created, "id");
        assertThat(created.getBody())
                .containsEntry("datasetId", customersDatasetId.toString())
                .containsEntry("datasetName", "Customers")
                .containsEntry("name", "Active customers")
                .containsEntry("description", "Active customers by id")
                .containsEntry("createdBy", "test-admin")
                .containsEntry("updatedBy", "test-admin");
        Map<String, Object> definition = asMap(created.getBody().get("definition"));
        assertThat(listOf(definition, "fields")).hasSize(2);
        assertThat(listOf(definition, "filters")).hasSize(1);
        assertThat(listOf(definition, "sort")).hasSize(1);
        assertThat(asMap(listOf(definition, "filters").get(0)))
                .containsEntry("fieldId", statusField.toString())
                .containsEntry("operator", "EQ")
                .containsEntry("value", "active");

        // List filtered by dataset and keyword.
        ResponseEntity<Map<String, Object>> list = get(
                restTemplate,
                "/api/v1/analytics/templates?datasetId=" + customersDatasetId
                        + "&keyword=Active&page=1&size=20",
                adminToken);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(list)).isEqualTo(1L);
        Map<String, Object> listItem = items(list).get(0);
        assertThat(listItem).containsEntry("id", templateId.toString());
        assertThat(asMap(listItem.get("definition"))).containsKeys("fields", "filters", "sort");

        // GET by id.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/templates/" + templateId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody()).containsEntry("id", templateId.toString());

        // PUT updates name/description and definition.
        Map<String, Object> updateBody = new LinkedHashMap<>();
        updateBody.put("name", "Active customers v2");
        updateBody.put("datasetId", customersDatasetId);
        updateBody.put("definition", mapOf(
                "fields", List.of(idField),
                "filters", List.of(mapOf(
                        "fieldId", statusField, "operator", "IN",
                        "value", List.of("active", "pending"))),
                "sort", List.of()));
        updateBody.put("description", "updated");
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/analytics/templates/" + templateId, updateBody, adminToken);
        assertThat(updated.getStatusCode()).as("update template: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("name", "Active customers v2");
        Map<String, Object> updatedDefinition = asMap(updated.getBody().get("definition"));
        assertThat(listOf(updatedDefinition, "fields")).hasSize(1);
        Map<String, Object> filter = asMap(listOf(updatedDefinition, "filters").get(0));
        assertThat(filter).containsEntry("operator", "IN");
        assertThat((List<Object>) listOf(filter, "value")).containsExactly("active", "pending");
        assertThat(listOf(updatedDefinition, "sort")).isEmpty();

        // Audit rows.
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from audit_log where actor = 'test-admin' and action = 'ANA_TEMPLATE_CREATE' "
                        + "and result = 'success' and resource_type = 'query_template' and resource_id = ?",
                templateId.toString())).isEqualTo(1L);
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from audit_log where actor = 'test-admin' and action = 'ANA_TEMPLATE_UPDATE' "
                        + "and result = 'success' and resource_type = 'query_template' and resource_id = ?",
                templateId.toString())).isEqualTo(1L);

        // Delete.
        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/analytics/templates/" + templateId, adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertError(get(restTemplate, "/api/v1/analytics/templates/" + templateId, adminToken),
                HttpStatus.NOT_FOUND, "not_found");
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from audit_log where actor = 'test-admin' and action = 'ANA_TEMPLATE_DELETE' "
                        + "and result = 'success' and resource_type = 'query_template' and resource_id = ?",
                templateId.toString())).isEqualTo(1L);
        // The template row is gone; remove its test audit rows explicitly so
        // the shared test database stays clean.
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'query_template' and resource_id = ?",
                templateId.toString());
    }

    @Test
    void rejectsInvalidDefinitionsAndDatasetBindings() {
        UUID idField = customerFields.get("id");
        UUID statusField = customerFields.get("status");
        String baseName = unique("tpl");
        Map<String, Object> validDefinition = mapOf(
                "fields", List.of(idField),
                "filters", List.of(mapOf("fieldId", statusField, "operator", "EQ", "value", "active")),
                "sort", List.of());

        // Unknown dataset.
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", UUID.randomUUID(),
                "name", baseName,
                "definition", validDefinition), adminToken),
                HttpStatus.NOT_FOUND, "not_found");

        // Missing/blank name.
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", " ",
                "definition", validDefinition), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Definition not an object.
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", "select * from customers"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Missing fields.
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", mapOf("filters", List.of())), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Unknown field in fields/filter/sort.
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", mapOf("fields", List.of(UUID.randomUUID()))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", mapOf(
                        "fields", List.of(idField),
                        "filters", List.of(mapOf(
                                "fieldId", UUID.randomUUID(), "operator", "EQ", "value", "x")))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", mapOf(
                        "fields", List.of(idField),
                        "sort", List.of(mapOf("fieldId", UUID.randomUUID(), "direction", "ASC")))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Field from another dataset.
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", mapOf("fields", List.of(orderFields.get("id")))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Unsupported operator and sort direction.
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", mapOf(
                        "fields", List.of(idField),
                        "filters", List.of(mapOf(
                                "fieldId", statusField, "operator", "DROP", "value", "x")))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", mapOf(
                        "fields", List.of(idField),
                        "sort", List.of(mapOf("fieldId", idField, "direction", "SIDEWAYS")))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Unknown top-level / filter properties.
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", mapOf("fields", List.of(idField), "sql", "select 1")), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", mapOf(
                        "fields", List.of(idField),
                        "filters", List.of(mapOf(
                                "fieldId", statusField, "operator", "EQ", "value", "x", "rawSql", "1=1")))),
                adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Invalid filter value shape (IN requires a list).
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", unique("tpl"),
                "definition", mapOf(
                        "fields", List.of(idField),
                        "filters", List.of(mapOf(
                                "fieldId", statusField, "operator", "IN", "value", "active")))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // No template rows were created by the rejected requests.
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from ana_query_template where dataset_id = ?",
                customersDatasetId)).isZero();

        // Valid create, then duplicate name in the same dataset (409) and the
        // same name in another dataset (allowed).
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/analytics/templates", mapOf(
                        "datasetId", customersDatasetId,
                        "name", baseName,
                        "definition", validDefinition), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID templateId = uuidOf(created, "id");

        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", baseName,
                "definition", validDefinition), adminToken),
                HttpStatus.CONFLICT, "conflict");

        ResponseEntity<Map<String, Object>> other = post(
                restTemplate, "/api/v1/analytics/templates", mapOf(
                        "datasetId", ordersDatasetId,
                        "name", baseName,
                        "definition", mapOf("fields", List.of(orderFields.get("id")))), adminToken);
        assertThat(other.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID otherTemplateId = uuidOf(other, "id");
        assertThat(otherTemplateId).isNotEqualTo(templateId);

        // datasetId is immutable.
        assertError(put(restTemplate, "/api/v1/analytics/templates/" + templateId,
                mapOf("datasetId", ordersDatasetId), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
    }

    @Test
    void deletingDatasetCascadesTemplates() {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/analytics/templates", mapOf(
                        "datasetId", ordersDatasetId,
                        "name", "Orders template",
                        "definition", mapOf("fields", List.of(orderFields.get("id")))), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID templateId = uuidOf(created, "id");

        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/analytics/datasets/" + ordersDatasetId, adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate, "select count(*) from ana_query_template where id = ?", templateId)).isZero();
        assertError(get(restTemplate, "/api/v1/analytics/templates/" + templateId, adminToken),
                HttpStatus.NOT_FOUND, "not_found");
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'query_template' and resource_id = ?",
                templateId.toString());
    }

    @Test
    void templateAccessRequiresTemplateAuthorities() {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/analytics/templates", mapOf(
                        "datasetId", customersDatasetId,
                        "name", "Readable template",
                        "definition", mapOf("fields", List.of(customerFields.get("id")))), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID templateId = uuidOf(created, "id");

        RestrictedUser reader = createRestrictedUser("analytics:template:read");
        assertThat(get(restTemplate, "/api/v1/analytics/templates/" + templateId, reader.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/analytics/templates", reader.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertError(post(restTemplate, "/api/v1/analytics/templates", mapOf(
                "datasetId", customersDatasetId,
                "name", "Denied",
                "definition", mapOf("fields", List.of(customerFields.get("id")))), reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(put(restTemplate, "/api/v1/analytics/templates/" + templateId,
                mapOf("name", "Denied"), reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertThat(delete(restTemplate, "/api/v1/analytics/templates/" + templateId, reader.token())
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        assertThat(get(restTemplate, "/api/v1/analytics/templates", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void templateDefinitionsFilterFieldsHiddenFromCurrentUser() {
        UUID idField = customerFields.get("id");
        UUID emailField = customerFields.get("email");
        UUID phoneField = customerFields.get("phone");
        UUID statusField = customerFields.get("status");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/analytics/templates",
                mapOf(
                        "datasetId", customersDatasetId,
                        "name", "Visible subset template",
                        "definition", mapOf(
                                "fields", List.of(idField, emailField, phoneField),
                                "filters", List.of(
                                        mapOf("fieldId", emailField, "operator", "EQ",
                                                "value", "alice@example.com"),
                                        mapOf("fieldId", statusField, "operator", "EQ",
                                                "value", "active")),
                                "sort", List.of(
                                        mapOf("fieldId", emailField, "direction", "ASC"),
                                        mapOf("fieldId", idField, "direction", "DESC")))),
                adminToken);
        assertThat(created.getStatusCode()).as("create template: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID templateId = uuidOf(created, "id");

        RestrictedUser user = createRestrictedUser("analytics:template:read");
        saveUserPolicy(user, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);
        saveUserPolicy(user, "COLUMN", customerColumns.get("phone"), "QUERY", "MASK", "PARTIAL");

        // GET: DENY field removed from fields, filters and sort; MASK field kept.
        ResponseEntity<Map<String, Object>> asUser = get(
                restTemplate, "/api/v1/analytics/templates/" + templateId, user.token());
        assertThat(asUser.getStatusCode()).as("template get: %s", asUser.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> definition = asMap(asUser.getBody().get("definition"));
        assertThat(listOf(definition, "fields").stream().map(String::valueOf).toList())
                .containsExactly(idField.toString(), phoneField.toString());
        List<?> filters = listOf(definition, "filters");
        assertThat(filters).hasSize(1);
        assertThat(asMap(filters.get(0))).containsEntry("fieldId", statusField.toString());
        List<?> sort = listOf(definition, "sort");
        assertThat(sort).hasSize(1);
        assertThat(asMap(sort.get(0))).containsEntry("fieldId", idField.toString());
        assertThat(asUser.getBody()).containsEntry("datasetName", "Customers");

        // LIST applies the same per-user filtering.
        ResponseEntity<Map<String, Object>> list = get(
                restTemplate,
                "/api/v1/analytics/templates?datasetId=" + customersDatasetId + "&size=50",
                user.token());
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> item = items(list).stream()
                .filter(entry -> templateId.toString().equals(entry.get("id")))
                .findFirst()
                .orElseThrow();
        Map<String, Object> listDefinition = asMap(item.get("definition"));
        assertThat(listOf(listDefinition, "fields")).hasSize(2);
        assertThat(listOf(listDefinition, "filters")).hasSize(1);
        assertThat(listOf(listDefinition, "sort")).hasSize(1);

        // The admin (not a policy subject) still sees the full stored plan.
        ResponseEntity<Map<String, Object>> asAdmin = get(
                restTemplate, "/api/v1/analytics/templates/" + templateId, adminToken);
        Map<String, Object> adminDefinition = asMap(asAdmin.getBody().get("definition"));
        assertThat(listOf(adminDefinition, "fields")).hasSize(3);
        assertThat(listOf(adminDefinition, "filters")).hasSize(2);
        assertThat(listOf(adminDefinition, "sort")).hasSize(2);
        // The stored definition itself was never modified by the filtered read.
        String stored = jdbcTemplate.queryForObject(
                "select definition from ana_query_template where id = ?", String.class, templateId);
        assertThat(stored)
                .contains(emailField.toString())
                .contains(phoneField.toString());
    }
}
