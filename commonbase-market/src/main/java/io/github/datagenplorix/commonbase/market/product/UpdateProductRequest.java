package io.github.datagenplorix.commonbase.market.product;

import java.util.List;
import java.util.UUID;

/**
 * {@code PUT /api/v1/market/products/{id}} request body. The update replaces
 * the editable definition: optional {@code description}/{@code category}/
 * {@code tags} omitted from the body are cleared. {@code code} is immutable;
 * it may be omitted or repeated unchanged.
 */
public record UpdateProductRequest(
        String code,
        String name,
        String description,
        String category,
        List<String> tags,
        UUID datasetId,
        List<UUID> fieldIds,
        String deliveryMode) {
}
