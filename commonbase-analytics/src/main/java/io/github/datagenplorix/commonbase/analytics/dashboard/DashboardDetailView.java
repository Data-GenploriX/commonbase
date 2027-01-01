package io.github.datagenplorix.commonbase.analytics.dashboard;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Dashboard detail including widgets ordered by positionY then positionX.
 */
public record DashboardDetailView(
        UUID id,
        String code,
        String name,
        String description,
        boolean enabled,
        long widgetCount,
        Instant createdAt,
        Instant updatedAt,
        List<DashboardWidgetView> widgets) {
}
