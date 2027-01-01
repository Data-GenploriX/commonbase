package io.github.datagenplorix.commonbase.analytics.dashboard;

import java.util.List;
import java.util.UUID;

/**
 * Widget entry of a dashboard create/update request. On update a present
 * {@code id} keeps the existing widget (stable UUID); an absent {@code id}
 * adds a new widget. On update, absent scalar fields keep the existing widget
 * values; positions of new widgets default to x=0, y=0, width=6, height=4.
 */
public record DashboardWidgetRequest(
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
}
