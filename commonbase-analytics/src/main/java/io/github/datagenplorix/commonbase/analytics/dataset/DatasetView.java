package io.github.datagenplorix.commonbase.analytics.dataset;

import java.time.Instant;
import java.util.UUID;

/**
 * List item of {@code GET /api/v1/analytics/datasets}. {@code fieldCount} is
 * the total number of fields in the dataset (not filtered by data policies);
 * field-level visibility is only applied by the dataset detail endpoint.
 */
public record DatasetView(
        UUID id,
        String code,
        String name,
        String description,
        UUID assetId,
        String assetCode,
        String assetName,
        String assetType,
        Long sourceId,
        String sourceName,
        boolean enabled,
        long fieldCount,
        Instant createdAt,
        Instant updatedAt) {
}
