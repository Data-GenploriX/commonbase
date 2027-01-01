package io.github.datagenplorix.commonbase.analytics.common;

import java.nio.charset.StandardCharsets;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Small text helpers shared by the analytics services. All request text is
 * trimmed and length-bounded so it fits the analytics tables and error messages
 * stay consistent with the rest of the platform.
 */
public final class AnalyticsText {

    private AnalyticsText() {
    }

    public static String requireText(String raw, String field, int maxLength) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException(field + " is required");
        }
        String value = raw.trim();
        if (value.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return value;
    }

    public static String optionalText(String raw, String field, int maxLength) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return value;
    }

    /**
     * Validates an identifier that becomes a SQL result column label (dataset
     * field alias, cube dimension/measure output name). The value is trimmed
     * and its UTF-8 byte length is bounded to fit the strictest supported
     * source identifier limit (PostgreSQL identifiers are limited to 63
     * bytes); identifiers are always quoted in generated SQL, so only the
     * length needs a guard.
     */
    public static String requireIdentifier(String raw, String field, int maxBytes) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException(field + " is required");
        }
        String value = raw.trim();
        int bytes = value.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > maxBytes) {
            throw new BadRequestException(
                    field + " must be at most " + maxBytes + " UTF-8 bytes");
        }
        return value;
    }

    /**
     * Trims a value copied from governance metadata and bounds it to the
     * analytics column length; falls back to {@code null} for blank text.
     */
    public static String truncate(String raw, int maxLength) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /**
     * Actor names are persisted in {@code created_by}/{@code updated_by}
     * (64 characters) and audit rows; anonymous callers map to {@code system}.
     */
    public static String actor(String actor, int maxLength) {
        if (actor == null || actor.isBlank()) {
            return "system";
        }
        String value = actor.trim();
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
