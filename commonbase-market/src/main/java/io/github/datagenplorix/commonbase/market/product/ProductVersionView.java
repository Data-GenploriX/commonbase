package io.github.datagenplorix.commonbase.market.product;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Immutable submitted version snapshot of a product. Only present in
 * {@link ProductDetailView#versions()}.
 */
public record ProductVersionView(
        UUID id,
        int versionNo,
        UUID datasetId,
        List<UUID> fieldIds,
        String deliveryMode,
        String status,
        String submittedBy,
        Instant submittedAt,
        String reviewedBy,
        Instant reviewedAt,
        String reviewComment,
        Instant createdAt) {
}
