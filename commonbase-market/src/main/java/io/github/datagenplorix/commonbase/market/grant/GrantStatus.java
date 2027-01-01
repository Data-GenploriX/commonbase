package io.github.datagenplorix.commonbase.market.grant;

import java.time.Instant;
import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Effective grant status. The database stores only {@code ACTIVE} and
 * {@code REVOKED}; expiry is derived from {@code expires_at} on read.
 *
 * <ul>
 *   <li>{@code REVOKED} — explicitly revoked (wins over expiry);</li>
 *   <li>{@code EXPIRED} — stored ACTIVE with {@code expires_at <= now};</li>
 *   <li>{@code ACTIVE} — stored ACTIVE and not yet expired.</li>
 * </ul>
 *
 * <p>Delivery additionally requires {@code starts_at <= now}; a grant whose
 * start is in the future is not usable but is not reported as EXPIRED.</p>
 */
public enum GrantStatus {

    ACTIVE,
    REVOKED,
    EXPIRED;

    /** Effective status of a stored grant row at the supplied instant. */
    public static GrantStatus effective(String storedStatus, Instant expiresAt, Instant now) {
        if ("REVOKED".equals(storedStatus)) {
            return REVOKED;
        }
        if (expiresAt == null || !expiresAt.isAfter(now)) {
            return EXPIRED;
        }
        return ACTIVE;
    }

    /** Parses an optional list-filter value; {@code null}/blank means no filter. */
    public static GrantStatus parseFilter(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return GrantStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException(
                    "unsupported grant status: " + raw
                            + " (allowed: ACTIVE, REVOKED, EXPIRED)");
        }
    }
}
