package io.github.datagenplorix.commonbase.governance.model;

import java.time.Instant;
import java.util.UUID;

/**
 * REST representation of a logical model or wide table (ModelView in
 * docs/architecture/phase-4.md).
 */
public record ModelView(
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
        Instant updatedAt) {
}
