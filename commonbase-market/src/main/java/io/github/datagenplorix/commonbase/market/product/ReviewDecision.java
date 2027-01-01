package io.github.datagenplorix.commonbase.market.product;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Review decision of {@code POST /products/{id}/review}: {@code APPROVE}
 * publishes the pending version, {@code REJECT} returns the product to DRAFT
 * (never published) or OFFLINE (had a historical published version).
 */
public enum ReviewDecision {

    APPROVE,
    REJECT;

    public static ReviewDecision parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException("decision is required (allowed: APPROVE, REJECT)");
        }
        try {
            return ReviewDecision.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("unsupported review decision: " + raw + " (allowed: APPROVE, REJECT)");
        }
    }
}
