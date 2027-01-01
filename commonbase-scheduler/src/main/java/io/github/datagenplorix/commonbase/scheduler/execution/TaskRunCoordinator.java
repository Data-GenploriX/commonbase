package io.github.datagenplorix.commonbase.scheduler.execution;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Entry point for creating runs (manual trigger and scheduled firing) and
 * handing them to the asynchronous executor. Per-task locks keep the
 * idempotency/concurrency checks consistent inside one JVM; the database
 * unique constraints and row locks cover multiple instances.
 */
@Component
public class TaskRunCoordinator {

    static final int MAX_IDEMPOTENCY_KEY_LENGTH = 512;

    private final TaskRunStore runStore;
    private final TaskRunExecutor executor;
    private final ConcurrentHashMap<String, ReentrantLock> taskLocks = new ConcurrentHashMap<>();

    public TaskRunCoordinator(TaskRunStore runStore, TaskRunExecutor executor) {
        this.runStore = runStore;
        this.executor = executor;
    }

    /**
     * Creates and starts one MANUAL run. A missing/blank key is replaced by a
     * UUID; an already used key raises {@code ConflictException}.
     */
    public TaskRun triggerManual(String taskCode, String idempotencyKey) {
        return triggerManual(taskCode, idempotencyKey, key -> runStore.createManualRun(taskCode, key));
    }

    /**
     * Variant used by {@code ManualTaskService}: the caller supplies the
     * (normally transactional) creator that persists any manual-only
     * definition change together with the QUEUED run and its latest snapshot.
     * The per-task lock is held while the creator runs, so concurrent manual
     * triggers for the same task serialize exactly like the REST trigger path;
     * the executor is only dispatched after the creator returned (i.e. after
     * its transaction committed). If the creator throws, nothing is dispatched
     * and the lock is released.
     */
    public TaskRun triggerManual(
            String taskCode, String idempotencyKey, Function<String, TaskRun> runCreator) {
        String key = normalizeIdempotencyKey(idempotencyKey);
        return withTaskLock(taskCode, () -> {
            TaskRun run = runCreator.apply(key);
            executor.submitInitial(run.runId());
            return run;
        });
    }

    /**
     * Handles one scheduled fire time: creates a CRON run unless the firing is
     * a duplicate or suppressed by the concurrency policy. Returns {@code null}
     * when the firing was skipped.
     */
    public TaskRun fireScheduled(String taskCode, Instant scheduledFireTime) {
        if (scheduledFireTime == null) {
            throw new IllegalArgumentException("scheduledFireTime is required");
        }
        return withTaskLock(taskCode, () -> {
            TaskRun run = runStore.createScheduledRun(taskCode, scheduledFireTime);
            if (run != null) {
                executor.submitInitial(run.runId());
            }
            return run;
        });
    }

    private static String normalizeIdempotencyKey(String value) {
        if (value == null || value.isBlank()) {
            return UUID.randomUUID().toString();
        }
        String trimmed = value.trim();
        if (trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new BadRequestException(
                    "idempotencyKey must be at most " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters");
        }
        return trimmed;
    }

    private <T> T withTaskLock(String taskCode, Supplier<T> action) {
        ReentrantLock lock = taskLocks.computeIfAbsent(taskCode, key -> new ReentrantLock());
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }
}
