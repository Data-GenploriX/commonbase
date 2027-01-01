package io.github.datagenplorix.commonbase.scheduler;

import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.await;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.backend.SchedulerStartupRecovery;
import io.github.datagenplorix.commonbase.scheduler.config.QuartzStartupDeferral;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunStore;
import io.github.datagenplorix.commonbase.scheduler.mapper.TaskModelMapper;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;

/**
 * H6: startup recovery must complete before Quartz is allowed to acquire and
 * fire triggers.
 *
 * <p>A real process restart is simulated on the shared application context:
 * Quartz is put into standby (the state {@code SchedulerFactoryBean} is in
 * when its auto-startup is deferred), a one-shot trigger becomes due, and a
 * RUNNING run from the "previous process" is left in the database. The test
 * then calls the same {@link SchedulerStartupRecovery#run} entry point the
 * application uses at startup.</p>
 *
 * <p>The trigger is scheduled more than Quartz's idle wait time (30s by
 * default) in the future so the still-running scheduler thread cannot have
 * pre-acquired it before standby; this keeps the simulation deterministic.</p>
 */
@SchedulerIntegrationTest
class SchedulerStartupOrderIntegrationTest {

    @Autowired
    private SchedulerStartupRecovery recovery;

    @Autowired
    private Scheduler quartzScheduler;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

    @Autowired
    private SchedulerBackend schedulerBackend;

    @Autowired
    private TaskModelMapper mapper;

    @Autowired
    private TaskRunExecutor runExecutor;

    @Autowired
    private QuartzStartupDeferral quartzStartupDeferral;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> createdCodes = new ArrayList<>();

    @Test
    void interruptedRunningRunIsFailedBeforeQuartzFiresTheDueTrigger() throws Exception {
        // The customizer ran in this real context: Quartz auto-startup was
        // deferred, and recovery started the scheduler when the context came up.
        assertThat(quartzStartupDeferral.isDeferred()).isTrue();
        assertThat(quartzScheduler.isStarted()).isTrue();
        assertThat(quartzScheduler.isInStandbyMode()).isFalse();

        // One-shot cron for a specific UTC instant. Quartz pre-acquires
        // triggers up to its idle wait time (30s by default) ahead of the fire
        // time, so keep the fire time safely outside that acquisition window:
        // nothing can have acquired it while the scheduler is put into standby.
        Instant fireAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(36);
        LocalDateTime local = LocalDateTime.ofInstant(fireAt, ZoneOffset.UTC);
        String cron = String.format("%d %d %d %d %d ? %d",
                local.getSecond(),
                local.getMinute(),
                local.getHour(),
                local.getDayOfMonth(),
                local.getMonthValue(),
                local.getYear());
        String code = unique("startup-order");
        createdCodes.add(code);

        // Simulate the restart window: Quartz stops acquiring triggers. Note
        // that StdScheduler.isStarted() stays true after standby once the
        // scheduler has run, so standby mode is what distinguishes the states.
        quartzScheduler.standby();
        assertThat(quartzScheduler.isInStandbyMode()).isTrue();

        TaskDefinitionEntity task = saveTask(code, cron);
        schedulerBackend.schedule(mapper.toDefinition(task));

        // RUNNING row left behind by the previous process. Backdate created_at
        // to before this process started so startup recovery treats it as
        // interrupted (the same way a row written by the old process is).
        TaskRunEntity legacyRun = saveRun(task, code, TaskStatus.RUNNING, 1);
        jdbcTemplate.update(
                "UPDATE sched_task_run SET created_at = ? WHERE run_id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofHours(1))),
                legacyRun.getRunId());

        // The one-shot trigger becomes due while Quartz is still not serving
        // triggers. Nothing may run yet.
        await("one-shot trigger fire time to pass", Duration.ofSeconds(50),
                () -> !Instant.now().isBefore(fireAt.plusMillis(1500)));
        assertThat(runRepository.findByTaskCode(code))
                .extracting(TaskRunEntity::getStatus)
                .containsExactly(TaskStatus.RUNNING);

        // The production startup path: reconcile, fail interrupted runs,
        // re-dispatch queued runs, and only then start Quartz.
        recovery.run(new DefaultApplicationArguments(new String[0]));

        assertThat(quartzScheduler.isStarted()).isTrue();
        assertThat(quartzScheduler.isInStandbyMode()).isFalse();
        TaskRunEntity recovered = runRepository.findByRunId(legacyRun.getRunId()).orElseThrow();
        assertThat(recovered.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(recovered.getErrorMessage()).isEqualTo(TaskRunStore.RESTART_INTERRUPTED_MESSAGE);

        // If Quartz had fired before the stale RUNNING row was failed, the
        // DISALLOW concurrency check would have skipped this firing. Because
        // this trigger only matches once, the firing would be lost forever.
        await("due trigger to fire after recovery", Duration.ofSeconds(20), () -> {
            List<TaskRunEntity> runs = runRepository.findByTaskCode(code);
            return runs.stream().anyMatch(run -> run.getTriggerType() == TriggerType.CRON
                    && run.getStatus() == TaskStatus.SUCCEEDED);
        });

        List<TaskRunEntity> runs = runRepository.findByTaskCode(code);
        List<TaskRunEntity> cronRuns = runs.stream()
                .filter(run -> run.getTriggerType() == TriggerType.CRON)
                .toList();
        assertThat(cronRuns).hasSize(1);
        TaskRunEntity cronRun = cronRuns.get(0);
        assertThat(cronRun.getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(cronRun.getScheduledFireTime()).isNotNull();
        assertThat(cronRun.getScheduledFireTime()).isAfterOrEqualTo(fireAt);
        assertThat(cronRun.getIdempotencyKey()).startsWith("cron:" + code + ":");
        assertThat(runs).hasSize(2);
    }

    @AfterEach
    void cleanup() throws SchedulerException {
        try {
            for (String code : createdCodes) {
                try {
                    schedulerBackend.cancel(code);
                } catch (RuntimeException ignored) {
                    // best-effort cleanup
                }
                try {
                    runExecutor.cancelPendingRetries(code);
                } catch (RuntimeException ignored) {
                    // best-effort cleanup
                }
                taskRepository.findByCode(code).ifPresent(taskRepository::delete);
                runRepository.deleteAll(runRepository.findByTaskCode(code));
            }
        } finally {
            createdCodes.clear();
            // The shared application context must keep a running scheduler for
            // the other scheduler integration tests, even after a failed test.
            if (quartzScheduler.isInStandbyMode()) {
                quartzScheduler.start();
            }
        }
    }

    private TaskDefinitionEntity saveTask(String code, String cron) {
        TaskDefinitionEntity task = new TaskDefinitionEntity(
                code,
                "Startup order " + code,
                "demo.echo",
                cron,
                "UTC",
                "{}",
                true,
                null,
                1,
                0,
                ConcurrencyPolicy.DISALLOW,
                MisfirePolicy.FIRE_ONCE_NOW);
        taskRepository.saveAndFlush(task);
        return task;
    }

    private TaskRunEntity saveRun(
            TaskDefinitionEntity task, String taskCode, TaskStatus status, int attempt) {
        TaskRunEntity run = new TaskRunEntity(
                UUID.randomUUID(),
                task.getId(),
                taskCode,
                TriggerType.MANUAL,
                status,
                attempt,
                "startup-order-legacy-" + UUID.randomUUID(),
                null);
        run.setStartedAt(Instant.now().minusSeconds(30));
        return runRepository.saveAndFlush(run);
    }
}
