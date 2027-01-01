package io.github.datagenplorix.commonbase.market.common;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Text and collection helpers shared by the market services. All request text
 * is trimmed and length-bounded so it fits the market tables and error messages
 * stay consistent with the rest of the platform.
 */
public final class MarketText {

    private static final Pattern CODE_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*");

    private MarketText() {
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
     * Product codes are stable, human-readable identifiers: at most 128
     * characters, starting with a letter or digit and containing only letters,
     * digits, '.', '_' or '-'.
     */
    public static String requireCode(String raw) {
        String value = requireText(raw, "code", 128);
        if (!CODE_PATTERN.matcher(value).matches()) {
            throw new BadRequestException(
                    "code must start with a letter or digit and contain only letters, digits, '.', '_' or '-'");
        }
        return value;
    }

    /**
     * Normalizes a tag list: at most 16 distinct tags of at most 64 characters
     * each. The returned list preserves request order and is never null.
     */
    public static List<String> normalizeTags(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        if (raw.size() > 16) {
            throw new BadRequestException("tags must contain at most 16 entries");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String entry : raw) {
            if (entry == null || entry.isBlank()) {
                throw new BadRequestException("tags must not contain blank entries");
            }
            String tag = entry.trim();
            if (tag.length() > 64) {
                throw new BadRequestException("each tag must be at most 64 characters");
            }
            if (tag.indexOf('\n') >= 0 || tag.indexOf('\r') >= 0) {
                throw new BadRequestException("tags must not contain line breaks");
            }
            if (!seen.add(tag)) {
                throw new BadRequestException("duplicate tag: " + tag);
            }
        }
        return List.copyOf(seen);
    }

    /**
     * Validates a product allowed-field list: non-empty, at most 200 unique
     * field UUIDs. Dataset membership is checked by the product service.
     */
    public static List<UUID> requireFieldIds(List<UUID> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new BadRequestException("fieldIds is required and must not be empty");
        }
        if (raw.size() > 200) {
            throw new BadRequestException("fieldIds must contain at most 200 entries");
        }
        Set<UUID> seen = new LinkedHashSet<>();
        List<UUID> result = new ArrayList<>(raw.size());
        for (UUID fieldId : raw) {
            if (fieldId == null) {
                throw new BadRequestException("fieldIds must not contain null");
            }
            if (!seen.add(fieldId)) {
                throw new BadRequestException("duplicate fieldId: " + fieldId);
            }
            result.add(fieldId);
        }
        return List.copyOf(result);
    }

    /**
     * Actor names persisted in created_by/updated_by or captured on audit
     * events. Anonymous callers map to {@code system}.
     */
    public static String actor(String raw, int maxLength) {
        if (raw == null || raw.isBlank()) {
            return "system";
        }
        String value = raw.trim();
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /**
     * Bounds a free-text value copied into an audit detail (audit_log.detail is
     * 1024 characters; details are capped at 1000).
     */
    public static String limit(String raw, int maxLength) {
        if (raw == null) {
            return "";
        }
        return raw.length() <= maxLength ? raw : raw.substring(0, maxLength);
    }
}
