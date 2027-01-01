package io.github.datagenplorix.commonbase.scheduler;

import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.await;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.farFutureCron;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.get;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.idOf;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.post;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.put;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.taskPayload;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.scheduler.service.SchedulerReconciliationService;

/**
 * M7: the persisted pause state is the desired state; reconciliation aligns
 * Quartz to it (including trigger loss and divergent trigger state), ordinary
 * edits keep a pause, and disabling / switching to manual-only clears it.
 *
 * <p>Pause suppresses only cron firings: a manual trigger is still allowed
 * while paused, and (covered by the run recovery test) queued runs and retries
 * are not frozen.</p>
 */
@SchedulerIntegrationTest
class SchedulerPausePersistenceIntegrationTest {

    private static final String CRON_EVERY_SECOND = "*/1 * * * * ?";
    private static final ZoneId TASK_ZONE = ZoneId.of("Asia/Shanghai");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

    @Autowired
    private SchedulerBackend schedulerBackend;

    @Autowired
    private SchedulerReconciliationService reconciliationService;

    @Autowired
    private TaskRunExecutor runExecutor;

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
        }
        createdCodes.clear();
    }

    @Test
    void pausedStateIsPersistedAndReconcileAlignsTriggerLossAndDrift() {
        String code = unique("pause-state");
        long id = createTask(code, farFutureCron());

        ResponseEntity<Map<String, Object>> paused = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken);
        assertThat(paused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(paused.getBody()).containsEntry("paused", true);
        assertThat(paused.getBody().get("nextFireTime")).isNull();
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isTrue();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();

        // Trigger loss (for example a rebuilt job store): reconcile must
        // re-create the trigger already paused, not active.
        schedulerBackend.cancel(code);
        assertThat(schedulerBackend.state(code)).isEmpty();
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();
        ResponseEntity<Map<String, Object>> afterLoss = getTask(id);
        assertThat(afterLoss.getBody()).containsEntry("paused", true);
        assertThat(afterLoss.getBody().get("nextFireTime")).isNull();

        // Divergent active trigger while the database still says paused:
        // reconciliation pauses it again.
        schedulerBackend.resume(code);
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isFalse();
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();

        ResponseEntity<Map<String, Object>> resumed = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resumed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resumed.getBody()).containsEntry("paused", false);
        assertThat(resumed.getBody().get("nextFireTime")).isNotNull();
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isFalse();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isFalse();

        // Divergent paused trigger while the database says active:
        // reconciliation resumes it again.
        schedulerBackend.pause(code);
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isFalse();
        ResponseEntity<Map<String, Object>> active = getTask(id);
        assertThat(active.getBody()).containsEntry("paused", false);
        assertThat(active.getBody().get("nextFireTime")).isNotNull();
    }

    @Test
    void pausedTaskSuppressesDueCronAndManualTriggerStillRuns() {
        String code = unique("pause-cron");
        long id = createTask(code, farFutureCron());

        ResponseEntity<Map<String, Object>> paused = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken);
        assertThat(paused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(paused.getBody()).containsEntry("paused", true);

        // One-shot cron at a specific instant a few seconds ahead (task zone is
        // Asia/Shanghai). It becomes due while the task is paused.
        Instant fireAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(8);
        LocalDateTime local = LocalDateTime.ofInstant(fireAt, TASK_ZONE);
        String oneShotCron = String.format("%d %d %d %d %d ? %d",
                local.getSecond(),
                local.getMinute(),
                local.getHour(),
                local.getDayOfMonth(),
                local.getMonthValue(),
                local.getYear());

        // Updating the cron of a paused task must keep it paused and rebuild the
        // trigger paused (FIRE_ONCE_NOW makes a later resume fire immediately).
        Map<String, Object> update = taskPayload(code, "demo.echo", oneShotCron);
        update.remove("code");
        update.put("misfirePolicy", "FIRE_ONCE_NOW");
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, update, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("paused", true);
        assertThat(updated.getBody().get("nextFireTime")).isNull();
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isTrue();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();

        // Manual trigger is allowed while paused (only cron is suppressed).
        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger", Map.of(), adminToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String manualRunId = (String) triggered.getBody().get("runId");
        await("manual run while paused succeeded", Duration.ofSeconds(15), () ->
                "SUCCEEDED".equals(getRun(manualRunId).get("status")));

        // Wait until the one-shot cron instant has passed; no CRON run may have
        // been created while the task is paused.
        await("one-shot cron instant to pass", Duration.ofSeconds(20),
                () -> !Instant.now().isBefore(fireAt.plusMillis(1500)));
        List<TaskRunEntity> runsBeforeResume = runRepository.findByTaskCode(code);
        assertThat(runsBeforeResume)
                .extracting(TaskRunEntity::getTriggerType)
                .containsExactly(TriggerType.MANUAL);
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();

        // Resuming fires the overdue one-shot trigger (FIRE_ONCE_NOW) and the
        // persisted state becomes active.
        ResponseEntity<Map<String, Object>> resumed = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resumed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resumed.getBody()).containsEntry("paused", false);
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isFalse();
        await("cron run after resume", Duration.ofSeconds(20), () ->
                runRepository.findByTaskCode(code).stream()
                        .anyMatch(run -> run.getTriggerType() == TriggerType.CRON
                                && run.getStatus() == TaskStatus.SUCCEEDED));

        List<TaskRunEntity> cronRuns = runRepository.findByTaskCode(code).stream()
                .filter(run -> run.getTriggerType() == TriggerType.CRON)
                .toList();
        assertThat(cronRuns).hasSize(1);
        assertThat(cronRuns.get(0).getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(cronRuns.get(0).getScheduledFireTime()).isAfterOrEqualTo(fireAt);
    }

    @Test
    void updateKeepsPauseAndDisableClearsIt() {
        String code = unique("pause-edit");
        long id = createTask(code, farFutureCron());
        int pause = post(restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause",
                Map.of(), adminToken).getStatusCode().value();
        assertThat(pause).isEqualTo(200);
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isTrue();

        // Ordinary edits (cron/params) of an enabled task keep the persisted
        // pause; the rebuilt trigger is paused too.
        Map<String, Object> edit = taskPayload(code, "demo.echo", CRON_EVERY_SECOND);
        edit.remove("code");
        edit.put("params", Map.of("message", "edited-while-paused"));
        ResponseEntity<Map<String, Object>> edited = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, edit, adminToken);
        assertThat(edited.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(edited.getBody()).containsEntry("paused", true);
        assertThat(edited.getBody().get("nextFireTime")).isNull();
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isTrue();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();

        // Disabling removes the schedule and clears the pause (re-enabling
        // starts active, matching the pre-M7 behaviour).
        Map<String, Object> disable = taskPayload(code, "demo.echo", CRON_EVERY_SECOND);
        disable.remove("code");
        disable.put("enabled", false);
        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, disable, adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(disabled.getBody()).containsEntry("enabled", false);
        assertThat(disabled.getBody()).containsEntry("paused", false);
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isFalse();
        assertThat(schedulerBackend.state(code)).isEmpty();

        Map<String, Object> enable = taskPayload(code, "demo.echo", CRON_EVERY_SECOND);
        enable.remove("code");
        enable.put("enabled", true);
        ResponseEntity<Map<String, Object>> enabled = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, enable, adminToken);
        assertThat(enabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(enabled.getBody()).containsEntry("enabled", true);
        assertThat(enabled.getBody()).containsEntry("paused", false);
        assertThat(enabled.getBody().get("nextFireTime")).isNotNull();
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isFalse();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isFalse();
    }

    @Test
    void switchingToManualOnlyClearsPause() {
        String code = unique("pause-manual");
        long id = createTask(code, farFutureCron());
        assertThat(post(restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause",
                Map.of(), adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isTrue();

        Map<String, Object> manualOnly = taskPayload(code, "demo.echo", "");
        manualOnly.remove("code");
        manualOnly.put("cronExpression", null);
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, manualOnly, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().get("cronExpression")).isNull();
        assertThat(updated.getBody()).containsEntry("paused", false);
        assertThat(updated.getBody().get("nextFireTime")).isNull();
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isFalse();
        assertThat(schedulerBackend.state(code)).isEmpty();

        // Switching back to cron starts active (no stale pause resurrected).
        Map<String, Object> backToCron = taskPayload(code, "demo.echo", farFutureCron());
        backToCron.remove("code");
        ResponseEntity<Map<String, Object>> recron = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, backToCron, adminToken);
        assertThat(recron.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(recron.getBody()).containsEntry("paused", false);
        assertThat(recron.getBody().get("nextFireTime")).isNotNull();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isFalse();
    }

    private long createTask(String code, String cron) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", cron), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        return idOf(created);
    }

    private ResponseEntity<Map<String, Object>> getTask(long id) {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response;
    }

    private Map<String, Object> getRun(String runId) {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate, "/api/v1/scheduler/runs/" + runId, adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }
}
