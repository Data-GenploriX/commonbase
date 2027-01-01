package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Whitelisted cube measure aggregations. Only these SQL aggregate functions
 * are ever emitted by the cube query planner.
 */
public enum CubeAggregation {

    SUM,
    COUNT,
    AVG,
    MIN,
    MAX;

    public static CubeAggregation parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException("aggregation is required");
        }
        try {
            return CubeAggregation.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("unsupported aggregation: " + raw
                    + " (allowed: SUM, COUNT, AVG, MIN, MAX)");
        }
    }

    public String sqlFunction() {
        return name();
    }
}
