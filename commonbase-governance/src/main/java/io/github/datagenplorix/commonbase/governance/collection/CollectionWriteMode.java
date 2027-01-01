package io.github.datagenplorix.commonbase.governance.collection;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Write mode of a collection copy: replace the whole target table or append.
 */
public enum CollectionWriteMode {
    FULL_OVERWRITE,
    APPEND;

    public static CollectionWriteMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException(
                    "writeMode is required and must be FULL_OVERWRITE or APPEND");
        }
        try {
            return CollectionWriteMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("writeMode must be FULL_OVERWRITE or APPEND");
        }
    }
}
