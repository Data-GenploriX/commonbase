package io.github.datagenplorix.commonbase.scheduler.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.ScheduleState;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerCapabilities;
import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunCoordinator;
import io.github.datagenplorix.commonbase.scheduler.mapper.TaskModelMapper;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.system.security.ConflictException;

/**
 * Shared contract for {@link SchedulerBackend} implementations. The same suite
 * runs against the Quartz-backed backend and the in-memory fake backend so both
 * are guaranteed to expose the same core scheduling semantics.
 */
public abstract class SchedulerBackendContractTest {

    @Autowired
    protected SchedulerBackend backend;

    @Autowired
    protected TaskDefinitionRepository taskRepository;

    @Autowired
    protected TaskRunRepository runRepository;

    @Autowired
    protected TaskRunLogRepository logRepository;

    @Autowired
    protected TaskRunCoordinator coordinator;

    @Autowired
    protected TaskModelMapper mapper;

    protected final List<String> codes = new ArrayList<>();

    @AfterEach
    void cleanupContractTasks() {
        for (String code : codes) {
            try {
                backend.cancel(code);
            } catch (RuntimeException ignored) {
                // best-effort cleanup
            }
            taskRepository.findByCode(code).ifPresent(taskRepository::delete);
            runRepository.deleteAll(runRepository.findByTaskCode(code));
        }
        codes.clear();
    }

    @Test
    void capabilitiesDeclareCoreFeatures() {
        assertThat(backend.name()).isNotBlank();
        SchedulerCapabilities capabilities = backend.capabilities();
        assertThat(capabilities.cron()).isTrue();
        assertThat(capabilities.pauseResume()).isTrue();
        assertThat(capabilities.triggerNow()).isTrue();
        assertThat(capabilities.retry()).isTrue();
        assertThat(capabilities.misfire()).isTrue();
        assertThat(capabilities.timeout()).isTrue();
        assertThat(capabilities.idempotency()).isTrue();
        assertThat(capabilities.runLogs()).isTrue();
        assertThat(capabilities.cluster()).isFalse();
    }

    @Test
    void scheduleRegistersTaskAndReportsNextFireTime() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinition definition = mapper.toDefinition(entity);

        ScheduleState state = backend.schedule(definition);
        assertThat(state.scheduled()).isTrue();
        assertThat(state.paused()).isFalse();
        assertThat(state.nextFireTime()).isNotNull().isAfter(Instant.now());
        assertThat(backend.state(definition.code())).isPresent();
        assertThat(backend.state(definition.code()).orElseThrow().nextFireTime())
                .isEqualTo(state.nextFireTime());
        assertThat(backend.nextFireTime(definition.code())).contains(state.nextFireTime());
    }

    @Test
    void disabledDefinitionIsNotScheduled() {
        TaskDefinitionEntity enabledEntity = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinition enabledDefinition = mapper.toDefinition(enabledEntity);
        backend.schedule(enabledDefinition);
        assertThat(backend.state(enabledDefinition.code())).isPresent();

        TaskDefinition disabledDefinition = withEnabled(enabledDefinition, false);
        ScheduleState removed = backend.schedule(disabledDefinition);
        assertThat(removed.scheduled()).isFalse();
        assertThat(backend.state(enabledDefinition.code())).isEmpty();
        assertThat(backend.nextFireTime(enabledDefinition.code())).isEmpty();

        TaskDefinitionEntity disabledEntity = saveTask("demo.echo", "0 15 10 * * ?", false);
        ScheduleState disabledState = backend.schedule(mapper.toDefinition(disabledEntity));
        assertThat(disabledState.scheduled()).isFalse();
        assertThat(backend.state(disabledEntity.getCode())).isEmpty();
    }

    @Test
    void manualOnlyDefinitionIsNotScheduledButCanBeTriggered() {
        TaskDefinitionEntity entity = saveTask("demo.echo", null, true);
        TaskDefinition definition = mapper.toDefinition(entity);
        assertThat(definition.isManualOnly()).isTrue();

        ScheduleState state = backend.schedule(definition);
        assertThat(state.scheduled()).isFalse();
        assertThat(state.paused()).isFalse();
        assertThat(state.nextFireTime()).isNull();
        assertThat(backend.state(definition.code())).isEmpty();
        assertThat(backend.nextFireTime(definition.code())).isEmpty();

        // A stale cron firing (no trigger should exist for a manual-only task)
        // must never create a CRON run.
        Instant fireTime = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        assertThat(coordinator.fireScheduled(definition.code(), fireTime)).isNull();
        assertThat(runRepository.findByTaskCode(definition.code())).isEmpty();

        TaskRun run = backend.triggerNow(definition, "manual-only-" + UUID.randomUUID());
        assertThat(run.triggerType()).isEqualTo(TriggerType.MANUAL);
        assertThat(run.status()).isEqualTo(TaskStatus.QUEUED);
        assertThat(run.scheduledFireTime()).isNull();
        awaitStatus(run.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(backend.state(definition.code())).isEmpty();
        assertThat(runRepository.findByTaskCode(definition.code()))
                .filteredOn(entry -> entry.getTriggerType() == TriggerType.CRON)
                .isEmpty();
    }

    @Test
    void cronAndManualOnlySwitchAddsAndRemovesTrigger() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinition cron = mapper.toDefinition(entity);
        backend.schedule(cron);
        assertThat(backend.state(cron.code())).isPresent();

        // Switching to manual-only removes the previously registered trigger.
        ScheduleState manualOnlyState = backend.schedule(withCron(cron, null));
        assertThat(manualOnlyState.scheduled()).isFalse();
        assertThat(backend.state(cron.code())).isEmpty();

        // A blank cron expression is also manual-only.
        backend.schedule(cron);
        assertThat(backend.state(cron.code())).isPresent();
        ScheduleState blankState = backend.schedule(withCron(cron, "   "));
        assertThat(blankState.scheduled()).isFalse();
        assertThat(backend.state(cron.code())).isEmpty();

        // Reconciliation treats an enabled manual-only definition as unscheduled
        // and keeps removing any old trigger for the same task.
        backend.schedule(cron);
        assertThat(backend.state(cron.code())).isPresent();
        backend.reconcile(List.of(withCron(cron, null)));
        assertThat(backend.state(cron.code())).isEmpty();

        // Switching back to a cron definition registers the trigger again.
        ScheduleState restored = backend.schedule(cron);
        assertThat(restored.scheduled()).isTrue();
        assertThat(restored.nextFireTime()).isNotNull();
    }

    @Test
    void pauseAndResumeToggleNextFireTime() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinition definition = mapper.toDefinition(entity);
        backend.schedule(definition);

        ScheduleState paused = backend.pause(definition.code());
        assertThat(paused.scheduled()).isTrue();
        assertThat(paused.paused()).isTrue();
        assertThat(paused.nextFireTime()).isNull();
        assertThat(backend.state(definition.code()).orElseThrow().paused()).isTrue();
        assertThat(backend.nextFireTime(definition.code())).isEmpty();

        // Manual trigger is allowed while the schedule is paused.
        TaskRun run = backend.triggerNow(definition, "paused-" + UUID.randomUUID());
        awaitStatus(run.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(backend.state(definition.code()).orElseThrow().paused()).isTrue();

        ScheduleState resumed = backend.resume(definition.code());
        assertThat(resumed.scheduled()).isTrue();
        assertThat(resumed.paused()).isFalse();
        assertThat(resumed.nextFireTime()).isNotNull().isAfter(Instant.now());

        ScheduleState pausedAgain = backend.pause(definition.code());
        assertThat(pausedAgain.paused()).isTrue();
        ScheduleState resumedAgain = backend.resume(definition.code());
        assertThat(resumedAgain.paused()).isFalse();
    }

    @Test
    void updateReplacesScheduleAndPreservesPausedState() {
        // Derive the cron months from the next three month starts in the
        // definition timezone so the "next fire moves later" ordering holds
        // regardless of the current date (fixed Jan/Feb/Mar crons fail when
        // the January occurrence has just passed, e.g. around New Year).
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        ZonedDateTime firstMonth = ZonedDateTime.now(zone)
                .plusMonths(1)
                .withDayOfMonth(1)
                .withHour(0)
                .withMinute(0)
                .withSecond(0)
                .withNano(0);
        ZonedDateTime secondMonth = firstMonth.plusMonths(1);
        ZonedDateTime thirdMonth = firstMonth.plusMonths(2);
        TaskDefinitionEntity entity = saveTask("demo.echo",
                "0 0 0 1 " + firstMonth.getMonthValue() + " ?", true);
        TaskDefinition definition = mapper.toDefinition(entity);
        backend.schedule(definition);
        Instant january = backend.state(definition.code()).orElseThrow().nextFireTime();
        assertThat(january).isNotNull();

        TaskDefinition february = withCron(definition,
                "0 0 0 1 " + secondMonth.getMonthValue() + " ?");
        ScheduleState updated = backend.schedule(february);
        assertThat(updated.nextFireTime()).isNotNull().isAfter(january);

        backend.pause(definition.code());
        // Once a pause is persisted, the desired state is part of the
        // definition handed to schedule() (see TaskDefinition.paused()).
        TaskDefinition march = withPaused(withCron(definition,
                "0 0 0 1 " + thirdMonth.getMonthValue() + " ?"), true);
        ScheduleState pausedUpdate = backend.schedule(march);
        assertThat(pausedUpdate.paused()).isTrue();
        assertThat(pausedUpdate.nextFireTime()).isNull();

        ScheduleState resumed = backend.resume(definition.code());
        assertThat(resumed.paused()).isFalse();
        assertThat(resumed.nextFireTime()).isAfter(updated.nextFireTime());
    }

    @Test
    void pausedDefinitionIsCreatedPausedEvenWithoutAnExistingTrigger() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinition active = mapper.toDefinition(entity);
        TaskDefinition paused = withPaused(active, true);
        assertThat(paused.paused()).isTrue();

        // No trigger existed before: scheduling a paused definition must not
        // create it active, even for a moment.
        ScheduleState created = backend.schedule(paused);
        assertThat(created.scheduled()).isTrue();
        assertThat(created.paused()).isTrue();
        assertThat(created.nextFireTime()).isNull();
        assertThat(backend.state(paused.code()).orElseThrow().paused()).isTrue();

        // Trigger loss (for example a rebuilt job store) must not lose the
        // desired pause.
        backend.cancel(paused.code());
        assertThat(backend.state(paused.code())).isEmpty();
        ScheduleState recreated = backend.schedule(paused);
        assertThat(recreated.scheduled()).isTrue();
        assertThat(recreated.paused()).isTrue();
        assertThat(recreated.nextFireTime()).isNull();

        // Scheduling the active definition resumes the existing paused trigger.
        ScheduleState resumed = backend.schedule(active);
        assertThat(resumed.scheduled()).isTrue();
        assertThat(resumed.paused()).isFalse();
        assertThat(resumed.nextFireTime()).isNotNull();
    }

    @Test
    void reconcileAppliesPausedStateFromDefinitionsEvenWhenTriggerWasMissing() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinition active = mapper.toDefinition(entity);
        TaskDefinition paused = withPaused(active, true);

        backend.schedule(active);
        assertThat(backend.state(active.code()).orElseThrow().paused()).isFalse();

        // DB says paused while the trigger is still active -> reconcile pauses.
        backend.reconcile(List.of(paused));
        assertThat(backend.state(active.code()).orElseThrow().paused()).isTrue();

        // Trigger is lost while the DB still says paused -> reconcile rebuilds
        // it paused.
        backend.cancel(active.code());
        backend.reconcile(List.of(paused));
        ScheduleState rebuilt = backend.state(active.code()).orElseThrow();
        assertThat(rebuilt.scheduled()).isTrue();
        assertThat(rebuilt.paused()).isTrue();
        assertThat(rebuilt.nextFireTime()).isNull();

        // DB says active while the trigger is paused -> reconcile resumes it.
        backend.reconcile(List.of(active));
        ScheduleState resumed = backend.state(active.code()).orElseThrow();
        assertThat(resumed.paused()).isFalse();
        assertThat(resumed.nextFireTime()).isNotNull();
    }

    @Test
    void cancelRemovesSchedule() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinition definition = mapper.toDefinition(entity);
        backend.schedule(definition);
        assertThat(backend.state(definition.code())).isPresent();

        backend.cancel(definition.code());
        assertThat(backend.state(definition.code())).isEmpty();
        assertThat(backend.nextFireTime(definition.code())).isEmpty();
        backend.cancel(definition.code());
        assertThat(backend.state(definition.code())).isEmpty();
    }

    @Test
    void reconcileSchedulesEnabledAndRemovesOrphans() {
        TaskDefinitionEntity a = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinitionEntity b = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinitionEntity disabled = saveTask("demo.echo", "0 15 10 * * ?", false);
        TaskDefinition definitionA = mapper.toDefinition(a);
        TaskDefinition definitionB = mapper.toDefinition(b);

        backend.reconcile(List.of(definitionA, definitionB, mapper.toDefinition(disabled)));
        assertThat(backend.state(definitionA.code())).isPresent();
        assertThat(backend.state(definitionB.code())).isPresent();
        assertThat(backend.state(disabled.getCode())).isEmpty();

        TaskDefinitionEntity orphan = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinition orphanDefinition = mapper.toDefinition(orphan);
        backend.schedule(orphanDefinition);
        assertThat(backend.state(orphanDefinition.code())).isPresent();

        backend.reconcile(List.of(definitionA));
        assertThat(backend.state(definitionA.code())).isPresent();
        assertThat(backend.state(definitionB.code())).isEmpty();
        assertThat(backend.state(orphanDefinition.code())).isEmpty();
    }

    @Test
    void triggerNowRunsEchoHandlerAndWritesLogs() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true,
                "{\"message\":\"contract-hello\"}");
        TaskDefinition definition = mapper.toDefinition(entity);
        backend.schedule(definition);

        String idempotencyKey = "contract-key-" + UUID.randomUUID();
        TaskRun run = backend.triggerNow(definition, idempotencyKey);
        assertThat(run.id()).isNotNull();
        assertThat(run.runId()).isNotNull();
        assertThat(run.taskCode()).isEqualTo(definition.code());
        assertThat(run.triggerType()).isEqualTo(TriggerType.MANUAL);
        assertThat(run.status()).isEqualTo(TaskStatus.QUEUED);
        assertThat(run.attempt()).isEqualTo(1);
        assertThat(run.idempotencyKey()).isEqualTo(idempotencyKey);
        assertThat(run.scheduledFireTime()).isNull();

        TaskRunEntity finished = awaitStatus(run.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThat(finished.getAttempt()).isEqualTo(1);
        assertThat(finished.getStartedAt()).isNotNull();
        assertThat(finished.getFinishedAt()).isNotNull();
        assertThat(finished.getErrorMessage()).isNull();

        awaitTrue("run logs", Duration.ofSeconds(5),
                () -> !logRepository.findByRunIdOrderByIdAsc(run.runId()).isEmpty());
        List<TaskRunLogEntity> logs = logRepository.findByRunIdOrderByIdAsc(run.runId());
        assertThat(logs).anySatisfy(entry -> {
            assertThat(entry.getLevel()).isEqualTo("INFO");
            assertThat(entry.getMessage()).contains("demo.echo");
            assertThat(entry.getMessage()).contains("contract-hello");
            assertThat(entry.getMessage()).contains(idempotencyKey);
        });
        assertThat(logs).allSatisfy(entry -> {
            assertThat(entry.getRunId()).isEqualTo(run.runId());
            assertThat(entry.getAttempt()).isEqualTo(1);
            assertThat(entry.getCreatedAt()).isNotNull();
        });
    }

    @Test
    void triggerNowGeneratesIdempotencyKeyWhenAbsent() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinition definition = mapper.toDefinition(entity);

        TaskRun fromNull = backend.triggerNow(definition, null);
        assertThat(fromNull.idempotencyKey()).isNotBlank();
        assertThat(UUID.fromString(fromNull.idempotencyKey())).isNotNull();
        awaitStatus(fromNull.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));

        TaskRun fromBlank = backend.triggerNow(definition, "   ");
        assertThat(fromBlank.idempotencyKey()).isNotBlank();
        assertThat(fromBlank.idempotencyKey()).isNotEqualTo(fromNull.idempotencyKey());
        awaitStatus(fromBlank.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
    }

    @Test
    void triggerNowEnforcesIdempotencyConcurrencyAndEnabledState() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true);
        TaskDefinition definition = mapper.toDefinition(entity);
        String key = "contract-idem-" + UUID.randomUUID();

        TaskRun first = backend.triggerNow(definition, key);
        awaitStatus(first.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
        assertThatThrownBy(() -> backend.triggerNow(definition, key))
                .isInstanceOf(ConflictException.class);

        TaskRunEntity active = new TaskRunEntity(
                UUID.randomUUID(), entity.getId(), definition.code(), TriggerType.MANUAL,
                TaskStatus.RUNNING, 1, "active-" + UUID.randomUUID(), null);
        runRepository.saveAndFlush(active);
        assertThatThrownBy(() -> backend.triggerNow(definition, "other-" + UUID.randomUUID()))
                .isInstanceOf(ConflictException.class);
        runRepository.delete(active);
        runRepository.flush();

        TaskRun second = backend.triggerNow(definition, "other-" + UUID.randomUUID());
        assertThat(second.status()).isEqualTo(TaskStatus.QUEUED);
        awaitStatus(second.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));

        entity.setEnabled(false);
        taskRepository.saveAndFlush(entity);
        assertThatThrownBy(() -> backend.triggerNow(definition, "disabled-" + UUID.randomUUID()))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void fireScheduledIsIdempotentPerFireTime() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true);
        Instant fireTime = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(10);
        String expectedKey = "cron:" + entity.getCode() + ":" + fireTime.toEpochMilli();

        TaskRun first = coordinator.fireScheduled(entity.getCode(), fireTime);
        assertThat(first).isNotNull();
        assertThat(first.triggerType()).isEqualTo(TriggerType.CRON);
        assertThat(first.status()).isEqualTo(TaskStatus.QUEUED);
        assertThat(first.attempt()).isEqualTo(1);
        assertThat(first.idempotencyKey()).isEqualTo(expectedKey);
        assertThat(first.scheduledFireTime()).isEqualTo(fireTime);

        assertThat(coordinator.fireScheduled(entity.getCode(), fireTime)).isNull();
        assertThat(runRepository.findByTaskCode(entity.getCode()))
                .filteredOn(run -> expectedKey.equals(run.getIdempotencyKey()))
                .hasSize(1);
        awaitStatus(first.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));

        TaskRun next = coordinator.fireScheduled(entity.getCode(), fireTime.plusSeconds(1));
        assertThat(next).isNotNull();
        assertThat(next.idempotencyKey())
                .isEqualTo("cron:" + entity.getCode() + ":" + fireTime.plusSeconds(1).toEpochMilli());
        awaitStatus(next.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));
    }

    @Test
    void fireScheduledSkipsConcurrencyBlockedAndDisabledTasks() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "0 15 10 * * ?", true);
        Instant fireTime = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(5);

        TaskRunEntity active = new TaskRunEntity(
                UUID.randomUUID(), entity.getId(), entity.getCode(), TriggerType.MANUAL,
                TaskStatus.RUNNING, 1, "active-" + UUID.randomUUID(), null);
        runRepository.saveAndFlush(active);
        assertThat(coordinator.fireScheduled(entity.getCode(), fireTime)).isNull();
        runRepository.delete(active);
        runRepository.flush();

        TaskRun accepted = coordinator.fireScheduled(entity.getCode(), fireTime);
        assertThat(accepted).isNotNull();
        awaitStatus(accepted.runId(), TaskStatus.SUCCEEDED, Duration.ofSeconds(15));

        entity.setEnabled(false);
        taskRepository.saveAndFlush(entity);
        assertThat(coordinator.fireScheduled(entity.getCode(), fireTime.plusSeconds(1))).isNull();
    }

    @Test
    void scheduledCronFiresRuns() {
        TaskDefinitionEntity entity = saveTask("demo.echo", "*/1 * * * * ?", true);
        TaskDefinition definition = mapper.toDefinition(entity);
        backend.schedule(definition);

        awaitTrue("scheduled cron run succeeded", Duration.ofSeconds(30), () ->
                runRepository.findByTaskCodeOrderByCreatedAtDescIdDesc(definition.code()).stream()
                        .anyMatch(run -> run.getTriggerType() == TriggerType.CRON
                                && run.getStatus() == TaskStatus.SUCCEEDED));
        TaskRunEntity cronRun = runRepository.findByTaskCodeOrderByCreatedAtDescIdDesc(definition.code())
                .stream()
                .filter(run -> run.getTriggerType() == TriggerType.CRON
                        && run.getStatus() == TaskStatus.SUCCEEDED)
                .findFirst()
                .orElseThrow();
        assertThat(cronRun.getScheduledFireTime()).isNotNull();
        assertThat(cronRun.getIdempotencyKey())
                .startsWith("cron:" + definition.code() + ":");
        assertThat(cronRun.getAttempt()).isEqualTo(1);
        backend.cancel(definition.code());
    }

    protected TaskDefinitionEntity saveTask(String handlerType, String cron, boolean enabled) {
        return saveTask(handlerType, cron, enabled, "{}");
    }

    protected TaskDefinitionEntity saveTask(String handlerType, String cron, boolean enabled, String paramsJson) {
        String code = "contract-" + UUID.randomUUID().toString().substring(0, 8);
        TaskDefinitionEntity entity = new TaskDefinitionEntity(
                code,
                "Contract " + code,
                handlerType,
                cron,
                "Asia/Shanghai",
                paramsJson,
                enabled,
                null,
                1,
                60,
                ConcurrencyPolicy.DISALLOW,
                MisfirePolicy.DO_NOTHING);
        taskRepository.saveAndFlush(entity);
        codes.add(code);
        return entity;
    }

    protected static TaskDefinition withCron(TaskDefinition definition, String cron) {
        return new TaskDefinition(
                definition.code(),
                definition.name(),
                definition.handlerType(),
                cron,
                definition.timezone(),
                definition.params(),
                definition.enabled(),
                definition.paused(),
                definition.timeoutSeconds(),
                definition.retryMaxAttempts(),
                definition.retryBackoffSeconds(),
                definition.concurrencyPolicy(),
                definition.misfirePolicy());
    }

    protected static TaskDefinition withEnabled(TaskDefinition definition, boolean enabled) {
        return new TaskDefinition(
                definition.code(),
                definition.name(),
                definition.handlerType(),
                definition.cronExpression(),
                definition.timezone(),
                definition.params(),
                enabled,
                definition.paused(),
                definition.timeoutSeconds(),
                definition.retryMaxAttempts(),
                definition.retryBackoffSeconds(),
                definition.concurrencyPolicy(),
                definition.misfirePolicy());
    }

    protected static TaskDefinition withPaused(TaskDefinition definition, boolean paused) {
        return new TaskDefinition(
                definition.code(),
                definition.name(),
                definition.handlerType(),
                definition.cronExpression(),
                definition.timezone(),
                definition.params(),
                definition.enabled(),
                paused,
                definition.timeoutSeconds(),
                definition.retryMaxAttempts(),
                definition.retryBackoffSeconds(),
                definition.concurrencyPolicy(),
                definition.misfirePolicy());
    }

    protected TaskRunEntity awaitStatus(UUID runId, TaskStatus expected, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            TaskRunEntity run = runRepository.findByRunId(runId).orElse(null);
            if (run != null && run.getStatus() == expected) {
                return run;
            }
            sleep();
        }
        TaskStatus last = runRepository.findByRunId(runId).map(TaskRunEntity::getStatus).orElse(null);
        throw new AssertionError("timed out waiting for run " + runId + " to reach " + expected + " (last=" + last + ")");
    }

    protected void awaitTrue(String description, Duration timeout, Supplier<Boolean> condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (Boolean.TRUE.equals(condition.get())) {
                return;
            }
            sleep();
        }
        throw new AssertionError("timed out waiting for " + description);
    }

    private static void sleep() {
        try {
            Thread.sleep(100L);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting", exception);
        }
    }
}
