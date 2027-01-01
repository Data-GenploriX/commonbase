package io.github.datagenplorix.commonbase.market.application;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Application lifecycle status stored in
 * {@code mkt_product_application.status}: {@code PENDING} → {@code APPROVED} /
 * {@code REJECTED} / {@code CANCELLED}.
 */
public enum ApplicationStatus {

    PENDING,
    APPROVED,
    REJECTED,
    CANCELLED;

    /** Parses an optional list-filter value; {@code null}/blank means no filter. */
    public static ApplicationStatus parseFilter(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ApplicationStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException(
                    "unsupported application status: " + raw
                            + " (allowed: PENDING, APPROVED, REJECTED, CANCELLED)");
        }
    }
}
