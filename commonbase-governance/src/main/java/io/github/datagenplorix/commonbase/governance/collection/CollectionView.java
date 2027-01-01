package io.github.datagenplorix.commonbase.governance.collection;

import java.time.Instant;
import java.util.UUID;

/**
 * REST representation of a collection definition (CollectionView in
 * docs/architecture/phase-7.md).
 */
public record CollectionView(
        UUID id,
        String code,
        String name,
        String description,
        UUID sourceAssetId,
        String sourceAssetName,
        Long targetSourceId,
        String targetSourceName,
        String targetSchemaName,
        String targetTableName,
        String writeMode,
        boolean createTarget,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt) {
}
