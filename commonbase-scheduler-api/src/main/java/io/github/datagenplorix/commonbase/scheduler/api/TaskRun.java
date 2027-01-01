package io.github.datagenplorix.commonbase.scheduler.api;

import java.time.Instant;
import java.util.UUID;

/**
 * One logical run of a task. A run may be attempted several times; attempts
 * share the run id and the idempotency key.
 */
public record TaskRun(
        Long id,
        UUID runId,
        String taskCode,
        TriggerType triggerType,
        TaskStatus status,
        int attempt,
        String idempotencyKey,
        Instant scheduledFireTime,
        Instant startedAt,
        Instant finishedAt,
        String errorMessage,
        Instant createdAt) {

    public boolean isActive() {
        return status != null && status.isActive();
    }
}
