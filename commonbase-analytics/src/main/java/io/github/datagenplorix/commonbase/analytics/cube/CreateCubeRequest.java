package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.List;
import java.util.UUID;

/**
 * {@code POST /api/v1/analytics/cubes} request body. Dimensions and measures
 * are optional lists individually but at least one of them must be non-empty;
 * a cube with only measures (no dimensions) is valid.
 */
public record CreateCubeRequest(
        String code,
        String name,
        String description,
        UUID datasetId,
        Boolean enabled,
        List<CubeDimensionRequest> dimensions,
        List<CubeMeasureRequest> measures) {
}
