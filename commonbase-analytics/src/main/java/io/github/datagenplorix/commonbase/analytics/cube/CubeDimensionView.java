package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.UUID;

/**
 * Cube dimension view. {@code fieldName} is the name of the dataset field the
 * dimension maps to.
 */
public record CubeDimensionView(
        UUID id,
        String name,
        UUID fieldId,
        String fieldName,
        String description,
        int ordinalPosition) {
}
