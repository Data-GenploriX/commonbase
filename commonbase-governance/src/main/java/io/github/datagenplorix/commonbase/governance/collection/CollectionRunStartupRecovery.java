package io.github.datagenplorix.commonbase.governance.collection;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;

/**
 * Governance-side startup recovery for collection runs.
 *
 * <p>The scheduler has its own startup recovery for {@code sched_task_run},
 * but {@code gov_collection_run} is written by the governance handler and
 * would otherwise keep QUEUED/RUNNING rows from a crashed process forever.
 * Once the application is ready, runs created before this process started are
 * marked FAILED with an "interrupted by application restart" reason and a
 * finished timestamp. Runs created by the current process are left untouched
 * (the scheduler may also re-dispatch a stale QUEUED task; the handler's final
 * write overwrites the transient FAILED row with the real outcome).</p>
 */
@Component
public class CollectionRunStartupRecovery implements ApplicationRunner {

    public static final String STARTUP_INTERRUPTED_MESSAGE =
            "interrupted by application restart; run marked failed during startup recovery";

    private static final Logger log = LoggerFactory.getLogger(CollectionRunStartupRecovery.class);
    private static final String RECOVERY_ACTOR = "system:collection-recovery";

    /**
     * Captured when the bean is created, before the application accepts new
     * triggers or re-dispatches recovered scheduler runs.
     */
    private final Instant processStart = Instant.now();

    private final CollectionRunRepository runRepository;
    private final AuditService auditService;

    public CollectionRunStartupRecovery(
            CollectionRunRepository runRepository, AuditService auditService) {
        this.runRepository = runRepository;
        this.auditService = auditService;
    }

    @Override
    public void run(ApplicationArguments args) {
        int count = recover(processStart);
        if (count > 0) {
            log.warn("Marked {} interrupted collection run(s) as FAILED after application restart", count);
        }
    }

    /**
     * Marks QUEUED/RUNNING runs created before {@code createdBefore} as FAILED.
     * Exposed so tests can simulate a restart without bouncing the process.
     *
     * @return number of rows updated
     */
    public int recover(Instant createdBefore) {
        int recovered = 0;
        for (CollectionRunRepository.InterruptedRun run : runRepository.findInterrupted(createdBefore)) {
            int updated = runRepository.failInterrupted(run.runId(), STARTUP_INTERRUPTED_MESSAGE);
            if (updated <= 0) {
                continue;
            }
            recovered++;
            recordRecoveryAudit(run);
        }
        return recovered;
    }

    /**
     * Audits every run transitioned by startup recovery with a stable reason
     * code. Audit failures never block recovery.
     */
    private void recordRecoveryAudit(CollectionRunRepository.InterruptedRun run) {
        try {
            auditService.record(new AuditEvent(
                    RECOVERY_ACTOR,
                    "GOV_COLLECTION_RUN",
                    "collection_run",
                    run.runId().toString(),
                    AuditResult.FAILED,
                    null,
                    null,
                    "runId=" + run.runId()
                            + "; collectionId=" + run.collectionId()
                            + "; taskCode=" + run.taskCode()
                            + "; stage=recovery; status=FAILED; reason=startup_interrupted"));
        } catch (RuntimeException exception) {
            log.warn("Failed to record startup recovery audit for collection run {}: {}",
                    run.runId(), exception.getClass().getSimpleName());
        }
    }
}
