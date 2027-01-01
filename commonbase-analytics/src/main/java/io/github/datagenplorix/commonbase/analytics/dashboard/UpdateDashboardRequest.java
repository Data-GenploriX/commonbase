package io.github.datagenplorix.commonbase.analytics.dashboard;

import java.util.List;

/**
 * {@code PUT /api/v1/analytics/dashboards/{id}} request body. {@code code} is
 * immutable. A present {@code widgets} array synchronizes the widgets: entries
 * with an id are kept/updated, entries without an id are added and existing
 * widgets missing from the array are deleted. An absent {@code widgets}
 * property keeps all existing widgets unchanged.
 */
public record UpdateDashboardRequest(
        String name,
        String description,
        Boolean enabled,
        List<DashboardWidgetRequest> widgets) {
}
