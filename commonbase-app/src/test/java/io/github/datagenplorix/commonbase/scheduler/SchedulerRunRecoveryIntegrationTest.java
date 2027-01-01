package io.github.datagenplorix.commonbase.scheduler;

import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.backend.SchedulerStartupRecovery;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunCoordinator;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.scheduler.service.TaskDefinitionService;

/**
 * H1: startup run reconciliation for runs left behind by a previous process.
 */
@SchedulerIntegrationTest
class SchedulerRunRecoveryIntegrationTest {

    private static final String CRON = "0 15 10 * * ?";

    @Autowired
    private SchedulerStartupRecovery recovery;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

    @Autowired
    private TaskRunLogRepository runLogRepository;

    @Autowired
    private TaskRunCoordinator coordinator;

    @Autowired
    private TaskRunExecutor runExecutor;

    @Autowired
    private SchedulerBackend schedulerBackend;

    @Autowired
    private TaskDefinitionService taskDefinitionService;

    private final List<String> createdCodes = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (String code : createdCodes) {
            try {
                schedulerBackend.cancel(code);
                runExecutor.cancelPendingRetries(code);
            } catch (RuntimeException ignored) {
                // best-effort cleanup
            }
            taskRepository.findByCode(code).ifPresent(taskRepository::delete);
            runRepository.deleteAll(runRepository.findByTaskCode(code));
        }
        createdCodes.clear();
    }

    @Test
    void runningRunIsFailedAsInterruptedAndNoLongerBlocksTheTask() {
        TaskDefinitionEntity task = saveTask("demo.echo", true, 1);
        TaskRunEntity running = saveRun(task, task.getCode(), TaskStatus.RUNNING, 1,
                Instant.now().minusSeconds(30), null, null);

        SchedulerStartupRecovery.RecoverySummary summary =
                recovery.recoverActiveRuns(Instant.now().plusSeconds(60));
        assertThat(summary.interruptedRunningFailed()).isGreaterThanOrEqualTo(1);

        TaskRunEntity recovered = runRepository.findByRunId(running.getRunId()).orElseThrow();
        assertThat(recovered.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(recovered.getFinishedAt()).isNotNull();
        assertThat(recovered.getErrorMessage())
                .isEqualTo(io.github.datagenplorix.commonbase.scheduler.execution.TaskRunStore
                        .RESTART_INTERRUPTED_MESSAGE);
        assertThat(recovered.getErrorMessage()).contains("restart");
        assertThat(runLogRepository.findByRunIdOrderByIdAsc(running.getRunId()))
                .anySatisfy(log -> {
                    assertThat(log.getLevel()).isEqualTo("ERROR");
                    assertThat(log.getMessage()).contains("interrupted by application restart");
                });
        assertThat(runRepository.existsByTaskCodeAndStatusIn(
                task.getCode(), EnumSet.of(TaskStatus.QUEUED, TaskStatus.RUNNING))).isFalse();

        // DISALLOW must no longer be blocked by the interrupted RUNNING row.
        var manual = coordinator.triggerManual(task.getCode(), "after-restart-" + UUID.randomUUID());
        TaskRunEntity manualRun = awaitStatus(manual.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(manualRun.getAttempt()).isEqualTo(1);
    }

    @Test
    void queuedRunIsRedeliveredAndSucceeds() {
        TaskDefinitionEntity task = saveTask("demo.echo", true, 1);
        TaskRunEntity queued = saveRun(task, task.getCode(), TaskStatus.QUEUED, 1, null, null, null);

        SchedulerStartupRecovery.RecoverySummary summary =
                recovery.recoverActiveRuns(Instant.now().plusSeconds(60));
        assertThat(summary.queuedRedelivered()).isGreaterThanOrEqualTo(1);

        TaskRunEntity recovered = awaitStatus(queued.getRunId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(recovered.getAttempt()).isEqualTo(1);
        assertThat(recovered.getStartedAt()).isNotNull();
        assertThat(recovered.getFinishedAt()).isNotNull();
        assertThat(recovered.getErrorMessage()).isNull();
    }

    @Test
    void queuedRetryIsRedeliveredAsRetryAndAdvancesAttempt() {
        TaskDefinitionEntity task = saveTask("demo.echo", true, 3);
        TaskRunEntity queuedRetry = saveRun(task, task.getCode(), TaskStatus.QUEUED, 1,
                Instant.now().minusSeconds(10), null, "previous failure");

        recovery.recoverActiveRuns(Instant.now().plusSeconds(60));

        TaskRunEntity recovered = awaitStatus(
                queuedRetry.getRunId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(recovered.getAttempt()).isEqualTo(2);
        assertThat(recovered.getErrorMessage()).isNull();
    }

    @Test
    void queuedRunForDisabledOrMissingTaskIsCanceledWithReason() {
        TaskDefinitionEntity disabledTask = saveTask("demo.echo", false, 3);
        TaskRunEntity disabledRun = saveRun(disabledTask, disabledTask.getCode(), TaskStatus.QUEUED, 1,
                null, null, null);

        String ghostCode = unique("recover-ghost");
        createdCodes.add(ghostCode);
        TaskRunEntity ghostRun = saveRun(null, ghostCode, TaskStatus.QUEUED, 1, null, null, null);

        recovery.recoverActiveRuns(Instant.now().plusSeconds(60));

        TaskRunEntity canceledDisabled = runRepository.findByRunId(disabledRun.getRunId()).orElseThrow();
        assertThat(canceledDisabled.getStatus()).isEqualTo(TaskStatus.CANCELED);
        assertThat(canceledDisabled.getFinishedAt()).isNotNull();
        assertThat(canceledDisabled.getErrorMessage()).contains("disabled or deleted");

        TaskRunEntity canceledGhost = runRepository.findByRunId(ghostRun.getRunId()).orElseThrow();
        assertThat(canceledGhost.getStatus()).isEqualTo(TaskStatus.CANCELED);
        assertThat(canceledGhost.getFinishedAt()).isNotNull();
        assertThat(canceledGhost.getErrorMessage()).contains("disabled or deleted");
        assertThat(runLogRepository.findByRunIdOrderByIdAsc(disabledRun.getRunId()))
                .anySatisfy(log -> assertThat(log.getMessage()).contains("startup recovery"));
        assertThat(runRepository.existsByTaskCodeAndStatusIn(
                disabledTask.getCode(), EnumSet.of(TaskStatus.QUEUED, TaskStatus.RUNNING))).isFalse();
    }

    @Test
    void pausedTaskStillFailsInterruptedRunAndRedeliversQueuedRetry() {
        TaskDefinitionEntity task = saveTask("demo.echo", true, 3);
        taskDefinitionService.pause(task.getId(), null);
        assertThat(taskRepository.findByCode(task.getCode()).orElseThrow().isPaused()).isTrue();
        assertThat(schedulerBackend.state(task.getCode()).orElseThrow().paused()).isTrue();

        TaskRunEntity legacyRunning = saveRun(task, task.getCode(), TaskStatus.RUNNING, 1,
                Instant.now().minusSeconds(30), null, null);
        TaskRunEntity queuedRetry = saveRun(task, task.getCode(), TaskStatus.QUEUED, 1,
                Instant.now().minusSeconds(10), null, "previous failure");

        // Pause only suppresses cron firings; startup run reconciliation keeps
        // the pre-M7 policy for enabled paused tasks: stale RUNNING is failed
        // and a queued retry is re-dispatched.
        recovery.recoverActiveRuns(Instant.now().plusSeconds(60));

        TaskRunEntity recovered = awaitStatus(queuedRetry.getRunId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(recovered.getAttempt()).isEqualTo(2);
        TaskRunEntity failed = runRepository.findByRunId(legacyRunning.getRunId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(failed.getErrorMessage()).isEqualTo(
                io.github.datagenplorix.commonbase.scheduler.execution.TaskRunStore
                        .RESTART_INTERRUPTED_MESSAGE);

        // Recovery must not clear or override the persisted pause.
        assertThat(taskRepository.findByCode(task.getCode()).orElseThrow().isPaused()).isTrue();
        assertThat(schedulerBackend.state(task.getCode()).orElseThrow().paused()).isTrue();
    }

    @Test
    void runsCreatedAfterTheCutoffAreLeftUntouched() {
        TaskDefinitionEntity task = saveTask("demo.echo", true, 1);
        TaskRunEntity running = saveRun(task, task.getCode(), TaskStatus.RUNNING, 1,
                Instant.now().minusSeconds(5), null, null);

        SchedulerStartupRecovery.RecoverySummary oldRuns =
                recovery.recoverActiveRuns(Instant.now().minusSeconds(3600));
        assertThat(oldRuns.interruptedRunningFailed()).isZero();
        assertThat(runRepository.findByRunId(running.getRunId()).orElseThrow().getStatus())
                .isEqualTo(TaskStatus.RUNNING);

        SchedulerStartupRecovery.RecoverySummary allRuns =
                recovery.recoverActiveRuns(Instant.now().plusSeconds(60));
        assertThat(allRuns.interruptedRunningFailed()).isGreaterThanOrEqualTo(1);
        assertThat(runRepository.findByRunId(running.getRunId()).orElseThrow().getStatus())
                .isEqualTo(TaskStatus.FAILED);
    }

    private TaskDefinitionEntity saveTask(String handlerType, boolean enabled, int retryMaxAttempts) {
        String code = "recover-" + UUID.randomUUID().toString().substring(0, 8);
        TaskDefinitionEntity task = new TaskDefinitionEntity(
                code,
                "Recovery " + code,
                handlerType,
                CRON,
                "Asia/Shanghai",
                "{}",
                enabled,
                null,
                retryMaxAttempts,
                0,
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
            Instant finishedAt,
            String errorMessage) {
        TaskRunEntity run = new TaskRunEntity(
                UUID.randomUUID(),
                task == null ? null : task.getId(),
                taskCode,
                TriggerType.MANUAL,
                status,
                attempt,
                "recovery-run-" + UUID.randomUUID(),
                null);
        run.setStartedAt(startedAt);
        run.setFinishedAt(finishedAt);
        run.setErrorMessage(errorMessage);
        return runRepository.saveAndFlush(run);
    }

    private TaskRunEntity awaitStatus(UUID runId, TaskStatus expected, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            TaskRunEntity run = runRepository.findByRunId(runId).orElse(null);
            if (run != null && run.getStatus() == expected) {
                return run;
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for run " + runId, exception);
            }
        }
        TaskStatus last = runRepository.findByRunId(runId).map(TaskRunEntity::getStatus).orElse(null);
        throw new AssertionError("timed out waiting for run " + runId + " to reach " + expected
                + " (last=" + last + ")");
    }
}
