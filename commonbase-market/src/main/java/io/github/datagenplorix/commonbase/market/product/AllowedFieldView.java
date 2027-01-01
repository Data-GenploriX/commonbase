package io.github.datagenplorix.commonbase.market.product;

import java.util.UUID;

/**
 * One allowed field of a product (or a product version snapshot) resolved
 * against the bound dataset.
 *
 * <p>Catalog views evaluate the current user's QUERY data policy: DENY fields
 * are omitted, MASK fields carry {@code masked=true} and the {@code maskType}.
 * Management views return the full definition metadata with {@code masked=false}
 * and {@code maskType=null}; row-level data policy is still enforced by the
 * engine at delivery time.</p>
 */
public record AllowedFieldView(
        UUID fieldId,
        String fieldName,
        String dataType,
        String description,
        boolean masked,
        String maskType) {
}
