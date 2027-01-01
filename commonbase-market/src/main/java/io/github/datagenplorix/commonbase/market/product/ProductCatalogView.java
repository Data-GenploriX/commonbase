package io.github.datagenplorix.commonbase.market.product;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Catalog list item ({@code GET /api/v1/market/catalog}). Only PUBLISHED
 * products are exposed and the data always comes from the published version
 * snapshot ({@code publishedVersionId}).
 *
 * <p>{@code allowedFields} is evaluated for the current user with the QUERY
 * data policy: DENY fields are omitted and MASK fields carry {@code masked=true}
 * with the mask type. {@code fieldIds} lists the visible allowed field IDs in
 * snapshot order. The data policy remains authoritative at delivery time; a
 * FILE export is evaluated with the EXPORT action by the engine.</p>
 *
 * <p>{@code exportAllowedFields} has the same shape but is evaluated with the
 * EXPORT action, so a FILE product's UI can offer exactly the fields the engine
 * will allow in a CSV export (a field may be QUERY DENY / EXPORT ALLOW or the
 * other way round, and mask types can differ per action). Field metadata comes
 * from the frozen version binding snapshot and only consistent bindings are
 * exposed: if the dataset mapping changed after publication, the product is
 * left out of the catalog until a new version is resubmitted and approved.</p>
 */
public record ProductCatalogView(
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
