package io.github.datagenplorix.commonbase.analytics.dashboard;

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
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.analytics.cube.Analytics6BIntegrationTestBase;
import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;

/**
 * Phase 6B dashboard CRUD: widget configuration validation (chart type, cube
 * existence/enabled, dimension/measure membership, grid position), widget
 * ordering by positionY/positionX, stable widget ids with
 * keep/add/delete sync, omitted widgets keeping the old components, cascade
 * deletion of widgets with their dashboard, cube delete protection, engine
 * audit of widget queries, and method authorities.
 */
class DashboardApiIntegrationTest extends Analytics6BIntegrationTestBase {

    private CubeFixture customersCube;
    private CubeFixture ordersCube;

    @BeforeEach
    void setUpCubes() {
        customersCube = createCube(
                "dash_cube_cust",
                "Customers cube",
                customersDatasetId,
                List.of(
                        dimension("status_dim", customerFields.get("status")),
                        dimension("name_dim", customerFields.get("customer_name"))),
                List.of(
                        measure("customer_count", customerFields.get("id"), "COUNT"),
                        measure("balance_sum", customerFields.get("balance"), "SUM")));
        ordersCube = createCube(
                "dash_cube_orders",
                "Orders cube",
                ordersDatasetId,
                List.of(
                        dimension("customer_id_dim", orderFields.get("customer_id")),
                        dimension("order_date_dim", orderFields.get("order_date"))),
                List.of(measure("sum_amount", orderFields.get("amount"), "SUM")));
    }

    @Test
    void createsDashboardWithWidgetsSortedAndAudited() {
        Map<String, Object> lateWidget = widget(
                "Late table",
                "TABLE",
                customersCube.id(),
                List.of(customersCube.dimensions().get("name_dim")),
                List.of(customersCube.measures().get("customer_count")),
                1, 2, 6, 4);
        Map<String, Object> barWidget = widget(
                "Bar chart",
                "BAR",
                ordersCube.id(),
                List.of(ordersCube.dimensions().get("customer_id_dim")),
                List.of(ordersCube.measures().get("sum_amount")),
                6, 0, 6, 4);
        Map<String, Object> lineWidget = widget(
                "Line chart",
                "LINE",
                customersCube.id(),
                List.of(customersCube.dimensions().get("status_dim")),
                List.of(customersCube.measures().get("balance_sum")),
                0, 0, 6, 4);

        String code = unique("dash_create");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", "Dashboard Alpha");
        body.put("description", "Phase 6B dashboard");
        body.put("enabled", true);
        body.put("widgets", List.of(lateWidget, barWidget, lineWidget));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/analytics/dashboards", body, adminToken);
        assertThat(created.getStatusCode()).as("create dashboard: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID dashboardId = uuidOf(created, "id");
        dashboardIds.add(dashboardId);
        assertThat(created.getBody())
                .containsEntry("id", dashboardId.toString())
                .containsEntry("code", code)
                .containsEntry("name", "Dashboard Alpha")
                .containsEntry("description", "Phase 6B dashboard")
                .containsEntry("enabled", true)
                .containsEntry("widgetCount", 3);
        assertThat(created.getBody().get("createdAt")).isNotNull();

        List<?> widgets = listOf(created.getBody(), "widgets");
        assertThat(widgets).hasSize(3);
        List<String> titles = widgets.stream()
                .map(entry -> (String) asMap(entry).get("title"))
                .toList();
        assertThat(titles).containsExactly("Line chart", "Bar chart", "Late table");
        Map<String, Object> line = asMap(widgets.get(0));
        assertThat(line)
                .containsEntry("chartType", "LINE")
                .containsEntry("cubeId", customersCube.id().toString())
                .containsEntry("cubeName", "Customers cube")
                .containsEntry("positionX", 0)
                .containsEntry("positionY", 0)
                .containsEntry("width", 6)
                .containsEntry("height", 4);
        assertThat(UUID.fromString((String) line.get("id"))).isNotNull();
        assertThat(uuidListOf(line.get("dimensions")))
                .containsExactly(customersCube.dimensions().get("status_dim"));
        assertThat(uuidListOf(line.get("measures")))
                .containsExactly(customersCube.measures().get("balance_sum"));
        Map<String, Object> bar = asMap(widgets.get(1));
        assertThat(bar)
                .containsEntry("title", "Bar chart")
                .containsEntry("chartType", "BAR")
                .containsEntry("cubeId", ordersCube.id().toString())
                .containsEntry("cubeName", "Orders cube")
                .containsEntry("positionX", 6)
                .containsEntry("positionY", 0);
        Map<String, Object> late = asMap(widgets.get(2));
        assertThat(late)
                .containsEntry("title", "Late table")
                .containsEntry("chartType", "TABLE")
                .containsEntry("positionX", 1)
                .containsEntry("positionY", 2)
                .containsEntry("width", 6)
                .containsEntry("height", 4);

        Map<String, Object> audit =
                singleAudit(jdbcTemplate, "test-admin", "ANA_DASHBOARD_CREATE", "success");
        assertThat(audit)
                .containsEntry("resource_type", "dashboard")
                .containsEntry("resource_id", dashboardId.toString());
        assertThat((String) audit.get("detail"))
                .contains("code=" + code)
                .contains("name=Dashboard Alpha")
                .contains("enabled=true")
                .contains("widgetCount=3")
                .doesNotContain("Line chart");

        ResponseEntity<Map<String, Object>> list = get(
                restTemplate,
                "/api/v1/analytics/dashboards?keyword=" + code + "&enabled=true&page=1&size=20",
                adminToken);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(AnalyticsTestSupport.total(list)).isEqualTo(1);
        Map<String, Object> item = AnalyticsTestSupport.items(list).get(0);
        assertThat(item)
                .containsEntry("id", dashboardId.toString())
                .containsEntry("code", code)
                .containsEntry("name", "Dashboard Alpha")
                .containsEntry("enabled", true)
                .containsEntry("widgetCount", 3);
        ResponseEntity<Map<String, Object>> disabled = get(
                restTemplate,
                "/api/v1/analytics/dashboards?keyword=" + code + "&enabled=false",
                adminToken);
        assertThat(AnalyticsTestSupport.total(disabled)).isZero();
        ResponseEntity<Map<String, Object>> noMatch = get(
                restTemplate,
                "/api/v1/analytics/dashboards?keyword=no-such-dashboard-" + UUID.randomUUID(),
                adminToken);
        assertThat(AnalyticsTestSupport.total(noMatch)).isZero();
        assertThat(AnalyticsTestSupport.items(noMatch)).isEmpty();
        assertError(get(restTemplate, "/api/v1/analytics/dashboards?page=0", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/analytics/dashboards?size=201", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/dashboards/" + dashboardId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(detail.getBody(), "widgets")).hasSize(3);
        assertThat(listOf(detail.getBody(), "widgets").stream()
                .map(entry -> (String) asMap(entry).get("title"))
                .toList()).containsExactly("Line chart", "Bar chart", "Late table");
        assertError(get(restTemplate, "/api/v1/analytics/dashboards/" + UUID.randomUUID(), adminToken),
                HttpStatus.NOT_FOUND, "not_found");
        assertThat(count("select count(*) from ana_widget where dashboard_id = ?", dashboardId))
                .isEqualTo(3L);
        assertThat(count("select count(*) from ana_dashboard where id = ?", dashboardId))
                .isEqualTo(1L);
    }

    @Test
    void acceptsEmptyWidgetsAndAppliesWidgetDefaults() {
        UUID emptyDashboard = createDashboard("dash_empty", "Empty dashboard", List.of());
        ResponseEntity<Map<String, Object>> emptyDetail = get(
                restTemplate, "/api/v1/analytics/dashboards/" + emptyDashboard, adminToken);
        assertThat(emptyDetail.getBody()).containsEntry("widgetCount", 0);
        assertThat(listOf(emptyDetail.getBody(), "widgets")).isEmpty();
        assertThat(count("select count(*) from ana_widget where dashboard_id = ?", emptyDashboard))
                .isZero();

        // Omitting the widgets property also creates a dashboard without widgets.
        String omittedCode = unique("dash_omitted");
        ResponseEntity<Map<String, Object>> omitted = post(
                restTemplate,
                "/api/v1/analytics/dashboards",
                mapOf("code", omittedCode, "name", "Omitted widgets", "enabled", true),
                adminToken);
        assertThat(omitted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID omittedId = uuidOf(omitted, "id");
        dashboardIds.add(omittedId);
        assertThat(omitted.getBody()).containsEntry("widgetCount", 0);

        // New widgets default to x=0, y=0, width=6, height=4; the chart type is
        // normalized to the whitelisted upper-case value.
        Map<String, Object> defaultsWidget = widget(
                "Defaults widget",
                "table",
                customersCube.id(),
                List.of(customersCube.dimensions().get("name_dim")),
                List.of(customersCube.measures().get("customer_count")));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/analytics/dashboards",
                mapOf(
                        "code", unique("dash_defaults"),
                        "name", "Defaults dashboard",
                        "widgets", List.of(defaultsWidget)),
                adminToken);
        assertThat(created.getStatusCode()).as("create defaults: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        dashboardIds.add(uuidOf(created, "id"));
        Map<String, Object> widget = asMap(listOf(created.getBody(), "widgets").get(0));
        assertThat(widget)
                .containsEntry("title", "Defaults widget")
                .containsEntry("chartType", "TABLE")
                .containsEntry("cubeId", customersCube.id().toString())
                .containsEntry("cubeName", "Customers cube")
                .containsEntry("positionX", 0)
                .containsEntry("positionY", 0)
                .containsEntry("width", 6)
                .containsEntry("height", 4);
    }

    @Test
    void validatesDashboardFieldsAndEveryWidgetRule() {
        // Dashboard-level validation.
        assertError(post(restTemplate, "/api/v1/analytics/dashboards",
                mapOf("name", "No code"), adminToken), HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/analytics/dashboards",
                mapOf("code", " bad code!", "name", "Bad code"), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/analytics/dashboards",
                mapOf("code", unique("dash_bad"), "widgets", List.of()), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        String duplicateCode = unique("dash_dup");
        ResponseEntity<Map<String, Object>> existing = post(
                restTemplate,
                "/api/v1/analytics/dashboards",
                mapOf("code", duplicateCode, "name", "Existing dashboard"),
                adminToken);
        assertThat(existing.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        dashboardIds.add(uuidOf(existing, "id"));
        ResponseEntity<Map<String, Object>> duplicate = post(
                restTemplate,
                "/api/v1/analytics/dashboards",
                mapOf("code", duplicateCode, "name", "Duplicate dashboard"),
                adminToken);
        assertError(duplicate, HttpStatus.CONFLICT, "conflict");
        assertThat((String) duplicate.getBody().get("message")).contains("already exists");

        long dashboardsBefore = count("select count(*) from ana_dashboard");
        UUID cubeId = customersCube.id();
        UUID nameDimension = customersCube.dimensions().get("name_dim");
        UUID customerCount = customersCube.measures().get("customer_count");

        // Widget title / chart type / cube id.
        assertRejectedWidget(widget((String) null, "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), 0, 0, 6, 4));
        assertRejectedWidget(widget("x".repeat(257), "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), 0, 0, 6, 4));
        assertRejectedWidget(widget("Bad chart", "PIE", cubeId,
                List.of(nameDimension), List.of(customerCount), 0, 0, 6, 4));
        assertRejectedWidget(widget("No chart", null, cubeId,
                List.of(nameDimension), List.of(customerCount), 0, 0, 6, 4));
        assertRejectedWidget(widget("No cube", "TABLE", null,
                List.of(nameDimension), List.of(customerCount), 0, 0, 6, 4));
        assertRejectedWidget(widget("Unknown cube", "TABLE", UUID.randomUUID(),
                List.of(nameDimension), List.of(customerCount), 0, 0, 6, 4));

        // A disabled cube cannot be used by a widget.
        CubeFixture disabledCube = createCube(
                "dash_cube_disabled",
                "Disabled cube",
                customersDatasetId,
                List.of(dimension("status_dim", customerFields.get("status"))),
                List.of());
        assertThat(put(restTemplate, "/api/v1/analytics/cubes/" + disabledCube.id(),
                mapOf("enabled", false), adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> disabledCubeResponse = post(
                restTemplate,
                "/api/v1/analytics/dashboards",
                mapOf(
                        "code", unique("dash_bad"),
                        "name", "Disabled cube widget",
                        "widgets", List.of(widget(
                                "Disabled cube widget",
                                "TABLE",
                                disabledCube.id(),
                                List.of(disabledCube.dimensions().get("status_dim")),
                                List.of(),
                                0, 0, 6, 4))),
                adminToken);
        assertError(disabledCubeResponse, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) disabledCubeResponse.getBody().get("message"))
                .contains("cube is disabled");

        // Dimension/measure membership.
        assertRejectedWidget(widget("Wrong dim", "TABLE", cubeId,
                List.of(ordersCube.dimensions().get("customer_id_dim")),
                List.of(customerCount), 0, 0, 6, 4));
        assertRejectedWidget(widget("Wrong measure", "TABLE", cubeId,
                List.of(nameDimension),
                List.of(ordersCube.measures().get("sum_amount")), 0, 0, 6, 4));
        assertRejectedWidget(widget("Unknown dim", "TABLE", cubeId,
                List.of(UUID.randomUUID()), List.of(customerCount), 0, 0, 6, 4));
        assertRejectedWidget(widget("Measure as dim", "TABLE", cubeId,
                List.of(customerCount), List.of(customerCount), 0, 0, 6, 4));
        assertRejectedWidget(widget("Dim as measure", "TABLE", cubeId,
                List.of(nameDimension), List.of(nameDimension), 0, 0, 6, 4));
        assertRejectedWidget(widget("No selection", "TABLE", cubeId,
                List.of(), List.of(), 0, 0, 6, 4));
        assertRejectedWidget(widget("Duplicate dims", "TABLE", cubeId,
                List.of(nameDimension, nameDimension), List.of(customerCount), 0, 0, 6, 4));
        assertRejectedWidget(widget("Duplicate measures", "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount, customerCount), 0, 0, 6, 4));

        // Grid position and size bounds (12 columns, up to 24 rows).
        assertRejectedWidget(widget("X negative", "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), -1, 0, 6, 4));
        assertRejectedWidget(widget("X too large", "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), 12, 0, 6, 4));
        assertRejectedWidget(widget("Overflow", "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), 11, 0, 2, 4));
        assertRejectedWidget(widget("Width zero", "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), 0, 0, 0, 4));
        assertRejectedWidget(widget("Width too large", "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), 0, 0, 13, 4));
        assertRejectedWidget(widget("Y negative", "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), 0, -1, 6, 4));
        assertRejectedWidget(widget("Height zero", "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), 0, 0, 6, 0));
        assertRejectedWidget(widget("Height too large", "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), 0, 0, 6, 25));

        // Widget id is not allowed on create.
        assertRejectedWidget(widget(UUID.randomUUID(), "With id", "TABLE", cubeId,
                List.of(nameDimension), List.of(customerCount), 0, 0, 6, 4));

        // Failed creations left no dashboard or widget rows behind.
        assertThat(count("select count(*) from ana_dashboard")).isEqualTo(dashboardsBefore);
        assertThat(auditRows(jdbcTemplate, "test-admin", "ANA_DASHBOARD_CREATE", "success"))
                .hasSize(1);
    }

    @Test
    void updatesDashboardKeepingWidgetIdsAddingAndDeletingWidgets() {
        Map<String, Object> widgetA = widget(
                "Widget A",
                "TABLE",
                customersCube.id(),
                List.of(customersCube.dimensions().get("name_dim")),
                List.of(customersCube.measures().get("customer_count")),
                0, 0, 6, 4);
        Map<String, Object> widgetB = widget(
                "Widget B",
                "BAR",
                ordersCube.id(),
                List.of(ordersCube.dimensions().get("customer_id_dim")),
                List.of(ordersCube.measures().get("sum_amount")),
                6, 0, 6, 4);
        String code = unique("dash_update");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/analytics/dashboards",
                mapOf(
                        "code", code,
                        "name", "Dashboard to update",
                        "widgets", List.of(widgetA, widgetB)),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID dashboardId = uuidOf(created, "id");
        dashboardIds.add(dashboardId);
        Map<String, UUID> initialIds = widgetIdsByTitle(created.getBody());
        UUID widgetAId = initialIds.get("Widget A");
        UUID widgetBId = initialIds.get("Widget B");

        // Keep Widget A (same id, every field changed), add Widget C (no id,
        // default position) and omit Widget B (deleted).
        Map<String, Object> firstUpdate = new LinkedHashMap<>();
        firstUpdate.put("name", "Dashboard renamed");
        firstUpdate.put("description", "Updated dashboard");
        firstUpdate.put("enabled", false);
        firstUpdate.put("code", "ignored-code");
        firstUpdate.put("widgets", List.of(
                widget(
                        widgetAId,
                        "Widget A2",
                        "LINE",
                        customersCube.id(),
                        List.of(customersCube.dimensions().get("status_dim")),
                        List.of(customersCube.measures().get("balance_sum")),
                        6, 1, 6, 5),
                widget(
                        (UUID) null,
                        "Widget C",
                        "TABLE",
                        ordersCube.id(),
                        List.of(ordersCube.dimensions().get("order_date_dim")),
                        List.of(ordersCube.measures().get("sum_amount")),
                        null, null, null, null)));
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/analytics/dashboards/" + dashboardId,
                firstUpdate,
                adminToken);
        assertThat(updated.getStatusCode()).as("update dashboard: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("name", "Dashboard renamed")
                .containsEntry("description", "Updated dashboard")
                .containsEntry("enabled", false)
                .containsEntry("code", code)
                .containsEntry("widgetCount", 2);
        List<?> updatedWidgets = listOf(updated.getBody(), "widgets");
        assertThat(updatedWidgets.stream()
                .map(entry -> (String) asMap(entry).get("title"))
                .toList()).containsExactly("Widget C", "Widget A2");
        Map<String, Object> newWidgetC = asMap(updatedWidgets.get(0));
        Map<String, Object> keptA = asMap(updatedWidgets.get(1));
        assertThat(keptA)
                .containsEntry("id", widgetAId.toString())
                .containsEntry("title", "Widget A2")
                .containsEntry("chartType", "LINE")
                .containsEntry("cubeId", customersCube.id().toString())
                .containsEntry("positionX", 6)
                .containsEntry("positionY", 1)
                .containsEntry("width", 6)
                .containsEntry("height", 5);
        assertThat(uuidListOf(keptA.get("dimensions")))
                .containsExactly(customersCube.dimensions().get("status_dim"));
        assertThat(uuidListOf(keptA.get("measures")))
                .containsExactly(customersCube.measures().get("balance_sum"));
        UUID widgetCId = UUID.fromString((String) newWidgetC.get("id"));
        assertThat(widgetCId).isNotIn(widgetAId, widgetBId);
        assertThat(newWidgetC)
                .containsEntry("title", "Widget C")
                .containsEntry("chartType", "TABLE")
                .containsEntry("cubeId", ordersCube.id().toString())
                .containsEntry("cubeName", "Orders cube")
                .containsEntry("positionX", 0)
                .containsEntry("positionY", 0)
                .containsEntry("width", 6)
                .containsEntry("height", 4);
        assertThat(count("select count(*) from ana_widget where dashboard_id = ?", dashboardId))
                .isEqualTo(2L);
        assertThat(count("select count(*) from ana_widget where id = ?", widgetBId)).isZero();
        assertThat(count(
                "select count(*) from ana_widget where id = ? and title = 'Widget A2' "
                        + "and chart_type = 'LINE' and dimension_ids like ? and measure_ids like ?",
                widgetAId,
                "%" + customersCube.dimensions().get("status_dim") + "%",
                "%" + customersCube.measures().get("balance_sum") + "%")).isEqualTo(1L);

        // Omitting widgets keeps the existing components untouched.
        ResponseEntity<Map<String, Object>> renamed = put(
                restTemplate,
                "/api/v1/analytics/dashboards/" + dashboardId,
                mapOf("name", "Dashboard renamed again"),
                adminToken);
        assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(renamed.getBody())
                .containsEntry("name", "Dashboard renamed again")
                .containsEntry("description", "Updated dashboard")
                .containsEntry("enabled", false)
                .containsEntry("widgetCount", 2);
        assertThat(widgetIdsByTitle(renamed.getBody()))
                .containsEntry("Widget A2", widgetAId)
                .containsEntry("Widget C", widgetCId);

        // Invalid updates leave the widgets untouched.
        assertError(put(restTemplate, "/api/v1/analytics/dashboards/" + dashboardId,
                mapOf("widgets", List.of(widget(UUID.randomUUID(), "Ghost", "TABLE",
                        customersCube.id(),
                        List.of(customersCube.dimensions().get("name_dim")),
                        List.of(customersCube.measures().get("customer_count")),
                        0, 0, 6, 4))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/analytics/dashboards/" + dashboardId,
                mapOf("widgets", List.of(
                        widget(widgetAId, "Widget A2", "LINE", customersCube.id(),
                                List.of(customersCube.dimensions().get("status_dim")),
                                List.of(customersCube.measures().get("balance_sum")),
                                6, 1, 6, 5),
                        widget(widgetAId, "Widget A3", "LINE", customersCube.id(),
                                List.of(customersCube.dimensions().get("status_dim")),
                                List.of(customersCube.measures().get("balance_sum")),
                                0, 0, 6, 4))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(put(restTemplate, "/api/v1/analytics/dashboards/" + dashboardId,
                mapOf("widgets", List.of(widget(widgetAId, "Widget A2", "TABLE",
                        customersCube.id(),
                        List.of(ordersCube.dimensions().get("customer_id_dim")),
                        List.of(customersCube.measures().get("customer_count")),
                        6, 1, 6, 5))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // A widget id belonging to another dashboard is rejected.
        UUID otherDashboard = createDashboard(
                "dash_other",
                "Other dashboard",
                List.of(widget("Other widget", "TABLE", customersCube.id(),
                        List.of(customersCube.dimensions().get("name_dim")),
                        List.of(customersCube.measures().get("customer_count")),
                        0, 0, 6, 4)));
        ResponseEntity<Map<String, Object>> otherDetail = get(
                restTemplate, "/api/v1/analytics/dashboards/" + otherDashboard, adminToken);
        UUID otherWidgetId = widgetIdsByTitle(otherDetail.getBody()).get("Other widget");
        assertError(put(restTemplate, "/api/v1/analytics/dashboards/" + dashboardId,
                mapOf("widgets", List.of(widget(otherWidgetId, "Stolen", "TABLE",
                        customersCube.id(),
                        List.of(customersCube.dimensions().get("name_dim")),
                        List.of(customersCube.measures().get("customer_count")),
                        0, 0, 6, 4))), adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertThat(count("select count(*) from ana_widget where dashboard_id = ?", dashboardId))
                .isEqualTo(2L);

        // Removing Widget C by omitting it from the array.
        ResponseEntity<Map<String, Object>> onlyA = put(
                restTemplate,
                "/api/v1/analytics/dashboards/" + dashboardId,
                mapOf("widgets", List.of(widget(
                        widgetAId,
                        "Widget A2",
                        "LINE",
                        customersCube.id(),
                        List.of(customersCube.dimensions().get("status_dim")),
                        List.of(customersCube.measures().get("balance_sum")),
                        6, 1, 6, 5))),
                adminToken);
        assertThat(onlyA.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(onlyA.getBody()).containsEntry("widgetCount", 1);
        assertThat(widgetIdsByTitle(onlyA.getBody())).containsEntry("Widget A2", widgetAId);
        assertThat(count("select count(*) from ana_widget where id = ?", widgetCId)).isZero();

        // An empty array removes every widget; the dashboard itself remains.
        ResponseEntity<Map<String, Object>> cleared = put(
                restTemplate,
                "/api/v1/analytics/dashboards/" + dashboardId,
                mapOf("widgets", List.of()),
                adminToken);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cleared.getBody()).containsEntry("widgetCount", 0);
        assertThat(listOf(cleared.getBody(), "widgets")).isEmpty();
        assertThat(count("select count(*) from ana_widget where dashboard_id = ?", dashboardId))
                .isZero();
        assertThat(count("select count(*) from ana_dashboard where id = ?", dashboardId))
                .isEqualTo(1L);

        List<Map<String, Object>> updates =
                auditRows(jdbcTemplate, "test-admin", "ANA_DASHBOARD_UPDATE", "success");
        assertThat(updates).hasSize(4);
        assertThat(updates.stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(detail -> detail.contains("name=Dashboard renamed")
                        && detail.contains("widgetCount=2"))
                .anyMatch(detail -> detail.contains("name=Dashboard renamed again")
                        && detail.contains("widgetCount=0"));
        assertThat(updates).allSatisfy(row -> {
            assertThat(row)
                    .containsEntry("resource_type", "dashboard")
                    .containsEntry("resource_id", dashboardId.toString());
        });
    }

    @Test
    void cubeDeletionIsProtectedByWidgetsAndDashboardDeletesCascade() {
        CubeFixture cube = createCube(
                "cube_protect",
                "Protected cube",
                customersDatasetId,
                List.of(dimension("status_dim", customerFields.get("status"))),
                List.of(measure("customer_count", customerFields.get("id"), "COUNT")));
        String dashboardCode = unique("dash_protect");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/analytics/dashboards",
                mapOf(
                        "code", dashboardCode,
                        "name", "Protect dashboard",
                        "widgets", List.of(widget(
                                "Status table",
                                "TABLE",
                                cube.id(),
                                List.of(cube.dimensions().get("status_dim")),
                                List.of(cube.measures().get("customer_count")),
                                0, 0, 6, 4))),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID dashboardId = uuidOf(created, "id");
        dashboardIds.add(dashboardId);

        ResponseEntity<String> blocked = delete(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken);
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody())
                .contains("referenced by dashboard")
                .contains(dashboardCode);
        assertThat(get(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(count("select count(*) from ana_cube_dimension where cube_id = ?", cube.id()))
                .isEqualTo(1L);
        assertThat(count("select count(*) from ana_cube where id = ?", cube.id())).isEqualTo(1L);

        // Deleting the dashboard cascades its widgets but leaves the cube.
        ResponseEntity<String> dashboardDeleted = delete(
                restTemplate, "/api/v1/analytics/dashboards/" + dashboardId, adminToken);
        assertThat(dashboardDeleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(count("select count(*) from ana_widget where dashboard_id = ?", dashboardId))
                .isZero();
        assertThat(count("select count(*) from ana_dashboard where id = ?", dashboardId)).isZero();
        assertError(get(restTemplate, "/api/v1/analytics/dashboards/" + dashboardId, adminToken),
                HttpStatus.NOT_FOUND, "not_found");
        assertThat(get(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> dashboardAudit =
                singleAudit(jdbcTemplate, "test-admin", "ANA_DASHBOARD_DELETE", "success");
        assertThat(dashboardAudit)
                .containsEntry("resource_type", "dashboard")
                .containsEntry("resource_id", dashboardId.toString());
        assertThat((String) dashboardAudit.get("detail"))
                .contains("code=" + dashboardCode)
                .contains("widgetCount=1");

        // Once nothing references it the cube can be deleted.
        ResponseEntity<String> cubeDeleted = delete(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken);
        assertThat(cubeDeleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertError(get(restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken),
                HttpStatus.NOT_FOUND, "not_found");
        assertThat(count("select count(*) from ana_cube_dimension where cube_id = ?", cube.id()))
                .isZero();
        assertThat(count("select count(*) from ana_cube_measure where cube_id = ?", cube.id()))
                .isZero();
        Map<String, Object> cubeAudit =
                singleAudit(jdbcTemplate, "test-admin", "ANA_CUBE_DELETE", "success");
        assertThat(cubeAudit)
                .containsEntry("resource_type", "cube")
                .containsEntry("resource_id", cube.id().toString());
        assertThat((String) cubeAudit.get("detail")).contains("dimensionCount=1");
    }

    @Test
    void widgetConfigurationIsExecutableThroughCubeQueryEndpoint() {
        UUID dashboardId = createDashboard(
                "dash_exec",
                "Executable dashboard",
                List.of(widget(
                        "Status table",
                        "TABLE",
                        customersCube.id(),
                        List.of(customersCube.dimensions().get("status_dim")),
                        List.of(
                                customersCube.measures().get("customer_count"),
                                customersCube.measures().get("balance_sum")),
                        0, 0, 6, 4)));
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/dashboards/" + dashboardId, adminToken);
        Map<String, Object> widget = widgetByTitle(detail.getBody(), "Status table");
        UUID cubeId = UUID.fromString((String) widget.get("cubeId"));
        List<UUID> dimensions = uuidListOf(widget.get("dimensions"));
        List<UUID> measures = uuidListOf(widget.get("measures"));
        assertThat(cubeId).isEqualTo(customersCube.id());
        assertThat(dimensions).containsExactly(customersCube.dimensions().get("status_dim"));
        assertThat(measures).containsExactly(
                customersCube.measures().get("customer_count"),
                customersCube.measures().get("balance_sum"));

        // Dashboards have no query endpoint: the widget configuration is sent
        // to the cube query API with action QUERY (audited by the engine).
        ResponseEntity<Map<String, Object>> queried = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cubeId + "/query",
                mapOf("dimensions", dimensions, "measures", measures),
                adminToken);
        assertThat(queried.getStatusCode()).as("widget query: %s", queried.getBody())
                .isEqualTo(HttpStatus.OK);
        List<String> columnNames = new ArrayList<>();
        for (Object entry : listOf(queried.getBody(), "columns")) {
            columnNames.add((String) asMap(entry).get("name"));
        }
        assertThat(columnNames).containsExactly("status_dim", "customer_count", "balance_sum");
        List<List<?>> rows = new ArrayList<>();
        for (Object entry : listOf(queried.getBody(), "rows")) {
            rows.add((List<?>) entry);
        }
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0).get(0)).isEqualTo("active");
        assertThat(((Number) rows.get(0).get(1)).longValue()).isEqualTo(3L);
        assertThat(((Number) rows.get(0).get(2)).doubleValue()).isEqualTo(12445.67);
        assertThat(rows.get(1).get(0)).isEqualTo("inactive");
        assertThat(((Number) rows.get(1).get(1)).longValue()).isEqualTo(1L);
        assertThat(((Number) rows.get(1).get(2)).doubleValue()).isEqualTo(12.34);
        assertThat(rows.get(2).get(0)).isEqualTo("pending");
        assertThat(((Number) rows.get(2).get(1)).longValue()).isEqualTo(1L);
        assertThat(((Number) rows.get(2).get(2)).doubleValue()).isEqualTo(5.0);
        assertThat(auditRows(jdbcTemplate, "test-admin", "QUERY", "success")).hasSize(1);
    }

    @Test
    void removingCubeChildrenKeepsWidgetConfigurationAndFailsStaleQueries() {
        CubeFixture cube = createCube(
                "cube_stale",
                "Stale child cube",
                customersDatasetId,
                List.of(
                        dimension("status_dim", customerFields.get("status")),
                        dimension("name_dim", customerFields.get("customer_name"))),
                List.of(
                        measure("customer_count", customerFields.get("id"), "COUNT"),
                        measure("balance_sum", customerFields.get("balance"), "SUM")));
        UUID statusDimension = cube.dimensions().get("status_dim");
        UUID nameDimension = cube.dimensions().get("name_dim");
        UUID customerCount = cube.measures().get("customer_count");
        UUID balanceSum = cube.measures().get("balance_sum");
        UUID dashboardId = createDashboard(
                "dash_stale",
                "Stale widget dashboard",
                List.of(widget(
                        "Stale widget",
                        "TABLE",
                        cube.id(),
                        List.of(statusDimension),
                        List.of(balanceSum),
                        0, 0, 6, 4)));

        // Remove the status dimension and the balance_sum measure from the
        // cube; widgets are not cascaded or rewritten.
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf(
                        "dimensions", List.of(dimension(nameDimension, "name_dim",
                                customerFields.get("customer_name"), null)),
                        "measures", List.of(measure(customerCount, "customer_count",
                                customerFields.get("id"), "COUNT", null))),
                adminToken);
        assertThat(updated.getStatusCode()).as("update cube: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("dimensionCount", 1)
                .containsEntry("measureCount", 1);

        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/dashboards/" + dashboardId, adminToken);
        Map<String, Object> widget = widgetByTitle(detail.getBody(), "Stale widget");
        assertThat(uuidListOf(widget.get("dimensions"))).containsExactly(statusDimension);
        assertThat(uuidListOf(widget.get("measures"))).containsExactly(balanceSum);

        // The stale widget selection no longer belongs to the cube: querying
        // it fails with a clear 400 instead of a database error.
        ResponseEntity<Map<String, Object>> staleDimension = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                mapOf("dimensions", List.of(statusDimension), "measures", List.of(customerCount)),
                adminToken);
        assertError(staleDimension, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) staleDimension.getBody().get("message"))
                .contains("dimension does not belong to cube");
        ResponseEntity<Map<String, Object>> staleMeasure = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                mapOf("dimensions", List.of(nameDimension), "measures", List.of(balanceSum)),
                adminToken);
        assertError(staleMeasure, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) staleMeasure.getBody().get("message"))
                .contains("measure does not belong to cube");

        // The remaining cube children still work.
        ResponseEntity<Map<String, Object>> valid = post(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id() + "/query",
                mapOf(
                        "dimensions", List.of(nameDimension),
                        "measures", List.of(customerCount),
                        "page", 1,
                        "size", 50),
                adminToken);
        assertThat(valid.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listOf(valid.getBody(), "rows")).hasSize(5);
    }

    @Test
    void accessRequiresAuthenticationAndDashboardAuthorities() {
        ResponseEntity<Map<String, Object>> anonymous =
                get(restTemplate, "/api/v1/analytics/dashboards", null);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        UUID dashboardId = createDashboard(
                "dash_access",
                "Access dashboard",
                List.of(widget("Access widget", "TABLE", customersCube.id(),
                        List.of(customersCube.dimensions().get("name_dim")),
                        List.of(customersCube.measures().get("customer_count")),
                        0, 0, 6, 4)));

        RestrictedUser reader = createRestrictedUser("analytics:dashboard:read");
        assertThat(get(restTemplate, "/api/v1/analytics/dashboards", reader.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/analytics/dashboards/" + dashboardId, reader.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(post(restTemplate, "/api/v1/analytics/dashboards",
                mapOf("code", unique("denied"), "name", "Denied"), reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(put(restTemplate, "/api/v1/analytics/dashboards/" + dashboardId,
                mapOf("name", "Nope"), reader.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertThat(delete(restTemplate,
                "/api/v1/analytics/dashboards/" + dashboardId, reader.token()).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        RestrictedUser updater = createRestrictedUser("analytics:dashboard:update");
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/analytics/dashboards/" + dashboardId,
                mapOf("name", "Updated by restricted"),
                updater.token());
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("name", "Updated by restricted");
        assertError(get(restTemplate, "/api/v1/analytics/dashboards/" + dashboardId,
                updater.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/analytics/dashboards",
                mapOf("code", unique("denied"), "name", "Denied"), updater.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertThat(delete(restTemplate,
                "/api/v1/analytics/dashboards/" + dashboardId, updater.token()).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        RestrictedUser creator = createRestrictedUser("analytics:dashboard:create");
        ResponseEntity<Map<String, Object>> createdByRestricted = post(
                restTemplate,
                "/api/v1/analytics/dashboards",
                mapOf("code", unique("dash_creator"), "name", "Created by restricted"),
                creator.token());
        assertThat(createdByRestricted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        dashboardIds.add(uuidOf(createdByRestricted, "id"));
        assertError(get(restTemplate, "/api/v1/analytics/dashboards", creator.token()),
                HttpStatus.FORBIDDEN, "forbidden");
    }

    private void assertRejectedWidget(Map<String, Object> widget) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", unique("dash_bad"));
        body.put("name", "Bad widget dashboard");
        body.put("widgets", List.of(widget));
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/analytics/dashboards", body, adminToken);
        assertError(response, HttpStatus.BAD_REQUEST, "bad_request");
    }

    private long count(String sql, Object... args) {
        return AnalyticsTestSupport.count(jdbcTemplate, sql, args);
    }
}
