package io.github.datagenplorix.commonbase.analytics.dashboard;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Whitelisted dashboard widget chart types.
 */
public enum ChartType {

    TABLE,
    LINE,
    BAR;

    public static ChartType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException("chartType is required");
        }
        try {
            return ChartType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException(
                    "unsupported chartType: " + raw + " (allowed: TABLE, LINE, BAR)");
        }
    }
}
