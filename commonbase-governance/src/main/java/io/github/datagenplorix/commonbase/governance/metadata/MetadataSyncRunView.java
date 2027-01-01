package io.github.datagenplorix.commonbase.governance.metadata;

import java.time.Instant;
import java.util.List;

/**
 * Public sync run representation. {@code requestedSchemas} is empty when the
 * run used the default scope (all non-system schemas).
 */
public record MetadataSyncRunView(
        Long id,
        Long sourceId,
        String status,
        List<String> requestedSchemas,
        Instant startedAt,
        Instant finishedAt,
        int tableCount,
        int columnCount,
        String errorMessage,
        String requestedBy) {
}
