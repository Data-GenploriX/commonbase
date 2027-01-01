package io.github.datagenplorix.commonbase.market.product;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Management detail of a product ({@code GET /api/v1/market/products/{id}} and
 * every product mutation response): the same fields as {@link ProductView}
 * plus the immutable version history ordered by version number descending.
 */
public record ProductDetailView(
        UUID id,
        String code,
        String name,
        String description,
        String category,
        List<String> tags,
        UUID datasetId,
        String datasetCode,
        String datasetName,
        List<UUID> fieldIds,
        List<AllowedFieldView> allowedFields,
        String deliveryMode,
        String status,
        UUID pendingVersionId,
        UUID publishedVersionId,
        int latestVersionNo,
        String latestVersionStatus,
        Integer publishedVersionNo,
        String createdBy,
        String updatedBy,
        Instant createdAt,
        Instant updatedAt,
        List<ProductVersionView> versions) {
}
