package io.github.datagenplorix.commonbase.governance.lineage;

import java.time.Instant;
import java.util.UUID;

/**
 * REST representation of a lineage edge (LineageEdgeView in
 * docs/architecture/phase-4.md). For asset-level edges derived from column
 * edges, {@code id} is the representative column edge id.
 */
public record LineageEdgeView(
        long id,
        String sourceType,
        UUID sourceId,
        String targetType,
        UUID targetId,
        String origin,
        String description,
        Instant createdAt) {
}
