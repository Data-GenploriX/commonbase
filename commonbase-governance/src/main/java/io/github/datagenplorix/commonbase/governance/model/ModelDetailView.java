package io.github.datagenplorix.commonbase.governance.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Model view plus its fields (ModelDetailView in docs/architecture/phase-4.md).
 */
public record ModelDetailView(
        UUID id,
        String assetType,
        String code,
        String name,
        String description,
        boolean enabled,
        String definitionSql,
        Long targetSourceId,
        String targetTableName,
        Long executionSourceId,
        String targetSchemaName,
        UUID materializedAssetId,
        Instant materializedAt,
        Instant createdAt,
        Instant updatedAt,
        List<ModelFieldView> fields) {
}
