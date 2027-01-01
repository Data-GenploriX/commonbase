package io.github.datagenplorix.commonbase.market.product;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Catalog detail ({@code GET /api/v1/market/catalog/{id}}). It has the same
 * fields as {@link ProductCatalogView}: only PUBLISHED products resolve, and
 * the published version snapshot is the source of allowed fields and delivery
 * mode. {@code allowedFields} is evaluated with the QUERY action and
 * {@code exportAllowedFields} with the EXPORT action; both come from the
 * frozen field binding snapshot and are only exposed while the current dataset
 * bindings still match it.
 */
public record ProductCatalogDetailView(
        UUID id,
        String code,
        String name,
        String description,
        String category,
        List<String> tags,
        UUID datasetId,
        String datasetCode,
        String datasetName,
        String deliveryMode,
        String status,
        UUID publishedVersionId,
        int versionNo,
        List<UUID> fieldIds,
        List<AllowedFieldView> allowedFields,
        List<AllowedFieldView> exportAllowedFields,
        Instant updatedAt) {
}
