package io.github.datagenplorix.commonbase.governance.lineage;

import java.util.UUID;

/**
 * Request body for manually creating a lineage edge. The origin is always
 * {@code MANUAL}.
 */
public record CreateLineageEdgeRequest(
        String sourceType,
        UUID sourceId,
        String targetType,
        UUID targetId,
        String description) {
}
