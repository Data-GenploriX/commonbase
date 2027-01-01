package io.github.datagenplorix.commonbase.scheduler.execution;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.mapper.TaskModelMapper;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * Transactional persistence operations for runs. Every state transition runs
 * in its own {@code REQUIRES_NEW} transaction so that:
 * <ul>
 *   <li>the run row is committed before the asynchronous worker starts;</li>
 *   <li>unique-key races surface as a clean conflict (manual trigger) or are
 *       skipped (duplicate cron firing) after rollback;</li>
 *   <li>a run cancellation triggered from a task-update transaction is visible
 *       to workers immediately.</li>
 * </ul>
 */
@Service
public class TaskRunStore {

    private static final Logger log = LoggerFactory.getLogger(TaskRunStore.class);

    private static final Set<TaskStatus> ACTIVE_STATUSES =
            EnumSet.of(TaskStatus.QUEUED, TaskStatus.RUNNING);
    private static final int MAX_ERROR_MESSAGE_LENGTH = 2048;
    static final String RETRY_CANCELED_MESSAGE = "retry canceled: task is disabled or deleted";
    public static final String RESTART_INTERRUPTED_MESSAGE = "interrupted by application restart";
    public static final String RECOVERY_CANCELED_MESSAGE = "run canceled: task is disabled or deleted";
    public static final String STALE_RUNNING_MESSAGE =
            "run marked FAILED by stale-run reconciliation: no active worker";
    static final String INVALID_SNAPSHOT_MESSAGE =
            "invalid task run definition snapshot; run failed without retry";

    private final TaskDefinitionRepository taskRepository;
    private final TaskRunRepository runRepository;
    private final TaskRunLogRepository runLogRepository;
    private final TaskModelMapper mapper;
    private final TransactionTemplate transactionTemplate;

    public TaskRunStore(
            PlatformTransactionManager transactionManager,
            TaskDefinitionRepository taskRepository,
            TaskRunRepository runRepository,
            TaskRunLogRepository runLogRepository,
            TaskModelMapper mapper) {
        this.taskRepository = taskRepository;
        this.runRepository = runRepository;
        this.runLogRepository = runLogRepository;
        this.mapper = mapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Creates a MANUAL run. The task row is locked so concurrent manual and
     * cron triggers for the same task observe a consistent concurrency state.
     */
    public TaskRun createManualRun(String taskCode, String idempotencyKey) {
        try {
            return transactionTemplate.execute(status -> {
                TaskDefinitionEntity task = taskRepository.findByCodeForUpdate(taskCode)
                        .orElseThrow(() -> new NotFoundException("task not found: " + taskCode));
                if (!task.isEnabled()) {
                    throw new ConflictException("task is disabled: " + taskCode);
                }
                if (runRepository.existsByIdempotencyKey(idempotencyKey)) {
                    throw new ConflictException("idempotencyKey already exists");
                }
                if (!concurrencyAllowsNewRun(task)) {
                    throw new ConflictException("task already has an active run: " + taskCode);
                }
                TaskRunEntity run = new TaskRunEntity(
                        UUID.randomUUID(),
                        task.getId(),
                        taskCode,
                        TriggerType.MANUAL,
                        TaskStatus.QUEUED,
                        1,
                        idempotencyKey,
                        null);
                run.setDefinitionSnapshot(mapper.writeRunSnapshot(task));
                runRepository.saveAndFlush(run);
                return mapper.toRun(run);
            });
        } catch (DataIntegrityViolationException exception) {
            throw new ConflictException("idempotencyKey already exists");
        }
    }

    /**
     * Creates a CRON run for a scheduled fire time, or returns {@code null} when
     * the firing must be skipped (task missing/disabled, duplicate idempotency
     * key, or DISALLOW concurrency with an active run).
     */
    public TaskRun createScheduledRun(String taskCode, Instant scheduledFireTime) {
        String idempotencyKey = cronIdempotencyKey(taskCode, scheduledFireTime);
        try {
            return transactionTemplate.execute(status -> {
                TaskDefinitionEntity task = taskRepository.findByCodeForUpdate(taskCode).orElse(null);
                if (task == null || !task.isEnabled()) {
                    return null;
                }
                // Manual-only definitions (no cron) never run on a cron firing.
                // A stale trigger firing while the definition is being switched
                // away from cron must not create a CRON run.
                if (task.getCronExpression() == null || task.getCronExpression().isBlank()) {
                    return null;
                }
                if (runRepository.existsByIdempotencyKey(idempotencyKey)) {
                    return null;
                }
                if (!concurrencyAllowsNewRun(task)) {
                    return null;
                }
                TaskRunEntity run = new TaskRunEntity(
                        UUID.randomUUID(),
                        task.getId(),
                        taskCode,
                        TriggerType.CRON,
                        TaskStatus.QUEUED,
                        1,
                        idempotencyKey,
                        scheduledFireTime);
                run.setDefinitionSnapshot(mapper.writeRunSnapshot(task));
                runRepository.saveAndFlush(run);
                return mapper.toRun(run);
            });
        } catch (DataIntegrityViolationException exception) {
            // Another scheduler instance won the race for the same fire time.
            return null;
        }
    }

    public static String cronIdempotencyKey(String taskCode, Instant scheduledFireTime) {
        return "cron:" + taskCode + ":" + scheduledFireTime.toEpochMilli();
    }

    /**
     * Transitions a QUEUED run to RUNNING, incrementing the attempt on retry.
     * Returns {@code null} when the run is no longer queued or the task was
     * disabled/deleted, in which case the run is marked CANCELED.
     */
    public AttemptStart beginAttempt(UUID runId, boolean retry) {
        return transactionTemplate.execute(status -> {
            TaskRunEntity run = runRepository.findByRunId(runId).orElse(null);
            if (run == null || run.getStatus() != TaskStatus.QUEUED) {
                return null;
            }
            // Lock the task row (same order as run creation and deletion): a
            // concurrent disable either commits before this attempt is decided
            // (the run is canceled) or waits until this attempt is RUNNING (an
            // in-flight attempt may finish, it just will not be retried).
            // Pausing a task only suppresses cron firings: queued runs and
            // retries of a paused (but still enabled) task intentionally run.
            TaskDefinitionEntity task = taskRepository.findByCodeForUpdate(run.getTaskCode()).orElse(null);
            if (task == null || !task.isEnabled() || !isSameTask(run, task)) {
                cancelQueuedRun(run, retry ? RETRY_CANCELED_MESSAGE : "run canceled: task is disabled or deleted");
                return null;
            }
            TaskDefinition effective;
            try {
                effective = effectiveDefinition(run, task);
            } catch (RuntimeException exception) {
                failInvalidSnapshot(run, exception);
                return null;
            }
            if (retry) {
                if (run.getAttempt() >= effective.retryMaxAttempts()) {
                    Instant now = Instant.now();
                    run.setStatus(TaskStatus.FAILED);
                    run.setFinishedAt(now);
                    run.setUpdatedAt(now);
                    runRepository.save(run);
                    return null;
                }
                run.setAttempt(run.getAttempt() + 1);
            }
            Instant now = Instant.now();
            run.setStatus(TaskStatus.RUNNING);
            run.setStartedAt(now);
            run.setFinishedAt(null);
            run.setErrorMessage(null);
            run.setUpdatedAt(now);
            runRepository.save(run);
            return new AttemptStart(mapper.toRun(run), effective);
        });
    }

    public void finishSuccess(UUID runId, int attempt) {
        transactionTemplate.executeWithoutResult(status -> {
            TaskRunEntity run = runRepository.findByRunId(runId).orElse(null);
            if (run == null || run.getStatus() != TaskStatus.RUNNING || run.getAttempt() != attempt) {
                return;
            }
            Instant now = Instant.now();
            run.setStatus(TaskStatus.SUCCEEDED);
            run.setFinishedAt(now);
            run.setErrorMessage(null);
            run.setUpdatedAt(now);
            runRepository.save(run);
        });
    }

    /**
     * Records a failed attempt. If the task is still enabled and has remaining
     * attempts, the run returns to QUEUED so the executor can schedule a retry;
     * otherwise it becomes FAILED.
     */
    public FailureResult finishFailure(UUID runId, int attempt, String errorMessage) {
        return finishFailure(runId, attempt, errorMessage, true);
    }

    /**
     * @param retryAllowed when {@code false} the run is marked FAILED even if
     *                     attempts remain (used when a timed-out handler did
     *                     not respond to interruption, so a retry could overlap
     *                     the still-running attempt)
     */
    public FailureResult finishFailure(UUID runId, int attempt, String errorMessage, boolean retryAllowed) {
        return transactionTemplate.execute(status -> {
            TaskRunEntity run = runRepository.findByRunId(runId).orElse(null);
            if (run == null || run.getStatus() != TaskStatus.RUNNING || run.getAttempt() != attempt) {
                return FailureResult.skipped();
            }
            Instant now = Instant.now();
            // Same task row lock as beginAttempt/delete so a concurrent disable
            // cannot commit in the middle of the retry decision. The task's
            // paused flag is deliberately not consulted: pause only suppresses
            // cron firings, so an in-flight run's retry policy still applies.
            TaskDefinitionEntity task = taskRepository.findByCodeForUpdate(run.getTaskCode()).orElse(null);
            boolean sameTask = task != null && isSameTask(run, task);
            TaskRunSnapshot snapshot;
            try {
                snapshot = mapper.readRunSnapshot(run.getDefinitionSnapshot());
            } catch (RuntimeException exception) {
                run.setStatus(TaskStatus.FAILED);
                run.setFinishedAt(now);
                run.setErrorMessage(INVALID_SNAPSHOT_MESSAGE);
                run.setUpdatedAt(now);
                runRepository.save(run);
                log.warn("Run {} has an invalid definition snapshot ({}); failing without retry",
                        run.getRunId(), exception.getClass().getSimpleName());
                return FailureResult.failed();
            }
            int maxAttempts = snapshot != null
                    ? snapshot.retryMaxAttempts()
                    : (task == null ? 0 : task.getRetryMaxAttempts());
            int backoffSeconds = snapshot != null
                    ? snapshot.retryBackoffSeconds()
                    : (task == null ? 0 : task.getRetryBackoffSeconds());
            boolean retry = retryAllowed
                    && sameTask
                    && task.isEnabled()
                    && attempt < maxAttempts;
            run.setErrorMessage(truncate(errorMessage, MAX_ERROR_MESSAGE_LENGTH));
            run.setUpdatedAt(now);
            if (retry) {
                run.setStatus(TaskStatus.QUEUED);
                // The previous attempt is over, but the next one has not
                // started yet: keep finishedAt empty for the queued retry.
                run.setFinishedAt(null);
                runRepository.save(run);
                return FailureResult.retry(backoffSeconds);
            }
            run.setStatus(TaskStatus.FAILED);
            run.setFinishedAt(now);
            runRepository.save(run);
            return FailureResult.failed();
        });
    }

    /**
     * Startup recovery: RUNNING rows cannot survive a process restart, so they
     * are marked FAILED with an explicit reason and an ERROR run log entry.
     * This prevents a DISALLOW task from being blocked forever (and its delete
     * from returning 409) by a run that no longer exists in memory.
     */
    public int failInterruptedRunningRuns(Instant createdBefore) {
        Integer changed = transactionTemplate.execute(status -> {
            List<TaskRunEntity> runs = runRepository.findByStatusInAndCreatedAtBefore(
                    EnumSet.of(TaskStatus.RUNNING), createdBefore);
            Instant now = Instant.now();
            int count = 0;
            for (TaskRunEntity run : runs) {
                if (run.getStatus() != TaskStatus.RUNNING) {
                    continue;
                }
                run.setStatus(TaskStatus.FAILED);
                run.setFinishedAt(now);
                run.setErrorMessage(RESTART_INTERRUPTED_MESSAGE);
                run.setUpdatedAt(now);
                runRepository.save(run);
                appendLog(run, "ERROR",
                        "run interrupted by application restart (attempt=" + run.getAttempt() + ")");
                count++;
            }
            return count;
        });
        return changed == null ? 0 : changed;
    }

    /**
     * Periodic stale-run reconciliation: marks a RUNNING row FAILED when no
     * worker in this single-node process can still own it. The caller has
     * already checked {@link TaskRunExecutor#isInFlight(UUID)}; this method
     * additionally re-checks the row under the run's update transaction and
     * only touches rows that are still RUNNING and still older than the
     * caller's cutoff, so a concurrent completion/retry transition is never
     * overwritten.
     *
     * <p>The run is failed conservatively without a retry: a worker may have
     * executed the handler but failed to persist the result, and re-running
     * could duplicate side effects. This mirrors startup recovery for
     * interrupted RUNNING rows and unblocks DISALLOW concurrency/deletion.</p>
     *
     * @return {@code true} when this call changed the row to FAILED
     */
    public boolean failStaleRunningRun(UUID runId, Instant updatedBefore, String reason) {
        Boolean changed = transactionTemplate.execute(status -> {
            TaskRunEntity run = runRepository.findByRunId(runId).orElse(null);
            if (run == null || run.getStatus() != TaskStatus.RUNNING) {
                return false;
            }
            if (run.getUpdatedAt() == null || run.getUpdatedAt().isAfter(updatedBefore)
                    || run.getUpdatedAt().equals(updatedBefore)) {
                return false;
            }
            Instant now = Instant.now();
            run.setStatus(TaskStatus.FAILED);
            run.setFinishedAt(now);
            run.setErrorMessage(truncate(reason, MAX_ERROR_MESSAGE_LENGTH));
            run.setUpdatedAt(now);
            runRepository.save(run);
            appendLog(run, "ERROR", reason);
            return true;
        });
        return Boolean.TRUE.equals(changed);
    }

    /**
     * Startup recovery: QUEUED rows are re-dispatched when their task still
     * exists and is enabled; otherwise they are CANCELED so they no longer
     * block concurrency checks or task deletion. Retry-pending rows (which
     * already have a startedAt) are re-dispatched as a retry so the attempt
     * counter and retry limit are respected.
     */
    public List<RecoveryDispatch> recoverQueuedRuns(Instant createdBefore) {
        List<RecoveryDispatch> dispatches = transactionTemplate.execute(status -> {
            List<TaskRunEntity> runs = runRepository.findByStatusInAndCreatedAtBefore(
                    EnumSet.of(TaskStatus.QUEUED), createdBefore);
            List<RecoveryDispatch> result = new ArrayList<>();
            for (TaskRunEntity run : runs) {
                if (run.getStatus() != TaskStatus.QUEUED) {
                    continue;
                }
                TaskDefinitionEntity task = taskRepository.findByCode(run.getTaskCode()).orElse(null);
                if (task == null || !task.isEnabled()) {
                    cancelQueuedRun(run, RECOVERY_CANCELED_MESSAGE);
                    appendLog(run, "WARN",
                            "queued run canceled during startup recovery: task is disabled or deleted");
                    continue;
                }
                result.add(new RecoveryDispatch(run.getRunId(), run.getStartedAt() != null));
            }
            return result;
        });
        return dispatches == null ? List.of() : dispatches;
    }

    /**
     * Cancels every QUEUED run for the task. Used when a task is disabled or
     * deleted: pending retries are not tracked only in memory (a backoff=0
     * retry and a retry whose pending entry has not been registered yet must be
     * canceled too), so the database is the authoritative cancellation point.
     * A queued row that already has a {@code startedAt} was waiting for a retry
     * and keeps the "retry canceled" reason; an initial queued run keeps the
     * generic disabled/deleted reason.
     */
    public int cancelQueuedRunsForTask(String taskCode, String reason) {
        Integer changed = transactionTemplate.execute(status -> {
            List<TaskRunEntity> runs = runRepository.findByTaskCodeAndStatus(taskCode, TaskStatus.QUEUED);
            Instant now = Instant.now();
            int count = 0;
            for (TaskRunEntity run : runs) {
                if (run.getStatus() != TaskStatus.QUEUED) {
                    continue;
                }
                boolean retryPending = run.getStartedAt() != null;
                run.setStatus(TaskStatus.CANCELED);
                run.setFinishedAt(now);
                run.setErrorMessage(truncate(retryPending ? RETRY_CANCELED_MESSAGE : reason,
                        MAX_ERROR_MESSAGE_LENGTH));
                run.setUpdatedAt(now);
                runRepository.save(run);
                count++;
            }
            return count;
        });
        return changed == null ? 0 : changed;
    }

    /**
     * Cancels a QUEUED run whose pending retry was canceled (task disabled).
     * No-op when the run is already RUNNING or terminal.
     */
    public boolean cancelQueuedRetry(UUID runId, String reason) {
        Boolean updated = transactionTemplate.execute(status -> {
            TaskRunEntity run = runRepository.findByRunId(runId).orElse(null);
            if (run == null || run.getStatus() != TaskStatus.QUEUED) {
                return false;
            }
            Instant now = Instant.now();
            run.setStatus(TaskStatus.CANCELED);
            run.setFinishedAt(now);
            run.setErrorMessage(truncate(reason, MAX_ERROR_MESSAGE_LENGTH));
            run.setUpdatedAt(now);
            runRepository.save(run);
            return true;
        });
        return Boolean.TRUE.equals(updated);
    }

    /**
     * Resolves the definition an attempt must execute: the run's frozen
     * snapshot when present, otherwise the current task definition (legacy
     * runs created before V12). A malformed non-null snapshot is an error; the
     * caller fails the run closed instead of silently executing a changed
     * definition.
     */
    private TaskDefinition effectiveDefinition(TaskRunEntity run, TaskDefinitionEntity task) {
        TaskRunSnapshot snapshot = mapper.readRunSnapshot(run.getDefinitionSnapshot());
        if (snapshot == null) {
            return mapper.toDefinition(task);
        }
        return new TaskDefinition(
                task.getCode(),
                task.getName(),
                snapshot.handlerType(),
                task.getCronExpression(),
                task.getTimezone(),
                snapshot.params(),
                task.isEnabled(),
                task.isPaused(),
                snapshot.timeoutSeconds(),
                snapshot.retryMaxAttempts(),
                snapshot.retryBackoffSeconds(),
                task.getConcurrencyPolicy(),
                task.getMisfirePolicy());
    }

    /**
     * A run belongs to the exact task row it was created from. If the task was
     * deleted, or deleted and re-created with the same code, the old run must
     * not execute or retry under the new task.
     */
    private static boolean isSameTask(TaskRunEntity run, TaskDefinitionEntity task) {
        return run.getTaskId() != null && run.getTaskId().equals(task.getId());
    }

    private void failInvalidSnapshot(TaskRunEntity run, RuntimeException exception) {
        Instant now = Instant.now();
        run.setStatus(TaskStatus.FAILED);
        run.setFinishedAt(now);
        run.setErrorMessage(INVALID_SNAPSHOT_MESSAGE);
        run.setUpdatedAt(now);
        runRepository.save(run);
        appendLog(run, "ERROR", "run failed: " + INVALID_SNAPSHOT_MESSAGE);
        log.warn("Run {} has an invalid definition snapshot ({}); failing without retry",
                run.getRunId(), exception.getClass().getSimpleName());
    }

    private boolean concurrencyAllowsNewRun(TaskDefinitionEntity task) {
        if (task.getConcurrencyPolicy() == ConcurrencyPolicy.ALLOW) {
            return true;
        }
        return !runRepository.existsByTaskCodeAndStatusIn(task.getCode(), ACTIVE_STATUSES);
    }

    private void cancelQueuedRun(TaskRunEntity run, String message) {
        Instant now = Instant.now();
        run.setStatus(TaskStatus.CANCELED);
        run.setFinishedAt(now);
        run.setErrorMessage(truncate(message, MAX_ERROR_MESSAGE_LENGTH));
        run.setUpdatedAt(now);
        runRepository.save(run);
    }

    private void appendLog(TaskRunEntity run, String level, String message) {
        runLogRepository.save(new TaskRunLogEntity(
                run.getRunId(),
                run.getAttempt(),
                level,
                truncate(message, MAX_ERROR_MESSAGE_LENGTH)));
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    public record AttemptStart(TaskRun run, TaskDefinition task) {
    }

    public record RecoveryDispatch(UUID runId, boolean retry) {
    }

    public record FailureResult(Outcome outcome, int retryBackoffSeconds) {

        public enum Outcome {
            FAILED,
            RETRY_PENDING,
            SKIPPED
        }

        static FailureResult failed() {
            return new FailureResult(Outcome.FAILED, 0);
        }

        static FailureResult retry(int retryBackoffSeconds) {
            return new FailureResult(Outcome.RETRY_PENDING, retryBackoffSeconds);
        }

        static FailureResult skipped() {
            return new FailureResult(Outcome.SKIPPED, 0);
        }

        public boolean retryPending() {
            return outcome == Outcome.RETRY_PENDING;
        }
    }
}
