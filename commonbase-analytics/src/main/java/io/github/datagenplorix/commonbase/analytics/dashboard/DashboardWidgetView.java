package io.github.datagenplorix.commonbase.analytics.dashboard;

import java.util.List;
import java.util.UUID;

/**
 * Dashboard widget view. {@code dimensions}/{@code measures} are the selected
 * cube dimension/measure ids in their original selection order.
 */
public record DashboardWidgetView(
        UUID id,
        String title,
        String chartType,
        UUID cubeId,
        String cubeName,
        List<UUID> dimensions,
        List<UUID> measures,
        int positionX,
        int positionY,
        int width,
        int height) {
}
