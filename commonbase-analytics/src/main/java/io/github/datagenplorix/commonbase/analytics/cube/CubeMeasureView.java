package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.UUID;

/**
 * Cube measure view. {@code fieldName} is the name of the dataset field the
 * measure maps to.
 */
public record CubeMeasureView(
        UUID id,
        String name,
        UUID fieldId,
        String fieldName,
        String aggregation,
        String description,
        int ordinalPosition) {
}
