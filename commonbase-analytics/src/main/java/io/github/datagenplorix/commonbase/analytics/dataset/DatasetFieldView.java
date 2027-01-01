package io.github.datagenplorix.commonbase.analytics.dataset;

import java.time.Instant;
import java.util.UUID;

/**
 * Dataset field view. {@code masked}/{@code maskType} reflect the current
 * user's QUERY data policy for the field's
 * {@code [DATASET, TABLE, COLUMN]} path.
 */
public record DatasetFieldView(
        UUID id,
        String name,
        String description,
        String dataType,
        UUID sourceColumnId,
        String sourceColumnName,
        String sourceColumnPhysicalName,
        int ordinalPosition,
        boolean masked,
        String maskType,
        Instant createdAt,
        Instant updatedAt) {
}
