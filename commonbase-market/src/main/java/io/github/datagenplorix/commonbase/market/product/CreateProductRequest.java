package io.github.datagenplorix.commonbase.market.product;

import java.util.List;
import java.util.UUID;

/**
 * {@code POST /api/v1/market/products} request body.
 *
 * @param code         stable product code, unique and immutable after creation
 * @param name         display name
 * @param description  optional description
 * @param category     optional category
 * @param tags         optional tag list (stored as a JSON array text)
 * @param datasetId    bound dataset UUID; must be queryable
 * @param fieldIds     non-empty unique allowed dataset field UUIDs
 * @param deliveryMode {@code API} or {@code FILE}
 */
public record CreateProductRequest(
        String code,
        String name,
        String description,
        String category,
        List<String> tags,
        UUID datasetId,
        List<UUID> fieldIds,
        String deliveryMode) {
}
