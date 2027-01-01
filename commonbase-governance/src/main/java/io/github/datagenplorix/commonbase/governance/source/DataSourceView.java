package io.github.datagenplorix.commonbase.governance.source;

import java.time.Instant;

/**
 * Public data source representation. It exposes {@code hasPassword} but never
 * the password or its cipher.
 */
public record DataSourceView(
        Long id,
        String code,
        String name,
        String sourceType,
        String jdbcUrl,
        String username,
        boolean hasPassword,
        String description,
        boolean enabled,
        Instant lastSyncAt,
        String lastSyncStatus,
        String lastSyncMessage,
        Instant createdAt,
        Instant updatedAt) {
}
