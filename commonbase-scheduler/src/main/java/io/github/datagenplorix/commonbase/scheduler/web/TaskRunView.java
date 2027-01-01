package io.github.datagenplorix.commonbase.scheduler.web;

import java.time.Instant;

import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;

/**
 * REST representation of one task run.
 */
public record TaskRunView(
        Long id,
        String runId,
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

    public static TaskRunView from(TaskRun run) {
        return new TaskRunView(
                run.id(),
                run.runId() == null ? null : run.runId().toString(),
                run.taskCode(),
                run.triggerType(),
                run.status(),
                run.attempt(),
                run.idempotencyKey(),
                run.scheduledFireTime(),
                run.startedAt(),
                run.finishedAt(),
                run.errorMessage(),
                run.createdAt());
    }
}
