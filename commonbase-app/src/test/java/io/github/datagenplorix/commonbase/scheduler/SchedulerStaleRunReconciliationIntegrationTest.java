package io.github.datagenplorix.commonbase.scheduler;

import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.await;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunCoordinator;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunStore;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.scheduler.service.SchedulerRunReconciliationService;
import io.github.datagenplorix.commonbase.scheduler.service.SchedulerRunReconciliationService.RunReconciliationSummary;

/**
 * M8: periodic stale-run reconciliation. The tests use an explicit cutoff (and
 * backdated {@code updated_at}) to stay deterministic, while verifying that
 * the in-process executor's dispatch tokens protect a real in-flight attempt
 * and a legitimate pending retry. A dedicated test property pushes the
 * scheduled first pass far into the future so it cannot race these direct
 * calls.
 */
@SchedulerIntegrationTest
@TestPropertySource(properties = "commonbase.scheduler.run-reconcile-initial-delay-ms=3600000")
@Import(SchedulerStaleRunReconciliationIntegrationTest.BlockingHandlerConfig.class)
class SchedulerStaleRunReconciliationIntegrationTest {

    @Autowired
    private SchedulerRunReconciliationService runReconciliationService;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

    @Autowired
    private TaskRunLogRepository runLogRepository;

    @Autowired
    private TaskRunExecutor runExecutor;

    @Autowired
    private TaskRunCoordinator coordinator;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> createdCodes = new ArrayList<>();

    @AfterEach
    void cleanup() {
        BlockingTestHandler.release();
        for (String code : createdCodes) {
            try {
                runExecutor.cancelPendingRetries(code);
            } catch (RuntimeException ignored) {
                // best-effort cleanup
            }
            runRepository.deleteAll(runRepository.findByTaskCode(code));
            taskRepository.findByCode(code).ifPresent(taskRepository::delete);
        }
        createdCodes.clear();
    }

    @Test
    void staleQueuedRunIsRedeliveredAndSucceeds() throws Exception {
        String code = unique("stale-queued");
        TaskDefinitionEntity task = saveTask(code, "demo.echo", 1, 60);
        TaskRunEntity queued = saveRun(task, code, TaskStatus.QUEUED, 1, null, null);
        backdate(queued, Duration.ofHours(1));
        assertThat(runExecutor.isInFlight(queued.getRunId())).isFalse();

        RunReconciliationSummary summary = runReconciliationService.reconcileStaleRuns(
                Instant.now().minusSeconds(60));

        assertThat(summary.staleQueuedRedelivered()).isGreaterThanOrEqualTo(1);
        TaskRunEntity done = awaitStatus(queued.getRunId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(done.getAttempt()).isEqualTo(1);
        assertThat(done.getStartedAt()).isNotNull();
        assertThat(done.getFinishedAt()).isNotNull();
        assertThat(done.getErrorMessage()).isNull();
        awaitNotInFlight(queued.getRunId());
        assertThat(runExecutor.isInFlight(queued.getRunId())).isFalse();
    }

    @Test
    void staleQueuedRetryIsRedeliveredAsRetryAndAdvancesAttempt() throws Exception {
        String code = unique("stale-retry");
        TaskDefinitionEntity task = saveTask(code, "demo.echo", 3, 60);
        TaskRunEntity queuedRetry = saveRun(task, code, TaskStatus.QUEUED, 1,
                Instant.now().minusSeconds(7200), "previous failure");
        backdate(queuedRetry, Duration.ofHours(1));
        assertThat(runExecutor.isInFlight(queuedRetry.getRunId())).isFalse();

        RunReconciliationSummary summary = runReconciliationService.reconcileStaleRuns(
                Instant.now().minusSeconds(60));

        assertThat(summary.staleQueuedRedelivered()).isGreaterThanOrEqualTo(1);
        TaskRunEntity done = awaitStatus(queuedRetry.getRunId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(done.getAttempt()).isEqualTo(2);
        assertThat(done.getErrorMessage()).isNull();
        awaitNotInFlight(queuedRetry.getRunId());
        assertThat(runExecutor.isInFlight(queuedRetry.getRunId())).isFalse();
    }

    @Test
    void staleRunningRunIsFailedWithLogAndNoLongerBlocksTask() throws Exception {
        String code = unique("stale-running");
        TaskDefinitionEntity task = saveTask(code, "demo.echo", 3, 60);
        TaskRunEntity running = saveRun(task, code, TaskStatus.RUNNING, 1,
                Instant.now().minusSeconds(7200), null);
        backdate(running, Duration.ofHours(1));
        assertThat(runExecutor.isInFlight(running.getRunId())).isFalse();

        RunReconciliationSummary summary = runReconciliationService.reconcileStaleRuns(
                Instant.now().minusSeconds(60));

        assertThat(summary.staleRunningFailed()).isGreaterThanOrEqualTo(1);
        TaskRunEntity failed = runRepository.findByRunId(running.getRunId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(failed.getAttempt()).isEqualTo(1);
        assertThat(failed.getFinishedAt()).isNotNull();
        assertThat(failed.getErrorMessage()).isEqualTo(TaskRunStore.STALE_RUNNING_MESSAGE);
        assertThat(failed.getErrorMessage()).contains("stale-run reconciliation");
        assertThat(runLogRepository.findByRunIdOrderByIdAsc(running.getRunId()))
                .anySatisfy(log -> {
                    assertThat(log.getLevel()).isEqualTo("ERROR");
                    assertThat(log.getMessage()).isEqualTo(TaskRunStore.STALE_RUNNING_MESSAGE);
                });

        // The stale RUNNING row no longer blocks DISALLOW manual triggers.
        TaskRun next = coordinator.triggerManual(code, "after-stale-" + UUID.randomUUID());
        TaskRunEntity nextRun = awaitStatus(next.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(nextRun.getAttempt()).isEqualTo(1);
        assertThat(nextRun.getErrorMessage()).isNull();
    }

    @Test
    void freshQueuedAndRunningRunsAreNotReaped() {
        String queuedCode = unique("fresh-queued");
        TaskDefinitionEntity queuedTask = saveTask(queuedCode, "demo.echo", 1, 60);
        TaskRunEntity freshQueued = saveRun(queuedTask, queuedCode, TaskStatus.QUEUED, 1, null, null);

        String runningCode = unique("fresh-running");
        TaskDefinitionEntity runningTask = saveTask(runningCode, "demo.echo", 1, 60);
        TaskRunEntity freshRunning = saveRun(runningTask, runningCode, TaskStatus.RUNNING, 1,
                Instant.now().minusSeconds(5), null);

        RunReconciliationSummary cutoffSummary = runReconciliationService.reconcileStaleRuns(
                Instant.now().minusSeconds(60));
        assertThat(cutoffSummary.staleQueuedRedelivered()).isZero();
        assertThat(cutoffSummary.staleRunningFailed()).isZero();

        RunReconciliationSummary thresholdSummary = runReconciliationService.reconcileStaleRuns();
        assertThat(thresholdSummary.staleQueuedRedelivered()).isZero();
        assertThat(thresholdSummary.staleRunningFailed()).isZero();

        TaskRunEntity queuedAfter = runRepository.findByRunId(freshQueued.getRunId()).orElseThrow();
        assertThat(queuedAfter.getStatus()).isEqualTo(TaskStatus.QUEUED);
        assertThat(queuedAfter.getAttempt()).isEqualTo(1);
        TaskRunEntity runningAfter = runRepository.findByRunId(freshRunning.getRunId()).orElseThrow();
        assertThat(runningAfter.getStatus()).isEqualTo(TaskStatus.RUNNING);
        assertThat(runningAfter.getFinishedAt()).isNull();
        assertThat(runningAfter.getErrorMessage()).isNull();
    }

    @Test
    void legitimatePendingRetryIsNotReapedEvenWithFutureCutoff() throws Exception {
        String code = unique("pending-retry");
        // A 5s backoff leaves a comfortable window to run the reconciliation
        // while attempt 1's retry is legitimately pending; the terminal wait
        // below covers both remaining backoffs.
        TaskDefinitionEntity task = saveTask(code, "demo.fail", 3, 5);

        TaskRun run = coordinator.triggerManual(code, "pending-retry-" + UUID.randomUUID());
        awaitQueuedRetry(run.runId());
        assertThat(runExecutor.isInFlight(run.runId())).isTrue();

        // A future cutoff makes every row old enough; only the executor's
        // pending-retry token prevents this legitimate QUEUED row from being
        // redelivered or failed by the stale-run pass.
        RunReconciliationSummary summary = runReconciliationService.reconcileStaleRuns(
                Instant.now().plusSeconds(3600));
        assertThat(summary.inFlightSkipped()).isGreaterThanOrEqualTo(1);
        assertThat(summary.staleQueuedRedelivered()).isZero();
        assertThat(summary.staleRunningFailed()).isZero();

        TaskRunEntity stillPending = runRepository.findByRunId(run.runId()).orElseThrow();
        assertThat(stillPending.getStatus()).isEqualTo(TaskStatus.QUEUED);
        assertThat(stillPending.getAttempt()).isEqualTo(1);
        assertThat(stillPending.getStartedAt()).isNotNull();
        assertThat(stillPending.getFinishedAt()).isNull();
        assertThat(runExecutor.isInFlight(run.runId())).isTrue();

        TaskRunEntity terminal = awaitStatus(run.runId(), TaskStatus.FAILED, Duration.ofSeconds(40));
        assertThat(terminal.getAttempt()).isEqualTo(3);
        awaitNotInFlight(run.runId());
        assertThat(runExecutor.isInFlight(run.runId())).isFalse();
    }

    @Test
    void realInFlightRunningAttemptIsNotReapedEvenWithFutureCutoff() throws Exception {
        String code = unique("inflight-running");
        saveTask(code, BlockingTestHandler.TYPE, 1, 60);
        BlockingTestHandler.reset();

        TaskRun run = coordinator.triggerManual(code, "inflight-" + UUID.randomUUID());
        try {
            assertThat(BlockingTestHandler.awaitStarted(Duration.ofSeconds(20))).isTrue();
            awaitStatus(run.runId(), TaskStatus.RUNNING, Duration.ofSeconds(10));
            assertThat(runExecutor.isInFlight(run.runId())).isTrue();

            RunReconciliationSummary summary = runReconciliationService.reconcileStaleRuns(
                    Instant.now().plusSeconds(3600));
            assertThat(summary.inFlightSkipped()).isGreaterThanOrEqualTo(1);
            assertThat(summary.staleRunningFailed()).isZero();
            assertThat(summary.staleQueuedRedelivered()).isZero();

            TaskRunEntity stillRunning = runRepository.findByRunId(run.runId()).orElseThrow();
            assertThat(stillRunning.getStatus()).isEqualTo(TaskStatus.RUNNING);
            assertThat(stillRunning.getAttempt()).isEqualTo(1);
            assertThat(stillRunning.getFinishedAt()).isNull();
            assertThat(stillRunning.getErrorMessage()).isNull();
            assertThat(runExecutor.isInFlight(run.runId())).isTrue();
        } finally {
            BlockingTestHandler.release();
        }
        TaskRunEntity done = awaitStatus(run.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(done.getAttempt()).isEqualTo(1);
        awaitNotInFlight(run.runId());
        assertThat(runExecutor.isInFlight(run.runId())).isFalse();
    }

    private TaskDefinitionEntity saveTask(
            String code, String handlerType, int retryMaxAttempts, int retryBackoffSeconds) {
        TaskDefinitionEntity task = new TaskDefinitionEntity(
                code,
                "Stale " + code,
                handlerType,
                "0 15 10 1 1 ? 2099",
                "Asia/Shanghai",
                "{}",
                true,
                null,
                retryMaxAttempts,
                retryBackoffSeconds,
                ConcurrencyPolicy.DISALLOW,
                MisfirePolicy.DO_NOTHING);
        taskRepository.saveAndFlush(task);
        createdCodes.add(code);
        return task;
    }

    private TaskRunEntity saveRun(
            TaskDefinitionEntity task,
            String taskCode,
            TaskStatus status,
            int attempt,
            Instant startedAt,
            String errorMessage) {
        TaskRunEntity run = new TaskRunEntity(
                UUID.randomUUID(),
                task.getId(),
                taskCode,
                TriggerType.MANUAL,
                status,
                attempt,
                "stale-run-" + UUID.randomUUID(),
                null);
        run.setStartedAt(startedAt);
        run.setErrorMessage(errorMessage);
        return runRepository.saveAndFlush(run);
    }

    private void backdate(TaskRunEntity run, Duration age) {
        Timestamp old = Timestamp.from(Instant.now().minus(age));
        jdbcTemplate.update(
                "update sched_task_run set created_at = ?, updated_at = ? where run_id = ?",
                old, old, run.getRunId());
    }

    private void awaitQueuedRetry(UUID runId) {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            TaskRunEntity run = runRepository.findByRunId(runId).orElse(null);
            if (run != null && run.getStatus() == TaskStatus.QUEUED
                    && run.getStartedAt() != null && run.getFinishedAt() == null
                    && run.getAttempt() == 1) {
                return;
            }
            sleep();
        }
        TaskStatus last = runRepository.findByRunId(runId).map(TaskRunEntity::getStatus).orElse(null);
        throw new AssertionError("timed out waiting for run " + runId + " to wait for retry (last=" + last + ")");
    }

    private TaskRunEntity awaitStatus(UUID runId, TaskStatus expected, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        TaskRunEntity last = null;
        while (System.nanoTime() < deadline) {
            last = runRepository.findByRunId(runId).orElse(null);
            if (last != null && last.getStatus() == expected) {
                return last;
            }
            sleep();
        }
        throw new AssertionError("timed out waiting for run " + runId + " to reach " + expected
                + " (last=" + (last == null ? null : last.getStatus()) + ")");
    }

    /**
     * The database status is committed slightly before {@code runAttempt}'s
     * {@code finally} releases the dispatch token, so a terminal status does
     * not by itself prove the token is already gone. Wait for the release
     * explicitly instead of racing it.
     */
    private void awaitNotInFlight(UUID runId) {
        await("run " + runId + " to release its dispatch token", Duration.ofSeconds(10),
                () -> !runExecutor.isInFlight(runId));
    }

    private static void sleep() {
        try {
            Thread.sleep(100L);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting", exception);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class BlockingHandlerConfig {

        @Bean
        TaskHandler blockingTestHandler() {
            return new BlockingTestHandler();
        }
    }

    /**
     * Test-only handler that blocks inside execute() so a genuinely running
     * attempt can be observed while stale-run reconciliation runs.
     */
    static class BlockingTestHandler implements TaskHandler {

        static final String TYPE = "test.blocking";

        private static volatile CountDownLatch started = new CountDownLatch(1);
        private static volatile CountDownLatch release = new CountDownLatch(1);

        static void reset() {
            started = new CountDownLatch(1);
            release = new CountDownLatch(1);
        }

        static boolean awaitStarted(Duration timeout) throws InterruptedException {
            return started.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        static void release() {
            release.countDown();
        }

        @Override
        public String type() {
            return TYPE;
        }

        @Override
        public String description() {
            return "Test-only blocking handler for stale-run reconciliation";
        }

        @Override
        public void execute(TaskContext context) {
            started.countDown();
            try {
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
