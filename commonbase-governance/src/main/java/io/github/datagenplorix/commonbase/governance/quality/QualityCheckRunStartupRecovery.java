package io.github.datagenplorix.commonbase.governance.quality;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Governance-side startup recovery for quality check batches.
 *
 * <p>Batches left QUEUED/RUNNING in {@code gov_quality_check_run} by a previous
 * process are marked FAILED with an interruption message once the application
 * is ready. Batches created by the current process (created at/after the
 * process start instant) are left untouched; a stale QUEUED scheduler task may
 * be re-dispatched and the handler's final write then overwrites the transient
 * FAILED row with the real outcome.</p>
 */
@Component
public class QualityCheckRunStartupRecovery implements ApplicationRunner {

    public static final String STARTUP_INTERRUPTED_MESSAGE =
            "interrupted by application restart; check marked failed during startup recovery";

    private static final Logger log = LoggerFactory.getLogger(QualityCheckRunStartupRecovery.class);

    /**
     * Captured when the bean is created, before the application accepts new
     * triggers or re-dispatches recovered scheduler runs.
     */
    private final Instant processStart = Instant.now();

    private final QualityCheckRunRepository checkRunRepository;

    public QualityCheckRunStartupRecovery(QualityCheckRunRepository checkRunRepository) {
        this.checkRunRepository = checkRunRepository;
    }

    @Override
    public void run(ApplicationArguments args) {
        int count = recover(processStart);
        if (count > 0) {
            log.warn("Marked {} interrupted quality check batch(es) as FAILED after application restart", count);
        }
    }

    /**
     * Marks QUEUED/RUNNING batches created before {@code createdBefore} as
     * FAILED. Exposed so tests can simulate a restart without bouncing the
     * process.
     *
     * @return number of rows updated
     */
    public int recover(Instant createdBefore) {
        return checkRunRepository.failInterrupted(createdBefore, STARTUP_INTERRUPTED_MESSAGE);
    }
}
