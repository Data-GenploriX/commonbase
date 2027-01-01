package io.github.datagenplorix.commonbase.market.application;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * {@code POST /api/v1/market/applications} request body.
 *
 * @param productId          PUBLISHED product to apply for
 * @param purpose            required usage description, at most 1024 characters
 * @param requestedExpiresAt optional desired grant expiry (ISO-8601 offset or
 *                           {@code Z}); must be in the future
 */
public record ApplicationRequest(
        UUID productId,
        String purpose,
        OffsetDateTime requestedExpiresAt) {
}
