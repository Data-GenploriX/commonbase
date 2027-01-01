package io.github.datagenplorix.commonbase.governance.quality;

import java.time.Instant;
import java.util.UUID;

/**
 * REST representation of one quality check batch (QualityCheckRunView in
 * docs/architecture/phase-7.md). {@code runId} is the scheduler run UUID; a
 * rule-level run has no {@code assetId}, an asset-level batch records it.
 */
public record QualityCheckRunView(
        UUID runId,
        String taskCode,
        UUID assetId,
        int ruleCount,
        int passedCount,
        int failedCount,
        int errorCount,
        String status,
        String message,
        Instant startedAt,
        Instant finishedAt,
        Instant createdAt,
        String createdBy) {
}
