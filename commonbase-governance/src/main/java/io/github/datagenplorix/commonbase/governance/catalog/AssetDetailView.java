package io.github.datagenplorix.commonbase.governance.catalog;

import java.time.Instant;
import java.util.List;

import io.github.datagenplorix.commonbase.governance.classification.ClassificationView;

/**
 * {@code AssetView} plus {@code columns} and {@code indexes}. The fields are
 * flattened so the JSON shape matches {@code AssetView} with two extra
 * properties.
 */
public record AssetDetailView(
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
        Instant updatedAt,
        List<ColumnView> columns,
        List<AssetIndexView> indexes) {
}
