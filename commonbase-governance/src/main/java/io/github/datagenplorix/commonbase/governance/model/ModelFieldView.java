package io.github.datagenplorix.commonbase.governance.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * REST representation of a model field (ModelFieldView in
 * docs/architecture/phase-4.md). {@code id} is the stable {@code gov_column.id}
 * and {@code sourceColumnIds} are the upstream columns recorded in
 * {@code gov_lineage_edge}.
 */
public record ModelFieldView(
        UUID id,
        UUID assetId,
        String name,
        String dataType,
        String expression,
        String description,
        int ordinalPosition,
        boolean active,
        List<UUID> sourceColumnIds,
        Instant createdAt,
        Instant updatedAt) {
}
