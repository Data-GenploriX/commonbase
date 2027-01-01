package io.github.datagenplorix.commonbase.analytics.dashboard;

import java.util.List;

/**
 * {@code POST /api/v1/analytics/dashboards} request body.
 */
public record CreateDashboardRequest(
        String code,
        String name,
        String description,
        Boolean enabled,
        List<DashboardWidgetRequest> widgets) {
}
