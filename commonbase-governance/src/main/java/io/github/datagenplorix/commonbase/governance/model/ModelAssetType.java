package io.github.datagenplorix.commonbase.governance.model;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Asset types managed by Phase 4B. Physical tables/views are synchronized by
 * Phase 4A and are not valid here.
 */
public enum ModelAssetType {
    LOGICAL_MODEL,
    WIDE_TABLE;

    public static ModelAssetType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException("assetType is required and must be LOGICAL_MODEL or WIDE_TABLE");
        }
        try {
            return ModelAssetType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("assetType must be LOGICAL_MODEL or WIDE_TABLE");
        }
    }
}
