package io.github.datagenplorix.commonbase.scheduler;

import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.await;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.delete;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.farFutureCron;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.get;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.items;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.post;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.put;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.runId;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.taskPayload;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.total;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.quartz.Scheduler;
import org.quartz.TriggerKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;

/**
 * End-to-end REST tests for the scheduler module against PostgreSQL and the
 * real Quartz backend.
 */
@SchedulerIntegrationTest
class SchedulerApiIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

    @Autowired
    private SchedulerBackend schedulerBackend;

    @Autowired
    private TaskRunExecutor runExecutor;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Scheduler quartzScheduler;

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
        createdCodes.clear();
    }

    @Test
    void createGetUpdateAndDeleteTask() {
        String code = unique("api-crud");
        Map<String, Object> payload = taskPayload(code, "demo.echo", "0 15 10 1 1 ? 2099");

        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks", payload, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        Map<String, Object> body = created.getBody();
        assertThat(body).isNotNull();
        long id = ((Number) body.get("id")).longValue();
        assertThat(body.get("code")).isEqualTo(code);
        assertThat(body.get("name")).isEqualTo("Task " + code);
        assertThat(body.get("handlerType")).isEqualTo("demo.echo");
        assertThat(body.get("cronExpression")).isEqualTo("0 15 10 1 1 ? 2099");
        assertThat(body.get("timezone")).isEqualTo("Asia/Shanghai");
        assertThat(body.get("params")).isEqualTo(Map.of("message", "hello"));
        assertThat(body.get("enabled")).isEqualTo(true);
        assertThat(body.get("paused")).isEqualTo(false);
        assertThat(body.get("nextFireTime")).isNotNull();
        assertThat(body.get("timeoutSeconds")).isNull();
        assertThat(((Number) body.get("retryMaxAttempts")).intValue()).isEqualTo(1);
        assertThat(((Number) body.get("retryBackoffSeconds")).intValue()).isEqualTo(60);
        assertThat(body.get("concurrencyPolicy")).isEqualTo("DISALLOW");
        assertThat(body.get("misfirePolicy")).isEqualTo("DO_NOTHING");
        assertThat(body.get("createdAt")).isNotNull();
        assertThat(body.get("updatedAt")).isNotNull();
        String firstNextFireTime = (String) body.get("nextFireTime");

        ResponseEntity<Map<String, Object>> fetched = get(
                restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken);
        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetched.getBody()).containsEntry("code", code);

        ResponseEntity<Map<String, Object>> listed = get(
                restTemplate, "/api/v1/scheduler/tasks?keyword=" + code + "&page=1&size=10", adminToken);
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(listed)).extracting(item -> item.get("code")).contains(code);
        assertThat(((Number) listed.getBody().get("page")).intValue()).isEqualTo(1);
        assertThat(((Number) listed.getBody().get("size")).intValue()).isEqualTo(10);
        assertThat(total(listed)).isGreaterThanOrEqualTo(1);

        Map<String, Object> update = taskPayload(code, "demo.echo", "0 30 11 2 2 ? 2099");
        update.remove("code");
        update.put("code", code + "-attempted-change");
        update.put("name", "Updated " + code);
        update.put("params", new LinkedHashMap<>(Map.of("message", "bye")));
        update.put("timeoutSeconds", 30);
        update.put("retryMaxAttempts", 2);
        update.put("retryBackoffSeconds", 5);
        update.put("concurrencyPolicy", "ALLOW");
        update.put("misfirePolicy", "FIRE_ONCE_NOW");
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, update, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> updatedBody = updated.getBody();
        assertThat(updatedBody).isNotNull();
        assertThat(updatedBody.get("code")).as("code must be immutable").isEqualTo(code);
        assertThat(updatedBody.get("name")).isEqualTo("Updated " + code);
        assertThat(updatedBody.get("cronExpression")).isEqualTo("0 30 11 2 2 ? 2099");
        assertThat(updatedBody.get("params")).isEqualTo(Map.of("message", "bye"));
        assertThat(((Number) updatedBody.get("timeoutSeconds")).intValue()).isEqualTo(30);
        assertThat(((Number) updatedBody.get("retryMaxAttempts")).intValue()).isEqualTo(2);
        assertThat(((Number) updatedBody.get("retryBackoffSeconds")).intValue()).isEqualTo(5);
        assertThat(updatedBody.get("concurrencyPolicy")).isEqualTo("ALLOW");
        assertThat(updatedBody.get("misfirePolicy")).isEqualTo("FIRE_ONCE_NOW");
        assertThat(updatedBody.get("nextFireTime")).isNotNull();
        assertThat(updatedBody.get("nextFireTime")).isNotEqualTo(firstNextFireTime);

        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        ResponseEntity<Map<String, Object>> missing = get(
                restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody()).containsEntry("error", "not_found");
    }

    @Test
    void defaultsAreAppliedWhenOptionalFieldsAreOmitted() {
        String code = unique("api-defaults");
        Map<String, Object> minimal = new LinkedHashMap<>();
        minimal.put("code", code);
        minimal.put("name", "Defaults " + code);
        minimal.put("handlerType", "demo.echo");
        minimal.put("cronExpression", farFutureCron());

        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks", minimal, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        Map<String, Object> body = created.getBody();
        assertThat(body).isNotNull();
        assertThat(body.get("enabled")).isEqualTo(true);
        assertThat(body.get("timezone")).isEqualTo("Asia/Shanghai");
        assertThat(body.get("params")).isEqualTo(Map.of());
        assertThat(body.get("timeoutSeconds")).isNull();
        assertThat(((Number) body.get("retryMaxAttempts")).intValue()).isEqualTo(1);
        assertThat(((Number) body.get("retryBackoffSeconds")).intValue()).isEqualTo(60);
        assertThat(body.get("concurrencyPolicy")).isEqualTo("DISALLOW");
        assertThat(body.get("misfirePolicy")).isEqualTo("DO_NOTHING");
        assertThat(body.get("paused")).isEqualTo(false);
        assertThat(body.get("nextFireTime")).isNotNull();
    }

    @Test
    void invalidRequestsReturn400AndDuplicateCodeReturns409() {
        String code = unique("api-validation");
        createdCodes.add(code);

        Map<String, Object> badHandler = taskPayload(code, "missing.handler", farFutureCron());
        assertBadRequest(post(restTemplate, "/api/v1/scheduler/tasks", badHandler, adminToken));

        Map<String, Object> badCron = taskPayload(code, "demo.echo", "not-a-cron");
        assertBadRequest(post(restTemplate, "/api/v1/scheduler/tasks", badCron, adminToken));

        Map<String, Object> badTimezone = taskPayload(code, "demo.echo", farFutureCron());
        badTimezone.put("timezone", "Mars/Olympus");
        assertBadRequest(post(restTemplate, "/api/v1/scheduler/tasks", badTimezone, adminToken));

        Map<String, Object> badTimeout = taskPayload(code, "demo.echo", farFutureCron());
        badTimeout.put("timeoutSeconds", 0);
        assertBadRequest(post(restTemplate, "/api/v1/scheduler/tasks", badTimeout, adminToken));

        Map<String, Object> badRetry = taskPayload(code, "demo.echo", farFutureCron());
        badRetry.put("retryMaxAttempts", 0);
        assertBadRequest(post(restTemplate, "/api/v1/scheduler/tasks", badRetry, adminToken));

        Map<String, Object> badBackoff = taskPayload(code, "demo.echo", farFutureCron());
        badBackoff.put("retryBackoffSeconds", -1);
        assertBadRequest(post(restTemplate, "/api/v1/scheduler/tasks", badBackoff, adminToken));

        Map<String, Object> missingName = taskPayload(code, "demo.echo", farFutureCron());
        missingName.remove("name");
        assertBadRequest(post(restTemplate, "/api/v1/scheduler/tasks", missingName, adminToken));

        Map<String, Object> nonObjectParams = taskPayload(code, "demo.echo", farFutureCron());
        nonObjectParams.put("params", List.of("not", "an", "object"));
        assertBadRequest(post(restTemplate, "/api/v1/scheduler/tasks", nonObjectParams, adminToken));

        Map<String, Object> badEnum = taskPayload(code, "demo.echo", farFutureCron());
        badEnum.put("concurrencyPolicy", "SOMETIMES");
        assertBadRequest(post(restTemplate, "/api/v1/scheduler/tasks", badEnum, adminToken));

        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<Map<String, Object>> duplicate = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicate.getBody()).containsEntry("error", "conflict");
    }

    @Test
    void pauseResumeAndEnabledStateControlScheduling() {
        String code = unique("api-pause");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();

        ResponseEntity<Map<String, Object>> paused = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken);
        assertThat(paused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(paused.getBody()).containsEntry("paused", true);
        assertThat(paused.getBody().get("nextFireTime")).isNull();

        ResponseEntity<Map<String, Object>> pausedAgain = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken);
        assertThat(pausedAgain.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(pausedAgain.getBody()).containsEntry("paused", true);

        ResponseEntity<Map<String, Object>> resumed = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resumed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resumed.getBody()).containsEntry("paused", false);
        assertThat(resumed.getBody().get("nextFireTime")).isNotNull();

        Map<String, Object> disable = taskPayload(code, "demo.echo", farFutureCron());
        disable.put("enabled", false);
        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, disable, adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(disabled.getBody()).containsEntry("enabled", false);
        assertThat(disabled.getBody()).containsEntry("paused", false);
        assertThat(disabled.getBody().get("nextFireTime")).isNull();

        ResponseEntity<Map<String, Object>> pauseDisabled = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken);
        assertThat(pauseDisabled.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        ResponseEntity<Map<String, Object>> resumeDisabled = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resumeDisabled.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        ResponseEntity<Map<String, Object>> triggerDisabled = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger", Map.of(), adminToken);
        assertThat(triggerDisabled.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        Map<String, Object> enable = taskPayload(code, "demo.echo", farFutureCron());
        enable.remove("code");
        enable.put("enabled", true);
        ResponseEntity<Map<String, Object>> enabled = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, enable, adminToken);
        assertThat(enabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(enabled.getBody()).containsEntry("enabled", true);
        assertThat(enabled.getBody().get("nextFireTime")).isNotNull();
    }

    @Test
    void pauseAndResumeRescheduleAnUnscheduledEnabledTask() {
        String code = unique("api-pause-unscheduled");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();

        // Simulate drift: enabled definition without a Quartz trigger.
        schedulerBackend.cancel(code);
        assertThat(schedulerBackend.state(code)).isEmpty();

        ResponseEntity<Map<String, Object>> paused = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken);
        assertThat(paused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(paused.getBody()).containsEntry("paused", true);
        assertThat(schedulerBackend.state(code)).isPresent();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();

        ResponseEntity<Map<String, Object>> resumed = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resumed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resumed.getBody()).containsEntry("paused", false);
        assertThat(resumed.getBody().get("nextFireTime")).isNotNull();

        schedulerBackend.cancel(code);
        ResponseEntity<Map<String, Object>> resumedAgain = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resumedAgain.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resumedAgain.getBody()).containsEntry("paused", false);
        assertThat(schedulerBackend.state(code)).isPresent();
    }

    @Test
    void manualTriggerRunsEchoHandlerAndExposesRunLogs() {
        String code = unique("api-trigger");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();

        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger", Map.of(), adminToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> run = triggered.getBody();
        assertThat(run).isNotNull();
        assertThat(run.get("id")).isInstanceOf(Number.class);
        assertThat(run.get("taskCode")).isEqualTo(code);
        assertThat(run.get("triggerType")).isEqualTo("MANUAL");
        assertThat(run.get("status")).isIn("QUEUED", "RUNNING", "SUCCEEDED");
        assertThat(run.get("scheduledFireTime")).isNull();
        assertThat(run.get("idempotencyKey")).isInstanceOf(String.class);
        assertThat((String) run.get("idempotencyKey")).isNotBlank();
        assertThat(((Number) run.get("attempt")).intValue()).isEqualTo(1);
        assertThat(run.get("createdAt")).isNotNull();
        String runId = runId(run);

        await("manual run succeeded", Duration.ofSeconds(15), () ->
                "SUCCEEDED".equals(getRun(runId).get("status")));
        Map<String, Object> finished = getRun(runId);
        assertThat(finished.get("startedAt")).isNotNull();
        assertThat(finished.get("finishedAt")).isNotNull();
        assertThat(finished.get("errorMessage")).isNull();
        assertThat(((Number) finished.get("attempt")).intValue()).isEqualTo(1);

        ResponseEntity<Map<String, Object>> logsResponse = get(
                restTemplate, "/api/v1/scheduler/runs/" + runId + "/logs?page=1&size=50", adminToken);
        assertThat(logsResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> logs = items(logsResponse);
        assertThat(logs).isNotEmpty();
        assertThat(logs).anySatisfy(log -> {
            assertThat(log.get("level")).isEqualTo("INFO");
            assertThat((String) log.get("message")).contains("demo.echo");
            assertThat((String) log.get("message")).contains("hello");
        });
        assertThat(logs).allSatisfy(log -> {
            assertThat(log.get("runId")).isEqualTo(runId);
            assertThat(((Number) log.get("attempt")).intValue()).isEqualTo(1);
            assertThat(log.get("createdAt")).isNotNull();
        });

        ResponseEntity<Map<String, Object>> pagedLogs = get(
                restTemplate, "/api/v1/scheduler/runs/" + runId + "/logs?page=1&size=1", adminToken);
        assertThat(pagedLogs.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(pagedLogs)).hasSize(1);
        assertThat(total(pagedLogs)).isGreaterThanOrEqualTo(2);

        ResponseEntity<Map<String, Object>> runsResponse = get(
                restTemplate, "/api/v1/scheduler/runs?taskCode=" + code + "&page=1&size=10", adminToken);
        assertThat(runsResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(runsResponse)).extracting(item -> item.get("runId")).contains(runId);
        assertThat(((Number) runsResponse.getBody().get("page")).intValue()).isEqualTo(1);
        assertThat(((Number) runsResponse.getBody().get("size")).intValue()).isEqualTo(10);

        ResponseEntity<Map<String, Object>> succeededRuns = get(
                restTemplate, "/api/v1/scheduler/runs?taskCode=" + code + "&status=SUCCEEDED&size=10",
                adminToken);
        assertThat(succeededRuns.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(succeededRuns)).extracting(item -> item.get("runId")).contains(runId);
        assertThat(items(succeededRuns)).allSatisfy(item ->
                assertThat(item.get("status")).isEqualTo("SUCCEEDED"));

        ResponseEntity<Map<String, Object>> handlers = get(
                restTemplate, "/api/v1/scheduler/handlers", adminToken);
        assertThat(handlers.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> handlerItems = items(handlers);
        assertThat(handlerItems).extracting(item -> item.get("handlerType"))
                .contains("demo.echo", "demo.fail");
        assertThat(handlerItems).allSatisfy(item -> {
            assertThat(item.get("handlerType")).isInstanceOf(String.class);
            assertThat(item.get("description")).isInstanceOf(String.class);
        });
    }

    @Test
    void manualTriggerIdempotencyAndConcurrencyPolicy() {
        String code = unique("api-idempotency");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();
        TaskDefinitionEntity task = taskRepository.findByCode(code).orElseThrow();

        String key = "manual-key-" + UUID.randomUUID();
        ResponseEntity<Map<String, Object>> first = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger",
                Map.of("idempotencyKey", key), adminToken);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getBody()).containsEntry("idempotencyKey", key);
        String firstRunId = runId(first.getBody());
        await("first run succeeded", Duration.ofSeconds(15), () ->
                "SUCCEEDED".equals(getRun(firstRunId).get("status")));

        ResponseEntity<Map<String, Object>> duplicate = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger",
                Map.of("idempotencyKey", key), adminToken);
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicate.getBody()).containsEntry("error", "conflict");

        TaskRunEntity active = new TaskRunEntity(
                UUID.randomUUID(), task.getId(), code, TriggerType.MANUAL, TaskStatus.RUNNING,
                1, "active-" + UUID.randomUUID(), null);
        runRepository.saveAndFlush(active);
        ResponseEntity<Map<String, Object>> blocked = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger",
                Map.of("idempotencyKey", "blocked-" + UUID.randomUUID()), adminToken);
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        runRepository.delete(active);
        runRepository.flush();

        ResponseEntity<Map<String, Object>> second = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger",
                Map.of("idempotencyKey", "second-" + UUID.randomUUID()), adminToken);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        await("second run succeeded", Duration.ofSeconds(15), () ->
                "SUCCEEDED".equals(getRun(runId(second.getBody())).get("status")));

        Map<String, Object> allowUpdate = taskPayload(code, "demo.echo", farFutureCron());
        allowUpdate.remove("code");
        allowUpdate.put("concurrencyPolicy", "ALLOW");
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, allowUpdate, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        TaskRunEntity activeForAllow = new TaskRunEntity(
                UUID.randomUUID(), task.getId(), code, TriggerType.MANUAL, TaskStatus.RUNNING,
                1, "active-allow-" + UUID.randomUUID(), null);
        runRepository.saveAndFlush(activeForAllow);
        ResponseEntity<Map<String, Object>> allowed = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger",
                Map.of("idempotencyKey", "allow-" + UUID.randomUUID()), adminToken);
        assertThat(allowed.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        await("allowed run succeeded", Duration.ofSeconds(15), () ->
                "SUCCEEDED".equals(getRun(runId(allowed.getBody())).get("status")));
        runRepository.delete(activeForAllow);
        runRepository.flush();
    }

    @Test
    void cronTriggerFiresRealQuartzSchedule() {
        String code = unique("api-cron");
        Map<String, Object> payload = taskPayload(code, "demo.echo", "*/1 * * * * ?");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks", payload, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);

        long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        boolean fired = false;
        while (System.nanoTime() < deadline) {
            ResponseEntity<Map<String, Object>> response = get(
                    restTemplate, "/api/v1/scheduler/runs?taskCode=" + code + "&size=50", adminToken);
            if (response.getStatusCode() == HttpStatus.OK) {
                fired = items(response).stream().anyMatch(run ->
                        "CRON".equals(run.get("triggerType")) && "SUCCEEDED".equals(run.get("status")));
                if (fired) {
                    break;
                }
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for cron run", exception);
            }
        }
        if (!fired) {
            long taskId = ((Number) created.getBody().get("id")).longValue();
            Long taskRows = jdbcTemplate.queryForObject(
                    "select count(*) from sched_task_definition where code = ?", Long.class, code);
            Long triggerRows = jdbcTemplate.queryForObject(
                    "select count(*) from qrtz_triggers where trigger_name = ?", Long.class, code);
            Long runRows = jdbcTemplate.queryForObject(
                    "select count(*) from sched_task_run where task_code = ?", Long.class, code);
            Object scheduleState = schedulerBackend.state(code).map(Object::toString).orElse("unscheduled");
            Object taskView = get(restTemplate, "/api/v1/scheduler/tasks/" + taskId, adminToken).getBody();
            StringBuilder threads = new StringBuilder();
            Thread.getAllStackTraces().forEach((thread, stack) -> {
                if (thread.getName().contains("Scheduler") || thread.getName().contains("Quartz")) {
                    threads.append(thread.getName()).append('[').append(thread.getState()).append("]=");
                    for (StackTraceElement element : stack) {
                        threads.append(element).append(" <- ");
                    }
                    threads.append(" || ");
                }
            });
            String triggerState;
            try {
                triggerState = String.valueOf(quartzScheduler.getTriggerState(
                        TriggerKey.triggerKey(code, "commonbase-scheduler-jobs")))
                        + " started=" + quartzScheduler.isStarted()
                        + " standby=" + quartzScheduler.isInStandbyMode();
            } catch (Exception exception) {
                triggerState = "error: " + exception;
            }
            throw new AssertionError("timed out waiting for cron run; taskRows=" + taskRows
                    + " triggerRows=" + triggerRows + " runRows=" + runRows
                    + " scheduleState=" + scheduleState + " taskView=" + taskView
                    + " triggerState=" + triggerState + " threads=" + threads);
        }
        ResponseEntity<Map<String, Object>> runs = get(
                restTemplate, "/api/v1/scheduler/runs?taskCode=" + code + "&size=50", adminToken);
        Map<String, Object> cronRun = items(runs).stream()
                .filter(run -> "CRON".equals(run.get("triggerType")))
                .filter(run -> "SUCCEEDED".equals(run.get("status")))
                .findFirst()
                .orElseThrow();
        assertThat(cronRun.get("scheduledFireTime")).isNotNull();
        assertThat((String) cronRun.get("idempotencyKey")).startsWith("cron:" + code + ":");
        assertThat(((Number) cronRun.get("attempt")).intValue()).isEqualTo(1);
        long id = ((Number) created.getBody().get("id")).longValue();

        Map<String, Object> disable = taskPayload(code, "demo.echo", farFutureCron());
        disable.remove("code");
        disable.put("enabled", false);
        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, disable, adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void demoFailRetriesUntilMaxAttemptsThenFails() {
        String code = unique("api-retry");
        Map<String, Object> payload = taskPayload(code, "demo.fail", farFutureCron());
        payload.put("retryMaxAttempts", 3);
        payload.put("retryBackoffSeconds", 0);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks", payload, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();

        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger", Map.of(), adminToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String runId = runId(triggered.getBody());

        await("failed run with 3 attempts", Duration.ofSeconds(20), () ->
                "FAILED".equals(getRun(runId).get("status")));
        Map<String, Object> run = getRun(runId);
        assertThat(((Number) run.get("attempt")).intValue()).isEqualTo(3);
        assertThat((String) run.get("errorMessage")).contains("demo.fail");
        assertThat(run.get("finishedAt")).isNotNull();
        assertThat(run.get("startedAt")).isNotNull();

        ResponseEntity<Map<String, Object>> logsResponse = get(
                restTemplate, "/api/v1/scheduler/runs/" + runId + "/logs?page=1&size=100", adminToken);
        List<Map<String, Object>> logs = items(logsResponse);
        Set<Integer> loggedAttempts = new HashSet<>();
        long errorCount = 0;
        for (Map<String, Object> log : logs) {
            loggedAttempts.add(((Number) log.get("attempt")).intValue());
            if ("ERROR".equals(log.get("level"))) {
                errorCount++;
                assertThat((String) log.get("message")).contains("demo.fail");
            }
        }
        assertThat(loggedAttempts).contains(1, 2, 3);
        assertThat(errorCount).isEqualTo(3);
    }

    @Test
    void disablingTaskCancelsPendingRetry() {
        String code = unique("api-retry-cancel");
        Map<String, Object> payload = taskPayload(code, "demo.fail", farFutureCron());
        payload.put("retryMaxAttempts", 5);
        payload.put("retryBackoffSeconds", 4);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks", payload, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();

        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger", Map.of(), adminToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String runId = runId(triggered.getBody());

        await("run waiting for retry", Duration.ofSeconds(15), () -> {
            Map<String, Object> run = getRun(runId);
            return "QUEUED".equals(run.get("status"))
                    && run.get("startedAt") != null
                    && run.get("finishedAt") == null
                    && ((Number) run.get("attempt")).intValue() == 1;
        });

        Map<String, Object> disable = taskPayload(code, "demo.fail", farFutureCron());
        disable.remove("code");
        disable.put("enabled", false);
        disable.put("retryMaxAttempts", 5);
        disable.put("retryBackoffSeconds", 4);
        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, disable, adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);

        await("retry canceled", Duration.ofSeconds(15), () ->
                "CANCELED".equals(getRun(runId).get("status")));
        Map<String, Object> canceled = getRun(runId);
        assertThat(((Number) canceled.get("attempt")).intValue()).isEqualTo(1);
        assertThat((String) canceled.get("errorMessage")).containsIgnoringCase("retry canceled");
        assertThat(canceled.get("finishedAt")).isNotNull();

        try {
            Thread.sleep(400L);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        assertThat(getRun(runId).get("status")).isEqualTo("CANCELED");
        assertThat(((Number) getRun(runId).get("attempt")).intValue()).isEqualTo(1);
    }

    @Test
    void deleteIsBlockedByActiveRunsAndKeepsRunHistory() {
        String code = unique("api-delete");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();

        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger", Map.of(), adminToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String runId = runId(triggered.getBody());
        await("run succeeded", Duration.ofSeconds(15), () ->
                "SUCCEEDED".equals(getRun(runId).get("status")));

        TaskDefinitionEntity task = taskRepository.findByCode(code).orElseThrow();
        TaskRunEntity active = new TaskRunEntity(
                UUID.randomUUID(), task.getId(), code, TriggerType.MANUAL, TaskStatus.QUEUED,
                1, "active-delete-" + UUID.randomUUID(), null);
        runRepository.saveAndFlush(active);

        ResponseEntity<Map<String, Object>> blocked = restTemplate.exchange(
                "/api/v1/scheduler/tasks/" + id,
                org.springframework.http.HttpMethod.DELETE,
                new org.springframework.http.HttpEntity<>(
                        SchedulerTestSupport.authHeaders(adminToken)),
                new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {
                });
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody()).containsEntry("error", "conflict");
        assertThat(get(restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        runRepository.delete(active);
        runRepository.flush();
        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(get(restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<Map<String, Object>> history = get(
                restTemplate, "/api/v1/scheduler/runs/" + runId, adminToken);
        assertThat(history.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(history.getBody()).containsEntry("taskCode", code);
        assertThat(history.getBody()).containsEntry("status", "SUCCEEDED");
        TaskRunEntity persisted = runRepository.findByRunId(UUID.fromString(runId)).orElseThrow();
        assertThat(persisted.getTaskId()).isNull();
        ResponseEntity<Map<String, Object>> byCode = get(
                restTemplate, "/api/v1/scheduler/runs?taskCode=" + code + "&size=10", adminToken);
        assertThat(items(byCode)).extracting(item -> item.get("runId")).contains(runId);
    }

    @Test
    void auditTrailRecordsSchedulerOperations() {
        String code = unique("api-audit");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();

        assertThat(post(restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(post(restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger", Map.of(), adminToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String runId = runId(triggered.getBody());
        await("audit run succeeded", Duration.ofSeconds(15), () ->
                "SUCCEEDED".equals(getRun(runId).get("status")));

        Map<String, Object> update = taskPayload(code, "demo.echo", farFutureCron());
        update.remove("code");
        update.put("name", "Updated " + code);
        assertThat(put(restTemplate, "/api/v1/scheduler/tasks/" + id, update, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(delete(restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        for (String action : List.of(
                "SCHEDULER_TASK_CREATE",
                "SCHEDULER_TASK_UPDATE",
                "SCHEDULER_TASK_DELETE",
                "SCHEDULER_TASK_PAUSE",
                "SCHEDULER_TASK_RESUME",
                "SCHEDULER_TASK_TRIGGER")) {
            Long count = jdbcTemplate.queryForObject(
                    "select count(*) from audit_log where action = ? and resource_type = ? "
                            + "and resource_id = ? and actor = ?",
                    Long.class,
                    action,
                    "scheduler_task",
                    code,
                    SchedulerTestSupport.ADMIN_USERNAME);
            assertThat(count).as("audit rows for %s", action).isNotNull().isGreaterThanOrEqualTo(1L);
        }
        Long triggerRows = jdbcTemplate.queryForObject(
                "select count(*) from audit_log where action = 'SCHEDULER_TASK_TRIGGER' "
                        + "and resource_id = ? and detail like ?",
                Long.class, code, "%runId=" + runId + "%");
        assertThat(triggerRows).isNotNull().isEqualTo(1L);
    }

    @Test
    void paginationAndLookupErrorsAreValidated() {
        String code = unique("api-errors");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);

        assertBadRequest(get(restTemplate, "/api/v1/scheduler/tasks?page=0", adminToken));
        assertBadRequest(get(restTemplate, "/api/v1/scheduler/tasks?size=0", adminToken));
        assertBadRequest(get(restTemplate, "/api/v1/scheduler/tasks?size=201", adminToken));
        assertBadRequest(get(restTemplate, "/api/v1/scheduler/runs?page=0", adminToken));
        assertBadRequest(get(restTemplate, "/api/v1/scheduler/runs?status=NOPE", adminToken));
        assertBadRequest(get(restTemplate, "/api/v1/scheduler/runs/not-a-uuid", adminToken));

        ResponseEntity<Map<String, Object>> missingTask = get(
                restTemplate, "/api/v1/scheduler/tasks/999999999", adminToken);
        assertThat(missingTask.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missingTask.getBody()).containsEntry("error", "not_found");

        String randomRunId = UUID.randomUUID().toString();
        ResponseEntity<Map<String, Object>> missingRun = get(
                restTemplate, "/api/v1/scheduler/runs/" + randomRunId, adminToken);
        assertThat(missingRun.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        ResponseEntity<Map<String, Object>> missingLogs = get(
                restTemplate, "/api/v1/scheduler/runs/" + randomRunId + "/logs", adminToken);
        assertThat(missingLogs.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<Map<String, Object>> list = get(
                restTemplate, "/api/v1/scheduler/tasks?page=1&size=1", adminToken);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(list)).hasSizeLessThanOrEqualTo(1);
        assertThat(((Number) list.getBody().get("page")).intValue()).isEqualTo(1);
        assertThat(((Number) list.getBody().get("size")).intValue()).isEqualTo(1);
    }

    private Map<String, Object> getRun(String runId) {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate, "/api/v1/scheduler/runs/" + runId, adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private static void assertBadRequest(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).containsEntry("error", "bad_request");
        assertThat(response.getBody().get("message")).isInstanceOf(String.class);
    }
}
