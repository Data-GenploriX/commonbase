package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.UUID;

/**
 * Measure entry of a cube create/update request. On update a present
 * {@code id} keeps the existing measure (stable UUID); an absent {@code id}
 * adds a new measure.
 */
public record CubeMeasureRequest(
        UUID id,
        String name,
        UUID fieldId,
        String aggregation,
        String description) {
}
