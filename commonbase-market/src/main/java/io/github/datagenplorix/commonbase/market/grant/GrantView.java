package io.github.datagenplorix.commonbase.market.grant;

import java.time.Instant;
import java.util.UUID;

/**
 * Grant view returned by {@code /grants/mine}, {@code /grants} and
 * {@code /grants/{id}/revoke}.
 *
 * <p>{@code status} is the effective status computed on read:
 * {@code ACTIVE} (stored active and not expired), {@code EXPIRED} (stored
 * active with {@code expiresAt <= now}) or {@code REVOKED} (explicitly
 * revoked). The database stores only ACTIVE/REVOKED.</p>
 */
public record GrantView(
        UUID id,
        UUID productId,
        String productCode,
        String productName,
        UUID applicationId,
        String subjectType,
        String subjectId,
        String status,
        Instant startsAt,
        Instant expiresAt,
        String grantedBy,
        String revokedBy,
        Instant revokedAt,
        Instant createdAt) {
}
