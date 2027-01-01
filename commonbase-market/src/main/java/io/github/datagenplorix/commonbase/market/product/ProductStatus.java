package io.github.datagenplorix.commonbase.market.product;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Product lifecycle status stored in {@code mkt_product.status}.
 *
 * <pre>
 * DRAFT --submit--> PENDING_REVIEW --approve--> PUBLISHED --offline--> OFFLINE
 *                       |--reject--> DRAFT (never published) / OFFLINE (had a published version)
 * DRAFT/OFFLINE --submit--> PENDING_REVIEW
 * </pre>
 */
public enum ProductStatus {

    DRAFT,
    PENDING_REVIEW,
    PUBLISHED,
    OFFLINE;

    /** Parses an optional list-filter value; {@code null}/blank means no filter. */
    public static ProductStatus parseFilter(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ProductStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException(
                    "unsupported product status: " + raw
                            + " (allowed: DRAFT, PENDING_REVIEW, PUBLISHED, OFFLINE)");
        }
    }

    /** @return whether the current definition may be edited or resubmitted */
    public boolean editable() {
        return this == DRAFT || this == OFFLINE;
    }
}
