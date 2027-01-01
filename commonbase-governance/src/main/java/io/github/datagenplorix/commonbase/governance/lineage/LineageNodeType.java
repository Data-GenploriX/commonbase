package io.github.datagenplorix.commonbase.governance.lineage;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Node kind of a lineage edge endpoint: an asset or a column.
 */
public enum LineageNodeType {
    ASSET,
    COLUMN;

    public static LineageNodeType parse(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException(field + " is required and must be ASSET or COLUMN");
        }
        try {
            return LineageNodeType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException(field + " must be ASSET or COLUMN");
        }
    }
}
