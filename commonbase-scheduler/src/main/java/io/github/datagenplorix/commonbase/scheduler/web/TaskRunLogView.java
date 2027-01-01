package io.github.datagenplorix.commonbase.scheduler.web;

import java.time.Instant;

/**
 * REST representation of one run log entry.
 */
public record TaskRunLogView(
        Long id,
        String runId,
        int attempt,
        String level,
        String message,
        Instant createdAt) {
}
