package io.github.datagenplorix.commonbase.scheduler.execution;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.JobRuntime;
import io.github.datagenplorix.commonbase.scheduler.api.TaskCancelledException;
import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskTimeoutException;
import io.github.datagenplorix.commonbase.scheduler.handler.TaskHandlerRegistry;

/**
 * In-process run executor: starts attempts, invokes the {@link JobRuntime},
 * records success/failure and schedules retries with backoff. Retries reuse
 * the same run, attempt counter and idempotency key.
 */
@Component
public class TaskRunExecutor {

    private static final Logger log = LoggerFactory.getLogger(TaskRunExecutor.class);
    private static final int MAX_ERROR_MESSAGE_LENGTH = 2048;

    private final TaskRunStore runStore;
    private final TaskHandlerRegistry handlerRegistry;
    private final JobRuntime jobRuntime;
    private final TaskRunLogService logService;
    private final ScheduledExecutorService retryScheduler;
    private final ExecutorService attemptExecutor;
    private final ConcurrentHashMap<UUID, PendingRetry> pendingRetries = new ConcurrentHashMap<>();
    /**
     * Number of in-process dispatch units (a queued attempt or a pending retry)
     * currently owned by this executor for each run. A run is "in flight" while
     * this count is positive; stale-run reconciliation must never touch such a
     * run. Counts (not a plain set) are needed because a backoff=0 retry can be
     * dispatched while the previous attempt is still unwinding.
     */
    private final ConcurrentHashMap<UUID, Integer> dispatchTokens = new ConcurrentHashMap<>();

    public TaskRunExecutor(
            TaskRunStore runStore,
            TaskHandlerRegistry handlerRegistry,
            JobRuntime jobRuntime,
            TaskRunLogService logService) {
        this.runStore = runStore;
        this.handlerRegistry = handlerRegistry;
        this.jobRuntime = jobRuntime;
        this.logService = logService;
        this.retryScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "scheduler-retry");
            thread.setDaemon(true);
            return thread;
        });
        this.attemptExecutor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("scheduler-attempt-", 0).factory());
    }

    public void submitInitial(UUID runId) {
        acquireDispatch(runId);
        try {
            attemptExecutor.execute(() -> runAttempt(runId, false));
        } catch (RuntimeException exception) {
            releaseDispatch(runId);
            throw exception;
        }
    }

    /**
     * Re-dispatches a QUEUED run left over from a previous process. When the
     * run was waiting for a retry ({@code retry=true}) the attempt counter and
     * retry limit are applied again.
     */
    public void submitRecovery(UUID runId, boolean retry) {
        acquireDispatch(runId);
        try {
            attemptExecutor.execute(() -> runAttempt(runId, retry));
        } catch (RuntimeException exception) {
            releaseDispatch(runId);
            throw exception;
        }
    }

    /**
     * Redelivers a QUEUED run only when this process does not already track an
     * attempt, a pending retry or a dispatch for it. Used by stale-run
     * reconciliation so a slow periodic pass can never duplicate a run that is
     * legitimately waiting or just being handed to a worker.
     *
     * @return {@code true} when the run was claimed and submitted
     */
    public boolean trySubmitRecovery(UUID runId, boolean retry) {
        if (!tryAcquireDispatch(runId)) {
            return false;
        }
        try {
            attemptExecutor.execute(() -> runAttempt(runId, retry));
            return true;
        } catch (RuntimeException exception) {
            releaseDispatch(runId);
            throw exception;
        }
    }

    /**
     * Whether this process currently tracks an active attempt or a legitimate
     * pending retry (for example a long backoff) for the run. Single-node only:
     * a run tracked here is never considered stale by run reconciliation.
     */
    public boolean isInFlight(UUID runId) {
        return dispatchTokens.containsKey(runId);
    }

    private void acquireDispatch(UUID runId) {
        dispatchTokens.merge(runId, 1, Integer::sum);
    }

    private boolean tryAcquireDispatch(UUID runId) {
        return dispatchTokens.putIfAbsent(runId, 1) == null;
    }

    private void releaseDispatch(UUID runId) {
        dispatchTokens.computeIfPresent(runId, (key, count) -> count <= 1 ? null : count - 1);
    }

    /**
     * Cancels pending retries for a task that was disabled or deleted. Runs
     * already executing are not interrupted; they simply will not be retried.
     *
     * <p>In-memory pending entries are canceled first, then every QUEUED run of
     * the task is canceled in the database. The database step is essential:
     * backoff=0 retries are dispatched without ever entering the pending map,
     * and a retry whose pending entry has not been registered yet (the window
     * between the failure transaction and {@link #scheduleRetry}) must still
     * be canceled. A later retry attempt sees the CANCELED row and does
     * nothing.</p>
     */
    public void cancelPendingRetries(String taskCode) {
        List<PendingRetry> cancelled = new ArrayList<>();
        for (PendingRetry pending : List.copyOf(pendingRetries.values())) {
            if (!pending.taskCode.equals(taskCode)) {
                continue;
            }
            pending.cancelled = true;
            ScheduledFuture<?> future = pending.future;
            if (future != null) {
                future.cancel(false);
            }
            // Only the side that removes the entry from the map owns the
            // dispatch token release (the retry lambda follows the same rule).
            if (pendingRetries.remove(pending.runId, pending)) {
                cancelled.add(pending);
            }
        }
        try {
            runStore.cancelQueuedRunsForTask(taskCode, TaskRunStore.RECOVERY_CANCELED_MESSAGE);
        } catch (RuntimeException exception) {
            log.error("Failed to cancel queued runs for task {}", taskCode, exception);
        } finally {
            // Release pending-retry tokens only after the database cancellation
            // attempt, so stale-run reconciliation cannot grab the QUEUED row
            // in between.
            for (PendingRetry pending : cancelled) {
                releaseDispatch(pending.runId);
            }
        }
    }

    private void runAttempt(UUID runId, boolean retry) {
        pendingRetries.remove(runId);
        try {
            TaskRunStore.AttemptStart start;
            try {
                start = runStore.beginAttempt(runId, retry);
            } catch (RuntimeException exception) {
                log.error("Failed to start attempt for run {}", runId, exception);
                return;
            }
            if (start == null) {
                return;
            }
            TaskRun run = start.run();
            TaskDefinition definition = start.task();
            TaskHandler handler = handlerRegistry.find(definition.handlerType()).orElse(null);
            if (handler == null) {
                handleFailure(run, new IllegalStateException("handler not registered: " + definition.handlerType()));
                return;
            }
            TaskContext context = new DefaultTaskContext(
                    run.runId(),
                    run.taskCode(),
                    run.attempt(),
                    run.idempotencyKey(),
                    definition.params(),
                    definition.timeoutSeconds(),
                    new DefaultTaskLogger(run.runId(), run.attempt(), logService));
            try {
                jobRuntime.execute(handler, context);
            } catch (Throwable throwable) {
                handleFailure(run, throwable);
                return;
            }
            try {
                runStore.finishSuccess(run.runId(), run.attempt());
            } catch (RuntimeException exception) {
                log.error("Failed to record success for run {}", run.runId(), exception);
            }
        } finally {
            // Whether the attempt completed, failed to begin, or could not
            // record its result, this dispatch unit is over. If the database
            // still shows QUEUED/RUNNING afterwards it is now a stale row that
            // periodic run reconciliation can repair.
            releaseDispatch(runId);
        }
    }

    private void handleFailure(TaskRun run, Throwable error) {
        String summary = summarize(error);
        try {
            logService.append(run.runId(), run.attempt(), "ERROR", summary);
        } catch (RuntimeException logError) {
            log.warn("Failed to write failure log for run {}", run.runId(), logError);
        }
        TaskRunStore.FailureResult result;
        // A timed-out handler that ignored interruption may still be running.
        // Retrying the same run could overlap attempts, so fail it immediately.
        boolean retryAllowed = !(error instanceof TaskHandlerStuckException);
        try {
            result = runStore.finishFailure(run.runId(), run.attempt(), summary, retryAllowed);
        } catch (RuntimeException exception) {
            log.error("Failed to record failure for run {}", run.runId(), exception);
            return;
        }
        if (result.retryPending()) {
            scheduleRetry(run, result.retryBackoffSeconds());
        }
    }

    private void scheduleRetry(TaskRun run, int backoffSeconds) {
        UUID runId = run.runId();
        // Acquire the dispatch token before the retry becomes reachable: the
        // run is in flight from now until the retry attempt finishes (or the
        // pending retry is cancelled), so stale-run reconciliation never treats
        // a legitimate long backoff as an abandoned QUEUED row.
        acquireDispatch(runId);
        if (backoffSeconds <= 0) {
            try {
                attemptExecutor.execute(() -> runAttempt(runId, true));
            } catch (RuntimeException exception) {
                releaseDispatch(runId);
                throw exception;
            }
            return;
        }
        PendingRetry pending = new PendingRetry(runId, run.taskCode());
        pendingRetries.put(runId, pending);
        try {
            ScheduledFuture<?> future = retryScheduler.schedule(() -> {
                if (pending.cancelled) {
                    // The canceller removes the map entry and releases the token.
                    return;
                }
                if (!pendingRetries.remove(runId, pending)) {
                    // Another owner (cancellation) already took/released it.
                    return;
                }
                if (pending.cancelled) {
                    // We removed the entry, so this side owns the token release.
                    releaseDispatch(runId);
                    return;
                }
                try {
                    attemptExecutor.execute(() -> runAttempt(runId, true));
                } catch (RuntimeException exception) {
                    releaseDispatch(runId);
                    log.error("Failed to dispatch retry for run {}", runId, exception);
                }
            }, backoffSeconds, TimeUnit.SECONDS);
            pending.future = future;
            if (pending.cancelled) {
                future.cancel(false);
            }
        } catch (RuntimeException exception) {
            // Only release if we still own the pending entry; a concurrent
            // cancellation that removed it owns the release instead.
            if (pendingRetries.remove(runId, pending)) {
                releaseDispatch(runId);
            }
            throw exception;
        }
    }

    private static String summarize(Throwable error) {
        if (error == null) {
            return "unknown error";
        }
        if (error instanceof TaskTimeoutException || error instanceof TaskCancelledException) {
            return truncate(describe(error));
        }
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return truncate(describe(root));
    }

    private static String describe(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return error.getClass().getSimpleName() + ": " + message;
    }

    private static String truncate(String value) {
        if (value == null || value.length() <= MAX_ERROR_MESSAGE_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_ERROR_MESSAGE_LENGTH);
    }

    @PreDestroy
    public void shutdown() {
        for (PendingRetry pending : List.copyOf(pendingRetries.values())) {
            pending.cancelled = true;
            ScheduledFuture<?> future = pending.future;
            if (future != null) {
                future.cancel(false);
            }
        }
        pendingRetries.clear();
        dispatchTokens.clear();
        retryScheduler.shutdownNow();
        attemptExecutor.shutdownNow();
    }

    private static final class PendingRetry {

        private final UUID runId;
        private final String taskCode;
        private volatile ScheduledFuture<?> future;
        private volatile boolean cancelled;

        private PendingRetry(UUID runId, String taskCode) {
            this.runId = runId;
            this.taskCode = taskCode;
        }
    }
}
