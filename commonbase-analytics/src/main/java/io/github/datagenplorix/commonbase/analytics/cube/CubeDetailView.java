package io.github.datagenplorix.commonbase.analytics.cube;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Cube detail including dimensions and measures in ordinal order.
 */
public record CubeDetailView(
        UUID id,
        String code,
        String name,
        String description,
        UUID datasetId,
        String datasetName,
        boolean enabled,
        long dimensionCount,
        long measureCount,
        Instant createdAt,
        Instant updatedAt,
        List<CubeDimensionView> dimensions,
        List<CubeMeasureView> measures) {
}
