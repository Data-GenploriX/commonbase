package io.github.datagenplorix.commonbase.governance.collection;

import java.time.Instant;
import java.util.UUID;

/**
 * REST representation of one collection run (CollectionRunView in
 * docs/architecture/phase-7.md). {@code runId} is the scheduler run UUID.
 */
public record CollectionRunView(
        UUID runId,
        UUID collectionId,
        String taskCode,
        String status,
        long rowsRead,
        long rowsWritten,
        String errorMessage,
        Instant startedAt,
        Instant finishedAt,
        Instant createdAt,
        String createdBy) {
}
