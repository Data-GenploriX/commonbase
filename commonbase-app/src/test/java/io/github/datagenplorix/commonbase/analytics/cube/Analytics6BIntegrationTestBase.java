package io.github.datagenplorix.commonbase.analytics.cube;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsIntegrationTestBase;

/**
 * Shared Phase 6B fixture on top of the 6A analytics fixture: tracks cubes and
 * dashboards created through the real REST API and removes only those rows
 * (plus their audit entries) after each test. Cubes are removed after
 * dashboards so widget references are gone first.
 */
public abstract class Analytics6BIntegrationTestBase extends AnalyticsIntegrationTestBase {

    protected final List<UUID> cubeIds = new ArrayList<>();
    protected final List<UUID> dashboardIds = new ArrayList<>();

    @AfterEach
    void tearDown6B() {
        for (UUID dashboardId : dashboardIds) {
            cleanupDashboard(dashboardId);
        }
        dashboardIds.clear();
        for (UUID cubeId : cubeIds) {
            cleanupCube(cubeId);
        }
        cubeIds.clear();
    }

    protected void cleanupDashboard(UUID dashboardId) {
        jdbcTemplate.update("delete from ana_widget where dashboard_id = ?", dashboardId);
        jdbcTemplate.update("delete from ana_dashboard where id = ?", dashboardId);
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'dashboard' and resource_id = ?",
                dashboardId.toString());
    }

    protected void cleanupCube(UUID cubeId) {
        jdbcTemplate.update("delete from ana_cube_dimension where cube_id = ?", cubeId);
        jdbcTemplate.update("delete from ana_cube_measure where cube_id = ?", cubeId);
        jdbcTemplate.update("delete from ana_cube where id = ?", cubeId);
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'cube' and resource_id = ?",
                cubeId.toString());
    }

    // ------------------------------------------------------------------
    // Request body helpers
    // ------------------------------------------------------------------

    protected static Map<String, Object> dimension(String name, UUID fieldId) {
        Map<String, Object> dimension = new LinkedHashMap<>();
        dimension.put("name", name);
        dimension.put("fieldId", fieldId);
        return dimension;
    }

    protected static Map<String, Object> dimension(
            UUID id, String name, UUID fieldId, String description) {
        Map<String, Object> dimension = new LinkedHashMap<>();
        if (id != null) {
            dimension.put("id", id);
        }
        dimension.put("name", name);
        dimension.put("fieldId", fieldId);
        if (description != null) {
            dimension.put("description", description);
        }
        return dimension;
    }

    protected static Map<String, Object> measure(String name, UUID fieldId, String aggregation) {
        Map<String, Object> measure = new LinkedHashMap<>();
        measure.put("name", name);
        measure.put("fieldId", fieldId);
        measure.put("aggregation", aggregation);
        return measure;
    }

    protected static Map<String, Object> measure(
            UUID id, String name, UUID fieldId, String aggregation, String description) {
        Map<String, Object> measure = new LinkedHashMap<>();
        if (id != null) {
            measure.put("id", id);
        }
        measure.put("name", name);
        measure.put("fieldId", fieldId);
        measure.put("aggregation", aggregation);
        if (description != null) {
            measure.put("description", description);
        }
        return measure;
    }

    protected static Map<String, Object> widget(
            String title,
            String chartType,
            UUID cubeId,
            List<UUID> dimensions,
            List<UUID> measures) {
        return widget(null, title, chartType, cubeId, dimensions, measures, null, null, null, null);
    }

    protected static Map<String, Object> widget(
            String title,
            String chartType,
            UUID cubeId,
            List<UUID> dimensions,
            List<UUID> measures,
            int positionX,
            int positionY,
            int width,
            int height) {
        return widget(null, title, chartType, cubeId, dimensions, measures,
                positionX, positionY, width, height);
    }

    protected static Map<String, Object> widget(
            UUID id,
            String title,
            String chartType,
            UUID cubeId,
            List<UUID> dimensions,
            List<UUID> measures,
            Integer positionX,
            Integer positionY,
            Integer width,
            Integer height) {
        Map<String, Object> widget = new LinkedHashMap<>();
        if (id != null) {
            widget.put("id", id);
        }
        if (title != null) {
            widget.put("title", title);
        }
        if (chartType != null) {
            widget.put("chartType", chartType);
        }
        if (cubeId != null) {
            widget.put("cubeId", cubeId);
        }
        if (dimensions != null) {
            widget.put("dimensions", dimensions);
        }
        if (measures != null) {
            widget.put("measures", measures);
        }
        if (positionX != null) {
            widget.put("positionX", positionX);
        }
        if (positionY != null) {
            widget.put("positionY", positionY);
        }
        if (width != null) {
            widget.put("width", width);
        }
        if (height != null) {
            widget.put("height", height);
        }
        return widget;
    }

    // ------------------------------------------------------------------
    // API helpers
    // ------------------------------------------------------------------

    protected CubeFixture createCube(
            String codePrefix,
            String name,
            UUID datasetId,
            List<Map<String, Object>> dimensions,
            List<Map<String, Object>> measures) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", unique(codePrefix));
        body.put("name", name);
        body.put("description", "Phase 6B test cube");
        body.put("datasetId", datasetId);
        body.put("enabled", true);
        body.put("dimensions", dimensions);
        body.put("measures", measures);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/analytics/cubes", body, adminToken);
        assertThat(created.getStatusCode()).as("create cube: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID cubeId = uuidOf(created, "id");
        cubeIds.add(cubeId);
        return new CubeFixture(
                cubeId,
                idsByName(created.getBody(), "dimensions"),
                idsByName(created.getBody(), "measures"),
                (String) created.getBody().get("code"));
    }

    protected UUID createDashboard(
            String codePrefix, String name, List<Map<String, Object>> widgets) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", unique(codePrefix));
        body.put("name", name);
        body.put("description", "Phase 6B test dashboard");
        body.put("enabled", true);
        if (widgets != null) {
            body.put("widgets", widgets);
        }
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/analytics/dashboards", body, adminToken);
        assertThat(created.getStatusCode()).as("create dashboard: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID dashboardId = uuidOf(created, "id");
        dashboardIds.add(dashboardId);
        return dashboardId;
    }

    protected Map<String, UUID> idsByName(Map<String, Object> body, String listField) {
        Map<String, UUID> result = new LinkedHashMap<>();
        for (Object entry : listOf(body, listField)) {
            Map<String, Object> item = asMap(entry);
            result.put((String) item.get("name"), UUID.fromString((String) item.get("id")));
        }
        return result;
    }

    protected Map<String, UUID> widgetIdsByTitle(Map<String, Object> dashboardBody) {
        Map<String, UUID> result = new LinkedHashMap<>();
        for (Object entry : listOf(dashboardBody, "widgets")) {
            Map<String, Object> widget = asMap(entry);
            result.put((String) widget.get("title"), UUID.fromString((String) widget.get("id")));
        }
        return result;
    }

    protected Map<String, Object> widgetByTitle(Map<String, Object> dashboardBody, String title) {
        for (Object entry : listOf(dashboardBody, "widgets")) {
            Map<String, Object> widget = asMap(entry);
            if (title.equals(widget.get("title"))) {
                return widget;
            }
        }
        throw new AssertionError("widget not found: " + title);
    }

    protected static List<UUID> uuidListOf(Object value) {
        assertThat(value).isInstanceOf(List.class);
        List<UUID> result = new ArrayList<>();
        for (Object entry : (List<?>) value) {
            result.add(UUID.fromString((String) entry));
        }
        return result;
    }

    protected static Map<String, Object> cubeQueryBody(
            List<UUID> dimensions, List<UUID> measures) {
        return mapOf("dimensions", dimensions, "measures", measures);
    }

    protected record CubeFixture(
            UUID id, Map<String, UUID> dimensions, Map<String, UUID> measures, String code) {
    }
}
