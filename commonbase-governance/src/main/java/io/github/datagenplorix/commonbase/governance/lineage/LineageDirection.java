package io.github.datagenplorix.commonbase.governance.lineage;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Traversal direction of a lineage graph query.
 */
public enum LineageDirection {
    UPSTREAM,
    DOWNSTREAM,
    BOTH;

    public static LineageDirection parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return BOTH;
        }
        try {
            return LineageDirection.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("direction must be UPSTREAM, DOWNSTREAM or BOTH");
        }
    }
}
