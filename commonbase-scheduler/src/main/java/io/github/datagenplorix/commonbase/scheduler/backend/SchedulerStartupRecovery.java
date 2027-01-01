package io.github.datagenplorix.commonbase.scheduler.backend;

import java.time.Instant;
import java.util.List;

import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.config.QuartzStartupDeferral;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunStore;
import io.github.datagenplorix.commonbase.scheduler.service.SchedulerReconciliationService;

/**
 * Startup recovery for the scheduler.
 *
 * <p>Quartz's {@code SchedulerFactoryBean} is a {@code SmartLifecycle}, so it
 * would normally start firing triggers during context refresh, before any
 * {@code ApplicationRunner}. To prevent triggers that became due or misfired
 * during a restart window from being skipped against stale {@code RUNNING}
 * rows, {@link io.github.datagenplorix.commonbase.scheduler.config.QuartzStartupConfiguration}
 * defers Quartz's auto-start. This runner then performs its work in order:</p>
 *
 * <ol>
 *   <li>Schedules are reconciled from persisted definitions (same pass as the
 *       periodic reconciliation). This only writes triggers; a deferred
 *       scheduler is still in standby and does not acquire them yet.</li>
 *   <li>RUNNING runs left behind by a previous process are marked FAILED with
 *       an "interrupted by application restart" reason.</li>
 *   <li>QUEUED runs are re-dispatched when their task still exists and is
 *       enabled, otherwise they are CANCELED; retry-pending runs keep their
 *       attempt/retry state.</li>
 *   <li>Only after those recovery steps have committed is the Quartz scheduler
 *       started explicitly, so the first trigger acquisition sees the
 *       recovered state.</li>
 * </ol>
 *
 * <p>If the recovery steps fail, the failure is logged and Quartz is still
 * started so a transient recovery error does not leave the whole scheduler
 * stopped; a failure to start Quartz itself fails application startup, like
 * the previous auto-startup failure did.</p>
 *
 * <p>After the initial start the factory's auto-startup flag is restored, so a
 * later Spring context restart (for example Spring Framework 7 pausing and
 * restarting cached test contexts) starts Quartz again through the regular
 * lifecycle. The early recovery-before-start guarantee still applies to the
 * initial application startup.</p>
 */
@Component
public class SchedulerStartupRecovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SchedulerStartupRecovery.class);

    private final SchedulerReconciliationService reconciliationService;
    private final TaskRunStore runStore;
    private final TaskRunExecutor runExecutor;
    private final Scheduler quartzScheduler;
    private final QuartzStartupDeferral startupDeferral;

    /**
     * Captured before Quartz starts firing triggers (the scheduler lifecycle
     * starts after singleton creation). Runs created by this process are newer
     * than this instant and are left untouched by run recovery.
     */
    private final Instant processStart = Instant.now();

    public SchedulerStartupRecovery(
            SchedulerReconciliationService reconciliationService,
            TaskRunStore runStore,
            TaskRunExecutor runExecutor,
            @Nullable Scheduler quartzScheduler,
            QuartzStartupDeferral startupDeferral) {
        this.reconciliationService = reconciliationService;
        this.runStore = runStore;
        this.runExecutor = runExecutor;
        this.quartzScheduler = quartzScheduler;
        this.startupDeferral = startupDeferral;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            reconciliationService.reconcile();
            RecoverySummary summary = recoverActiveRuns(processStart);
            log.info("Scheduler startup recovery finished: interruptedRunningFailed={}, queuedRedelivered={}",
                    summary.interruptedRunningFailed(), summary.queuedRedelivered());
        } catch (RuntimeException exception) {
            log.error("Scheduler run recovery failed; active runs may still block their tasks", exception);
        } finally {
            startSchedulerAfterRecovery();
        }
    }

    /**
     * Reconciles active runs created before the given instant. Exposed so
     * integration tests can simulate a restart without waiting for a real
     * process bounce.
     */
    public RecoverySummary recoverActiveRuns(Instant createdBefore) {
        int failed = runStore.failInterruptedRunningRuns(createdBefore);
        List<TaskRunStore.RecoveryDispatch> queued = runStore.recoverQueuedRuns(createdBefore);
        for (TaskRunStore.RecoveryDispatch dispatch : queued) {
            runExecutor.submitRecovery(dispatch.runId(), dispatch.retry());
        }
        return new RecoverySummary(failed, queued.size());
    }

    /**
     * Starts Quartz once recovery has finished, but only when its own
     * auto-startup was deferred (and Quartz is actually present in this
     * context). A scheduler that is already running is left alone.
     *
     * <p>Note that {@code Scheduler.isStarted()} on Quartz's {@code StdScheduler}
     * stays {@code true} while the scheduler is in standby once it has run, so
     * "running" is detected through {@code isInStandbyMode()} instead: a
     * deferred or previously paused scheduler is in standby and must be
     * started/resumed, an already running one is not.</p>
     */
    private void startSchedulerAfterRecovery() {
        if (quartzScheduler == null || !startupDeferral.isDeferred()) {
            return;
        }
        try {
            if (quartzScheduler.isInStandbyMode()) {
                quartzScheduler.start();
                log.info("Quartz scheduler started after scheduler startup recovery");
            }
            startupDeferral.enableAutoStartupAfterRecovery();
        } catch (SchedulerException exception) {
            log.error("Failed to start Quartz scheduler after scheduler startup recovery", exception);
            throw new IllegalStateException(
                    "failed to start Quartz scheduler after scheduler startup recovery", exception);
        }
    }

    public record RecoverySummary(int interruptedRunningFailed, int queuedRedelivered) {
    }
}
