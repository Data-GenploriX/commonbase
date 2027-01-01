package io.github.datagenplorix.commonbase.analytics.cube;

import java.time.Instant;
import java.util.UUID;

/**
 * List item of {@code GET /api/v1/analytics/cubes}.
 */
public record CubeView(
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
        Instant updatedAt) {
}
