package io.github.datagenplorix.commonbase.governance.catalog;

import java.time.Instant;
import java.util.List;

import io.github.datagenplorix.commonbase.governance.classification.ClassificationView;

/**
 * Physical column / logical field view.
 */
public record ColumnView(
        String id,
        String assetId,
        String name,
        String physicalName,
        int ordinalPosition,
        String dataType,
        Boolean nullable,
        String defaultValue,
        String expression,
        String sourceComment,
        String description,
        boolean active,
        Instant lastSeenAt,
        List<ClassificationView> classifications,
        Instant createdAt,
        Instant updatedAt) {
}
