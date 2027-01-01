package io.github.datagenplorix.commonbase.market.product;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Management list item of a product ({@code GET /api/v1/market/products}).
 * The definition fields ({@code datasetId}, {@code fieldIds}, {@code deliveryMode},
 * {@code allowedFields}) describe the current editable definition; catalog and
 * delivery read the published version snapshot instead.
 *
 * <p>{@code latestVersionNo=0} means the product has never been submitted;
 * {@code latestVersionStatus} is then {@code null}. {@code publishedVersionNo}
 * is {@code null} when the product has never been published.</p>
 */
public record ProductView(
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
        Instant updatedAt) {
}
