package io.github.datagenplorix.commonbase.governance.catalog;

import java.time.Instant;
import java.util.List;

import io.github.datagenplorix.commonbase.governance.classification.ClassificationView;

/**
 * Catalog asset view returned by the asset list and detail endpoints.
 */
public record AssetView(
        String id,
        String assetType,
        String code,
        String name,
        String description,
        Long sourceId,
        String sourceCode,
        String sourceType,
        String sourceName,
        String schemaName,
        String physicalName,
        String definitionSql,
        Long targetSourceId,
        String targetTableName,
        String sourceComment,
        boolean enabled,
        boolean active,
        Instant lastSeenAt,
        long columnCount,
        List<ClassificationView> classifications,
        Instant createdAt,
        Instant updatedAt) {
}
