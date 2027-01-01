package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.UUID;

/**
 * Dimension entry of a cube create/update request. On update a present
 * {@code id} keeps the existing dimension (stable UUID); an absent {@code id}
 * adds a new dimension.
 */
public record CubeDimensionRequest(
        UUID id,
        String name,
        UUID fieldId,
        String description) {
}
