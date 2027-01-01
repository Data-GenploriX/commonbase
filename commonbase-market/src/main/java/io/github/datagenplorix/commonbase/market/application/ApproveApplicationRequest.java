package io.github.datagenplorix.commonbase.market.application;

import java.time.OffsetDateTime;

/**
 * {@code POST /api/v1/market/applications/{id}/approve} request body. The
 * whole body is optional.
 *
 * @param comment   optional review comment, at most 1024 characters
 * @param expiresAt optional expiry override (ISO-8601 offset or {@code Z});
 *                  when omitted the application's requested expiry is used,
 *                  falling back to 30 days from approval
 */
public record ApproveApplicationRequest(
        String comment,
        OffsetDateTime expiresAt) {
}
