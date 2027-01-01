package io.github.datagenplorix.commonbase.scheduler.service;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunStore;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;

/**
 * Periodic reconciliation of stale run rows.
 *
 * <p>Startup recovery ({@code SchedulerStartupRecovery}) handles rows left by
 * a previous process, but a transient database error during
 * {@code beginAttempt}/{@code finishSuccess}/{@code finishFailure} in the
 * current process can also leave a run stuck in QUEUED or RUNNING forever:
 * the worker logs the error and returns, so DISALLOW keeps blocking the task
 * (and deletion keeps returning 409) until a restart. This service repairs
 * such rows while the application keeps running.</p>
 *
 * <p>The in-process {@link TaskRunExecutor} is the source of truth for what
 * is genuinely in flight: an attempt that is currently executing, a retry
 * waiting in its backoff window, and a backoff=0 retry that was already handed
 * to a worker all hold a dispatch token. Runs tracked there are never touched,
 * regardless of age or of how long a handler has been running. Only rows that
 * are old enough (by {@code updated_at}) and that no worker/pending retry owns
 * are candidates. This is deliberately a single-node mechanism; in a
 * multi-node deployment another node's in-flight runs must not be reaped.</p>
 *
 * <p>Policy (conservative, no automatic re-execution of RUNNING rows):</p>
 * <ul>
 *   <li>stale RUNNING with no owner: marked FAILED with
 *       {@link TaskRunStore#STALE_RUNNING_MESSAGE} and an ERROR run log. The
 *       handler may have run but failed to record its result, so re-running
 *       could duplicate side effects; this mirrors startup recovery.</li>
 *   <li>stale QUEUED with no owner: re-dispatched through the executor
 *       ({@code retry} is inferred from {@code started_at}, exactly like
 *       startup recovery). A disabled/deleted task is therefore canceled by
 *       {@code beginAttempt}; otherwise the attempt runs with the run's
 *       frozen definition snapshot.</li>
 *   <li>RUNNING/QUEUED rows owned by an active attempt or a legitimate
 *       pending retry are skipped, even if older than the threshold.</li>
 * </ul>
 *
 * <p>Configuration: {@code commonbase.scheduler.run-stale-threshold-seconds}
 * (default 300), {@code commonbase.scheduler.run-reconcile-interval-ms}
 * (default 60000) and {@code commonbase.scheduler.run-reconcile-initial-delay-ms}
 * (default 120000). The conservative initial delay leaves startup recovery
 * (including Quartz-deferred H6 recovery) to handle restart leftovers first.</p>
 */
@Service
public class SchedulerRunReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(SchedulerRunReconciliationService.class);

    private final TaskRunRepository runRepository;
    private final TaskRunExecutor runExecutor;
    private final TaskRunStore runStore;
    private final long staleThresholdSeconds;

    public SchedulerRunReconciliationService(
            TaskRunRepository runRepository,
            TaskRunExecutor runExecutor,
            TaskRunStore runStore,
            @Value("${commonbase.scheduler.run-stale-threshold-seconds:300}") long staleThresholdSeconds) {
        this.runRepository = runRepository;
        this.runExecutor = runExecutor;
        this.runStore = runStore;
        this.staleThresholdSeconds = Math.max(0L, staleThresholdSeconds);
    }

    @Scheduled(
            fixedDelayString = "${commonbase.scheduler.run-reconcile-interval-ms:60000}",
            initialDelayString = "${commonbase.scheduler.run-reconcile-initial-delay-ms:120000}")
    public void scheduledReconcile() {
        try {
            reconcileStaleRuns();
        } catch (RuntimeException exception) {
            log.error("Stale-run reconciliation failed; the next periodic pass will retry", exception);
        }
    }

    /**
     * Reconciles rows whose {@code updated_at} is older than the configured
     * conservative threshold.
     */
    public RunReconciliationSummary reconcileStaleRuns() {
        return reconcileStaleRuns(Instant.now().minusSeconds(staleThresholdSeconds));
    }

    /**
     * Reconciles rows whose {@code updated_at} is strictly before the given
     * cutoff. Exposed so tests can backdate rows and reconcile deterministically
     * without waiting for the threshold or the scheduling interval.
     */
    public RunReconciliationSummary reconcileStaleRuns(Instant updatedBefore) {
        if (updatedBefore == null) {
            throw new IllegalArgumentException("updatedBefore is required");
        }
        int runningFailed = 0;
        int queuedRedelivered = 0;
        int inFlightSkipped = 0;

        // Fail stale RUNNING rows first so a QUEUED row of the same DISALLOW
        // task (or a manual trigger right after) is not blocked by a row that
        // no worker owns anymore.
        List<TaskRunEntity> staleRunning = runRepository.findByStatusInAndUpdatedAtBefore(
                EnumSet.of(TaskStatus.RUNNING), updatedBefore);
        for (TaskRunEntity run : staleRunning) {
            if (runExecutor.isInFlight(run.getRunId())) {
                inFlightSkipped++;
                continue;
            }
            try {
                if (runStore.failStaleRunningRun(run.getRunId(), updatedBefore,
                        TaskRunStore.STALE_RUNNING_MESSAGE)) {
                    runningFailed++;
                    log.warn("Stale-run reconciliation failed RUNNING run {} (task={}, attempt={}): no active worker",
                            run.getRunId(), run.getTaskCode(), run.getAttempt());
                }
            } catch (RuntimeException exception) {
                log.error("Failed to reconcile stale RUNNING run {}; continuing with remaining runs",
                        run.getRunId(), exception);
            }
        }

        List<TaskRunEntity> staleQueued = runRepository.findByStatusInAndUpdatedAtBefore(
                EnumSet.of(TaskStatus.QUEUED), updatedBefore);
        for (TaskRunEntity run : staleQueued) {
            if (runExecutor.isInFlight(run.getRunId())) {
                inFlightSkipped++;
                continue;
            }
            // A QUEUED row with startedAt already had an attempt, so it was
            // waiting for a retry; preserve the attempt/retry-limit semantics
            // used by startup recovery. Without startedAt it is an initial run.
            boolean retry = run.getStartedAt() != null;
            try {
                if (runExecutor.trySubmitRecovery(run.getRunId(), retry)) {
                    queuedRedelivered++;
                    log.warn("Stale-run reconciliation redelivered QUEUED run {} (task={}, attempt={}, retry={})",
                            run.getRunId(), run.getTaskCode(), run.getAttempt(), retry);
                } else {
                    inFlightSkipped++;
                }
            } catch (RuntimeException exception) {
                log.error("Failed to redeliver stale QUEUED run {}; continuing with remaining runs",
                        run.getRunId(), exception);
            }
        }

        if (runningFailed > 0 || queuedRedelivered > 0) {
            log.info("Stale-run reconciliation finished: failedRunning={}, redeliveredQueued={}, skippedInFlight={}",
                    runningFailed, queuedRedelivered, inFlightSkipped);
        }
        return new RunReconciliationSummary(runningFailed, queuedRedelivered, inFlightSkipped);
    }

    public record RunReconciliationSummary(
            int staleRunningFailed, int staleQueuedRedelivered, int inFlightSkipped) {
    }
}
