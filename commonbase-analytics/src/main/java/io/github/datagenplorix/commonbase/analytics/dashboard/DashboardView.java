package io.github.datagenplorix.commonbase.analytics.dashboard;

import java.time.Instant;
import java.util.UUID;

/**
 * List item of {@code GET /api/v1/analytics/dashboards}.
 */
public record DashboardView(
        UUID id,
        String code,
        String name,
        String description,
        boolean enabled,
        long widgetCount,
        Instant createdAt,
        Instant updatedAt) {
}
