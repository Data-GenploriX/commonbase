package io.github.datagenplorix.commonbase.scheduler;

import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.await;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.farFutureCron;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.get;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.items;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.post;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.put;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.runId;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.taskPayload;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.TriggerKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.scheduler.api.ManualTaskRequest;
import io.github.datagenplorix.commonbase.scheduler.api.ManualTaskService;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.backend.QuartzSchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunCoordinator;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.scheduler.service.SchedulerReconciliationService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;

/**
 * Phase 7 manual-only task support: task definitions without a cron never
 * register a Quartz trigger, can be triggered manually, and the
 * {@link ManualTaskService} facade creates/reuses one definition per taskCode.
 */
@SchedulerIntegrationTest
class SchedulerManualTaskIntegrationTest {

    private static final String JOB_GROUP = QuartzSchedulerBackend.JOB_GROUP;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

    @Autowired
    private TaskRunLogRepository logRepository;

    @Autowired
    private SchedulerBackend schedulerBackend;

    @Autowired
    private TaskRunExecutor runExecutor;

    @Autowired
    private TaskRunCoordinator coordinator;

    @Autowired
    private ManualTaskService manualTaskService;

    @Autowired
    private SchedulerReconciliationService reconciliationService;

    @Autowired
    private Scheduler quartzScheduler;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> createdCodes = new ArrayList<>();
    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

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
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'scheduler_task' and resource_id = ?",
                    code);
        }
        createdCodes.clear();
    }

    @Test
    void manualOnlyTaskIsCreatedWithoutTriggerFromApiAndRunsManually() throws Exception {
        String code = unique("api-manual-only");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", null), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        Map<String, Object> body = created.getBody();
        assertThat(body).isNotNull();
        assertThat(body.get("code")).isEqualTo(code);
        assertThat(body.get("cronExpression")).isNull();
        assertThat(body.get("enabled")).isEqualTo(true);
        assertThat(body.get("paused")).isEqualTo(false);
        assertThat(body.get("nextFireTime")).isNull();
        long id = ((Number) body.get("id")).longValue();

        // A manual-only task has no Quartz job/trigger.
        assertThat(schedulerBackend.state(code)).isEmpty();
        assertThat(quartzScheduler.checkExists(TriggerKey.triggerKey(code, JOB_GROUP))).isFalse();
        assertThat(quartzScheduler.checkExists(JobKey.jobKey(code, JOB_GROUP))).isFalse();

        ResponseEntity<Map<String, Object>> fetched = get(
                restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken);
        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetched.getBody().get("cronExpression")).isNull();
        assertThat(fetched.getBody().get("enabled")).isEqualTo(true);
        assertThat(fetched.getBody().get("paused")).isEqualTo(false);
        assertThat(fetched.getBody().get("nextFireTime")).isNull();

        ResponseEntity<Map<String, Object>> listed = get(
                restTemplate, "/api/v1/scheduler/tasks?keyword=" + code + "&page=1&size=10", adminToken);
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(listed)).hasSize(1);
        assertThat(items(listed).get(0).get("cronExpression")).isNull();
        assertThat(items(listed).get(0).get("paused")).isEqualTo(false);
        assertThat(items(listed).get(0).get("nextFireTime")).isNull();

        // The normal manual trigger path works for a manual-only task.
        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger", Map.of(), adminToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> run = triggered.getBody();
        assertThat(run).isNotNull();
        assertThat(run.get("taskCode")).isEqualTo(code);
        assertThat(run.get("triggerType")).isEqualTo("MANUAL");
        assertThat(run.get("scheduledFireTime")).isNull();
        UUID runUuid = UUID.fromString(runId(run));
        awaitRunStatus(runUuid, TaskStatus.SUCCEEDED);

        // Reconciliation never turns a manual-only task into a scheduled one.
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(code)).isEmpty();
        assertThat(quartzScheduler.checkExists(TriggerKey.triggerKey(code, JOB_GROUP))).isFalse();
        // Even a stale cron firing cannot create a CRON run for a manual-only task.
        assertThat(coordinator.fireScheduled(code, Instant.now())).isNull();
        assertThat(runRepository.findByTaskCode(code))
                .filteredOn(entry -> entry.getTriggerType() == TriggerType.CRON)
                .isEmpty();
    }

    @Test
    void blankOrMissingCronCreatesManualOnlyTask() throws Exception {
        String blankCode = unique("api-blank-cron");
        ResponseEntity<Map<String, Object>> blank = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(blankCode, "demo.echo", "   "), adminToken);
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(blankCode);
        assertThat(blank.getBody().get("cronExpression")).isNull();
        assertThat(blank.getBody().get("enabled")).isEqualTo(true);
        assertThat(blank.getBody().get("nextFireTime")).isNull();
        assertThat(schedulerBackend.state(blankCode)).isEmpty();
        assertThat(quartzScheduler.checkExists(TriggerKey.triggerKey(blankCode, JOB_GROUP))).isFalse();

        String missingCode = unique("api-missing-cron");
        Map<String, Object> payload = taskPayload(missingCode, "demo.echo", farFutureCron());
        payload.remove("cronExpression");
        ResponseEntity<Map<String, Object>> missing = post(
                restTemplate, "/api/v1/scheduler/tasks", payload, adminToken);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(missingCode);
        assertThat(missing.getBody().get("cronExpression")).isNull();
        assertThat(schedulerBackend.state(missingCode)).isEmpty();
    }

    @Test
    void cronAndManualOnlyCanBeSwitchedThroughTheApi() throws Exception {
        String code = unique("api-cron-switch");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();
        assertThat(schedulerBackend.state(code)).isPresent();
        assertThat(quartzScheduler.checkExists(TriggerKey.triggerKey(code, JOB_GROUP))).isTrue();

        // cron -> manual-only removes the registered trigger.
        Map<String, Object> toManualOnly = taskPayload(code, "demo.echo", "");
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, toManualOnly, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().get("cronExpression")).isNull();
        assertThat(updated.getBody().get("paused")).isEqualTo(false);
        assertThat(updated.getBody().get("nextFireTime")).isNull();
        assertThat(schedulerBackend.state(code)).isEmpty();
        assertThat(quartzScheduler.checkExists(TriggerKey.triggerKey(code, JOB_GROUP))).isFalse();

        // Manual-only tasks cannot be paused/resumed (no schedule to control).
        ResponseEntity<Map<String, Object>> pause = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken);
        assertThat(pause.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(pause.getBody()).containsEntry("error", "conflict");
        assertThat((String) pause.getBody().get("message")).contains("manual-only");
        ResponseEntity<Map<String, Object>> resume = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resume.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // Manual trigger still runs while the task has no schedule.
        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger", Map.of(), adminToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        awaitRunStatus(UUID.fromString(runId(triggered.getBody())), TaskStatus.SUCCEEDED);

        // Blank whitespace is treated as manual-only as well.
        Map<String, Object> toBlank = taskPayload(code, "demo.echo", "   ");
        ResponseEntity<Map<String, Object>> blankUpdated = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, toBlank, adminToken);
        assertThat(blankUpdated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(blankUpdated.getBody().get("cronExpression")).isNull();
        assertThat(schedulerBackend.state(code)).isEmpty();

        // manual-only -> cron registers the trigger again.
        Map<String, Object> backToCron = taskPayload(code, "demo.echo", farFutureCron());
        ResponseEntity<Map<String, Object>> cronUpdated = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, backToCron, adminToken);
        assertThat(cronUpdated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cronUpdated.getBody().get("cronExpression")).isEqualTo(farFutureCron());
        assertThat(cronUpdated.getBody().get("nextFireTime")).isNotNull();
        assertThat(schedulerBackend.state(code)).isPresent();
        assertThat(quartzScheduler.checkExists(TriggerKey.triggerKey(code, JOB_GROUP))).isTrue();

        // Regular cron pause/resume keeps working after switching back.
        assertThat(post(restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(post(restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void manualTaskServiceCreatesReusesUpdatesAndAudits() throws Exception {
        String code = unique("manual-svc");
        createdCodes.add(code);
        String actor = "governance-test-actor";

        ManualTaskRequest first = new ManualTaskRequest(
                code, "Manual " + code, "demo.echo", Map.of("message", "first"), null);
        TaskRun run1 = manualTaskService.trigger(first, actor);
        assertThat(run1.runId()).isNotNull();
        assertThat(run1.taskCode()).isEqualTo(code);
        assertThat(run1.triggerType()).isEqualTo(TriggerType.MANUAL);
        assertThat(run1.status()).isEqualTo(TaskStatus.QUEUED);
        awaitRunStatus(run1.runId(), TaskStatus.SUCCEEDED);

        TaskDefinitionEntity created = taskRepository.findByCode(code).orElseThrow();
        assertThat(created.getCronExpression()).isNull();
        assertThat(created.isEnabled()).isTrue();
        assertThat(created.getHandlerType()).isEqualTo("demo.echo");
        assertThat(created.getName()).isEqualTo("Manual " + code);
        assertThat(created.getParams()).contains("\"message\":\"first\"");
        assertThat(created.getTimeoutSeconds()).isNull();
        assertThat(created.getRetryMaxAttempts()).isEqualTo(1);
        assertThat(created.getRetryBackoffSeconds()).isEqualTo(60);
        assertThat(created.getConcurrencyPolicy().name()).isEqualTo("DISALLOW");
        assertThat(created.getMisfirePolicy().name()).isEqualTo("DO_NOTHING");
        assertThat(created.getCreatedBy()).isEqualTo(actor);
        assertThat(created.getUpdatedBy()).isEqualTo(actor);
        assertThat(schedulerBackend.state(code)).isEmpty();
        assertThat(quartzScheduler.checkExists(TriggerKey.triggerKey(code, JOB_GROUP))).isFalse();

        // A second trigger for the same taskCode reuses the definition.
        TaskRun run2 = manualTaskService.trigger(first, actor);
        assertThat(run2.runId()).isNotEqualTo(run1.runId());
        awaitRunStatus(run2.runId(), TaskStatus.SUCCEEDED);
        assertThat(taskRepository.findByCode(code).orElseThrow().getId()).isEqualTo(created.getId());
        Long definitions = jdbcTemplate.queryForObject(
                "select count(*) from sched_task_definition where code = ?", Long.class, code);
        assertThat(definitions).isEqualTo(1L);

        // A changed request is reflected on the manual-only definition before the run.
        ManualTaskRequest changed = new ManualTaskRequest(
                code, "Renamed " + code, "demo.echo", Map.of("message", "second"), 45);
        TaskRun run3 = manualTaskService.trigger(changed, actor);
        awaitRunStatus(run3.runId(), TaskStatus.SUCCEEDED);
        TaskDefinitionEntity updated = taskRepository.findByCode(code).orElseThrow();
        assertThat(updated.getId()).isEqualTo(created.getId());
        assertThat(updated.getName()).isEqualTo("Renamed " + code);
        assertThat(updated.getParams()).contains("\"message\":\"second\"");
        assertThat(updated.getTimeoutSeconds()).isEqualTo(45);
        assertThat(updated.getCronExpression()).isNull();
        assertThat(updated.getUpdatedBy()).isEqualTo(actor);
        await("run log records the latest params", Duration.ofSeconds(5), () ->
                logRepository.findByRunIdOrderByIdAsc(run3.runId()).stream()
                        .anyMatch(entry -> entry.getMessage().contains("second")));

        // The task is visible in the scheduler list as manual-only.
        ResponseEntity<Map<String, Object>> listed = get(
                restTemplate, "/api/v1/scheduler/tasks?keyword=" + code + "&page=1&size=10", adminToken);
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(listed)).hasSize(1);
        Map<String, Object> item = items(listed).get(0);
        assertThat(item.get("cronExpression")).isNull();
        assertThat(item.get("handlerType")).isEqualTo("demo.echo");
        assertThat(item.get("enabled")).isEqualTo(true);
        assertThat(item.get("paused")).isEqualTo(false);
        assertThat(item.get("nextFireTime")).isNull();

        // Audit rows carry the caller actor.
        assertThat(auditCount("SCHEDULER_TASK_CREATE", code, actor)).isEqualTo(1L);
        assertThat(auditCount("SCHEDULER_TASK_UPDATE", code, actor)).isEqualTo(1L);
        assertThat(auditCount("SCHEDULER_TASK_TRIGGER", code, actor)).isEqualTo(3L);
    }

    @Test
    void manualTaskServiceRejectsUnknownHandlerConflictAndDisabled() throws Exception {
        String actor = "governance-conflict-actor";

        String unknownCode = unique("manual-unknown");
        assertThatThrownBy(() -> manualTaskService.trigger(
                new ManualTaskRequest(unknownCode, "Unknown handler", "missing.handler", Map.of(), null),
                actor))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("missing.handler");
        assertThat(taskRepository.findByCode(unknownCode)).isEmpty();

        // Existing cron task with the same code: handler mismatch is a conflict.
        String cronCode = unique("manual-conflict");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(cronCode, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(cronCode);
        assertThatThrownBy(() -> manualTaskService.trigger(
                new ManualTaskRequest(cronCode, "Mismatch", "demo.fail", Map.of(), null), actor))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("demo.echo");
        assertThat(runRepository.findByTaskCode(cronCode)).isEmpty();

        // Disabled manual-only task: trigger is rejected and no run is created.
        String disabledCode = unique("manual-disabled");
        createdCodes.add(disabledCode);
        TaskRun createdRun = manualTaskService.trigger(
                new ManualTaskRequest(disabledCode, "Disabled soon", "demo.echo", Map.of(), null), actor);
        awaitRunStatus(createdRun.runId(), TaskStatus.SUCCEEDED);
        long disabledId = taskRepository.findByCode(disabledCode).orElseThrow().getId();
        Map<String, Object> disable = taskPayload(disabledCode, "demo.echo", null);
        disable.put("enabled", false);
        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate, "/api/v1/scheduler/tasks/" + disabledId, disable, adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(disabled.getBody().get("enabled")).isEqualTo(false);

        assertThatThrownBy(() -> manualTaskService.trigger(
                new ManualTaskRequest(disabledCode, "Disabled soon", "demo.echo", Map.of(), null), actor))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("disabled");
        assertThat(runRepository.findByTaskCode(disabledCode)).hasSize(1);
    }

    @Test
    void manualTaskServiceOnlyReusesManualOnlyDefinitions() throws Exception {
        String actor = "governance-cron-conflict-actor";

        // Pre-existing cron task with the same task code and handler: the
        // manual-task facade must reject it instead of silently running it
        // with its own (different) configured parameters.
        String cronCode = unique("manual-cron-conflict");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(cronCode, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(cronCode);

        assertThatThrownBy(() -> manualTaskService.trigger(
                new ManualTaskRequest(cronCode, "Reused cron task", "demo.echo",
                        Map.of("message", "from-service"), 30),
                actor))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("cron-scheduled");
        assertThat(runRepository.findByTaskCode(cronCode)).isEmpty();
        TaskDefinitionEntity cronEntity = taskRepository.findByCode(cronCode).orElseThrow();
        assertThat(cronEntity.getCronExpression()).isEqualTo(farFutureCron());
        assertThat(cronEntity.getName()).isEqualTo("Task " + cronCode);
        assertThat(cronEntity.getParams()).contains("\"message\":\"hello\"");
        assertThat(cronEntity.getTimeoutSeconds()).isNull();
        assertThat(schedulerBackend.state(cronCode)).isPresent();
        assertThat(quartzScheduler.checkExists(TriggerKey.triggerKey(cronCode, JOB_GROUP))).isTrue();
        assertThat(auditCount("SCHEDULER_TASK_TRIGGER", cronCode, actor)).isZero();

        // Handler and disabled checks are evaluated before the cron conflict.
        assertThatThrownBy(() -> manualTaskService.trigger(
                new ManualTaskRequest(cronCode, "Wrong handler", "demo.fail", Map.of(), null), actor))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("demo.echo");
        String disabledCronCode = unique("manual-cron-disabled");
        Map<String, Object> disabledCron = taskPayload(disabledCronCode, "demo.echo", farFutureCron());
        disabledCron.put("enabled", false);
        ResponseEntity<Map<String, Object>> disabledCronCreated = post(
                restTemplate, "/api/v1/scheduler/tasks", disabledCron, adminToken);
        assertThat(disabledCronCreated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(disabledCronCode);
        assertThatThrownBy(() -> manualTaskService.trigger(
                new ManualTaskRequest(disabledCronCode, "Disabled cron", "demo.echo", Map.of(), null),
                actor))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("disabled");
        assertThat(runRepository.findByTaskCode(disabledCronCode)).isEmpty();

        // A manual-only definition switched to cron through the scheduler page
        // is no longer reusable through the manual-task facade.
        String switchedCode = unique("manual-switched-cron");
        createdCodes.add(switchedCode);
        TaskRun manualRun = manualTaskService.trigger(
                new ManualTaskRequest(switchedCode, "Switched", "demo.echo",
                        Map.of("message", "manual"), null),
                actor);
        awaitRunStatus(manualRun.runId(), TaskStatus.SUCCEEDED);
        long switchedId = taskRepository.findByCode(switchedCode).orElseThrow().getId();
        Map<String, Object> toCron = taskPayload(switchedCode, "demo.echo", farFutureCron());
        toCron.put("name", "Switched to cron");
        ResponseEntity<Map<String, Object>> switched = put(
                restTemplate, "/api/v1/scheduler/tasks/" + switchedId, toCron, adminToken);
        assertThat(switched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(schedulerBackend.state(switchedCode)).isPresent();

        assertThatThrownBy(() -> manualTaskService.trigger(
                new ManualTaskRequest(switchedCode, "Reused after switch", "demo.echo",
                        Map.of("message", "manual-2"), null),
                actor))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("cron-scheduled");
        assertThat(runRepository.findByTaskCode(switchedCode)).hasSize(1);
        TaskDefinitionEntity switchedEntity = taskRepository.findByCode(switchedCode).orElseThrow();
        assertThat(switchedEntity.getCronExpression()).isEqualTo(farFutureCron());
        assertThat(switchedEntity.getName()).isEqualTo("Switched to cron");
        assertThat(switchedEntity.getParams()).contains("\"message\":\"hello\"");
        assertThat(switchedEntity.getParams()).doesNotContain("manual-2");
        assertThat(auditCount("SCHEDULER_TASK_TRIGGER", switchedCode, actor)).isEqualTo(1L);
    }

    @Test
    void manualTaskConflictDoesNotModifyDefinitionAndSuccessUsesLatestSnapshot() throws Exception {
        String code = unique("manual-atomic");
        createdCodes.add(code);
        String firstActor = "manual-first-actor";
        String blockedActor = "manual-blocked-actor";
        String successActor = "manual-success-actor";

        ManualTaskRequest first = new ManualTaskRequest(
                code, "Initial " + code, "demo.echo", Map.of("message", "first"), null);
        TaskRun run1 = manualTaskService.trigger(first, firstActor);
        awaitRunStatus(run1.runId(), TaskStatus.SUCCEEDED);
        TaskDefinitionEntity before = taskRepository.findByCode(code).orElseThrow();

        // One active MANUAL run blocks this DISALLOW manual-only definition.
        TaskRunEntity active = new TaskRunEntity(
                UUID.randomUUID(), before.getId(), code, TriggerType.MANUAL, TaskStatus.RUNNING,
                1, "manual-active-" + UUID.randomUUID(), null);
        runRepository.saveAndFlush(active);

        ManualTaskRequest blocked = new ManualTaskRequest(
                code, "Blocked " + code, "demo.echo", Map.of("message", "blocked"), 30);
        assertThatThrownBy(() -> manualTaskService.trigger(blocked, blockedActor))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("active run");

        // The rejected trigger must not have changed the definition, bumped its
        // version, or written update/trigger audit rows.
        TaskDefinitionEntity afterBlocked = taskRepository.findByCode(code).orElseThrow();
        assertThat(afterBlocked.getName()).isEqualTo(before.getName());
        assertThat(afterBlocked.getParams()).isEqualTo(before.getParams());
        assertThat(afterBlocked.getTimeoutSeconds()).isEqualTo(before.getTimeoutSeconds());
        assertThat(afterBlocked.getUpdatedBy()).isEqualTo(firstActor);
        assertThat(afterBlocked.getVersion()).isEqualTo(before.getVersion());
        assertThat(runRepository.findByTaskCode(code)).hasSize(2);
        assertThat(auditCount("SCHEDULER_TASK_UPDATE", code, blockedActor)).isZero();
        assertThat(auditCount("SCHEDULER_TASK_TRIGGER", code, blockedActor)).isZero();
        assertThat(auditCount("SCHEDULER_TASK_UPDATE", code, firstActor)).isZero();

        // A second conflicting request with different values is equally inert.
        ManualTaskRequest blockedAgain = new ManualTaskRequest(
                code, "Blocked again " + code, "demo.echo", Map.of("message", "blocked-again"), 60);
        assertThatThrownBy(() -> manualTaskService.trigger(blockedAgain, blockedActor))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("active run");
        TaskDefinitionEntity stillBlocked = taskRepository.findByCode(code).orElseThrow();
        assertThat(stillBlocked.getName()).isEqualTo(before.getName());
        assertThat(stillBlocked.getParams()).isEqualTo(before.getParams());
        assertThat(stillBlocked.getTimeoutSeconds()).isEqualTo(before.getTimeoutSeconds());
        assertThat(stillBlocked.getUpdatedBy()).isEqualTo(firstActor);

        // Once the blocker is gone the changed request succeeds atomically: the
        // definition is updated and the new run snapshots the latest values.
        runRepository.delete(active);
        runRepository.flush();
        ManualTaskRequest success = new ManualTaskRequest(
                code, "Success " + code, "demo.echo", Map.of("message", "second"), 45);
        TaskRun run2 = manualTaskService.trigger(success, successActor);
        awaitRunStatus(run2.runId(), TaskStatus.SUCCEEDED);
        TaskDefinitionEntity updated = taskRepository.findByCode(code).orElseThrow();
        assertThat(updated.getName()).isEqualTo(success.name());
        assertThat(updated.getParams()).contains("\"message\":\"second\"");
        assertThat(updated.getTimeoutSeconds()).isEqualTo(45);
        assertThat(updated.getUpdatedBy()).isEqualTo(successActor);

        TaskRunEntity run2Entity = runRepository.findByRunId(run2.runId()).orElseThrow();
        assertThat(run2Entity.getDefinitionSnapshot())
                .contains("\"handlerType\":\"demo.echo\"")
                .contains("second")
                .contains("\"timeoutSeconds\":45");
        assertThat(auditCount("SCHEDULER_TASK_UPDATE", code, successActor)).isEqualTo(1L);
        assertThat(auditCount("SCHEDULER_TASK_TRIGGER", code, successActor)).isEqualTo(1L);
        assertThat(auditCount("SCHEDULER_TASK_TRIGGER", code, firstActor)).isEqualTo(1L);
        assertThat(auditCount("SCHEDULER_TASK_TRIGGER", code, blockedActor)).isZero();
        await("run log records the latest params", Duration.ofSeconds(5), () ->
                logRepository.findByRunIdOrderByIdAsc(run2.runId()).stream()
                        .anyMatch(entry -> entry.getMessage().contains("second")));
    }

    private Long auditCount(String action, String code, String actor) {
        return jdbcTemplate.queryForObject(
                "select count(*) from audit_log where action = ? and resource_type = 'scheduler_task' "
                        + "and resource_id = ? and actor = ?",
                Long.class, action, code, actor);
    }

    private TaskRunEntity awaitRunStatus(UUID runId, TaskStatus expected) {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        TaskRunEntity last = null;
        while (System.nanoTime() < deadline) {
            last = runRepository.findByRunId(runId).orElse(null);
            if (last != null && last.getStatus() == expected) {
                return last;
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for run " + runId, exception);
            }
        }
        throw new AssertionError("timed out waiting for run " + runId + " to reach " + expected
                + " (last=" + (last == null ? null : last.getStatus()) + ")");
    }
}
