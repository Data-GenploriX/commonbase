package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.List;

/**
 * {@code PUT /api/v1/analytics/cubes/{id}} request body. {@code code} and
 * {@code datasetId} are immutable. A present {@code dimensions}/{@code measures}
 * array synchronizes that list: entries with an id are kept/updated, entries
 * without an id are added and existing entries missing from the array are
 * deleted. An absent array keeps the existing entries unchanged.
 */
public record UpdateCubeRequest(
        String name,
        String description,
        Boolean enabled,
        List<CubeDimensionRequest> dimensions,
        List<CubeMeasureRequest> measures) {
}
