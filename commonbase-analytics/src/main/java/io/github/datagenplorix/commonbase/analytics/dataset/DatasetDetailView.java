package io.github.datagenplorix.commonbase.analytics.dataset;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Dataset detail. {@code fields} is filtered for the current user with the
 * QUERY action: DENY fields are omitted, MASK fields are returned with
 * {@code masked=true} and their mask type.
 */
public record DatasetDetailView(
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
        Instant updatedAt,
        List<DatasetFieldView> fields) {
}
