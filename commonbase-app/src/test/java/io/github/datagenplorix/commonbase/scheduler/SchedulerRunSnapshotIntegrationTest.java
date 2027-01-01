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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunStore;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;

/**
 * M8: a run freezes its execution definition at creation; retries use the
 * snapshot, legacy rows without a snapshot fall back to the current task, a
 * corrupt snapshot fails the run closed, and queued runs belonging to a
 * replaced/deleted task are not executed.
 */
@SchedulerIntegrationTest
class SchedulerRunSnapshotIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

    @Autowired
    private TaskRunLogRepository runLogRepository;

    @Autowired
    private TaskRunStore runStore;

    @Autowired
    private TaskRunExecutor runExecutor;

    @Autowired
    private SchedulerBackend schedulerBackend;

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
    void retryExecutesSnapshottedHandlerAndPolicyAfterTaskEdit() {
        String code = unique("snap-retry");
        Map<String, Object> payload = taskPayload(code, "demo.fail", farFutureCron());
        payload.put("retryMaxAttempts", 3);
        payload.put("retryBackoffSeconds", 2);
        payload.put("params", Map.of("message", "snapshot-old"));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks", payload, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();

        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger",
                Map.of("idempotencyKey", "snap-" + UUID.randomUUID()), adminToken);
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String runId = runId(triggered.getBody());
        UUID uuid = UUID.fromString(runId);

        await("run waiting for retry", Duration.ofSeconds(15), () -> {
            Map<String, Object> run = getRun(runId);
            return "QUEUED".equals(run.get("status"))
                    && run.get("startedAt") != null
                    && run.get("finishedAt") == null
                    && ((Number) run.get("attempt")).intValue() == 1;
        });

        TaskRunEntity queued = runRepository.findByRunId(uuid).orElseThrow();
        assertThat(queued.getDefinitionSnapshot())
                .contains("\"handlerType\":\"demo.fail\"")
                .contains("snapshot-old")
                .contains("\"retryMaxAttempts\":3")
                .contains("\"retryBackoffSeconds\":2");

        // Edit the live task while attempt 1's retry is pending: a different
        // handler, params and a non-retrying policy. The existing run must keep
        // executing its snapshot.
        Map<String, Object> update = taskPayload(code, "demo.echo", farFutureCron());
        update.remove("code");
        update.put("params", Map.of("message", "snapshot-new"));
        update.put("retryMaxAttempts", 1);
        update.put("retryBackoffSeconds", 0);
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, update, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("handlerType", "demo.echo");

        await("run exhausted snapshot retries", Duration.ofSeconds(25), () ->
                "FAILED".equals(getRun(runId).get("status")));
        Map<String, Object> finished = getRun(runId);
        assertThat(((Number) finished.get("attempt")).intValue()).isEqualTo(3);
        assertThat((String) finished.get("finishedAt")).isNotNull();
        assertThat((String) finished.get("errorMessage")).contains("demo.fail");

        ResponseEntity<Map<String, Object>> logsResponse = get(
                restTemplate, "/api/v1/scheduler/runs/" + runId + "/logs?page=1&size=100", adminToken);
        List<Map<String, Object>> logs = items(logsResponse);
        Set<Integer> errorAttempts = new HashSet<>();
        long errorCount = 0;
        for (Map<String, Object> log : logs) {
            if ("ERROR".equals(log.get("level"))) {
                errorCount++;
                errorAttempts.add(((Number) log.get("attempt")).intValue());
                assertThat((String) log.get("message")).contains("demo.fail");
            }
        }
        assertThat(errorAttempts).containsExactlyInAnyOrder(1, 2, 3);
        assertThat(errorCount).isEqualTo(3);

        // The snapshot itself is immutable and still carries the original
        // handler/params even after the task was edited.
        TaskRunEntity finalRun = runRepository.findByRunId(uuid).orElseThrow();
        assertThat(finalRun.getDefinitionSnapshot())
                .contains("\"handlerType\":\"demo.fail\"")
                .contains("snapshot-old")
                .doesNotContain("demo.echo")
                .doesNotContain("snapshot-new");
    }

    @Test
    void retryDecisionAndBackoffUseSnapshotNotLiveTask() {
        String code = unique("snap-store");
        TaskDefinitionEntity task = saveTask(code, "demo.fail", 3, 5, "{\"message\":\"old\"}");

        TaskRun run = runStore.createManualRun(code, "snap-store-" + UUID.randomUUID());
        TaskDefinitionEntity live = taskRepository.findByCode(code).orElseThrow();
        live.setHandlerType("demo.echo");
        live.setParams("{\"message\":\"new\"}");
        live.setRetryMaxAttempts(1);
        live.setRetryBackoffSeconds(0);
        taskRepository.saveAndFlush(live);

        TaskRunStore.AttemptStart first = runStore.beginAttempt(run.runId(), false);
        assertThat(first).isNotNull();
        assertThat(first.run().attempt()).isEqualTo(1);
        assertThat(first.task().handlerType()).isEqualTo("demo.fail");
        assertThat(first.task().params()).containsEntry("message", "old");
        assertThat(first.task().retryMaxAttempts()).isEqualTo(3);
        assertThat(first.task().retryBackoffSeconds()).isEqualTo(5);

        TaskRunStore.FailureResult failed1 = runStore.finishFailure(run.runId(), 1, "boom");
        assertThat(failed1.retryPending()).isTrue();
        assertThat(failed1.retryBackoffSeconds()).isEqualTo(5);
        TaskRunEntity afterFirst = runRepository.findByRunId(run.runId()).orElseThrow();
        assertThat(afterFirst.getStatus()).isEqualTo(TaskStatus.QUEUED);
        assertThat(afterFirst.getAttempt()).isEqualTo(1);

        TaskRunStore.AttemptStart second = runStore.beginAttempt(run.runId(), true);
        assertThat(second).isNotNull();
        assertThat(second.run().attempt()).isEqualTo(2);
        assertThat(second.task().handlerType()).isEqualTo("demo.fail");
        assertThat(second.task().params()).containsEntry("message", "old");

        TaskRunStore.FailureResult failed2 = runStore.finishFailure(run.runId(), 2, "boom");
        assertThat(failed2.retryPending()).isTrue();
        assertThat(failed2.retryBackoffSeconds()).isEqualTo(5);

        TaskRunStore.AttemptStart third = runStore.beginAttempt(run.runId(), true);
        assertThat(third).isNotNull();
        assertThat(third.run().attempt()).isEqualTo(3);

        TaskRunStore.FailureResult failed3 = runStore.finishFailure(run.runId(), 3, "boom");
        assertThat(failed3.retryPending()).isFalse();
        TaskRunEntity finalRun = runRepository.findByRunId(run.runId()).orElseThrow();
        assertThat(finalRun.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(finalRun.getAttempt()).isEqualTo(3);
    }

    @Test
    void legacyRunWithoutSnapshotFallsBackToCurrentDefinition() {
        String code = unique("snap-legacy");
        TaskDefinitionEntity task = saveTask(code, "demo.echo", 3, 0, "{\"message\":\"current\"}");

        TaskRunEntity legacy = new TaskRunEntity(
                UUID.randomUUID(), task.getId(), code, TriggerType.MANUAL, TaskStatus.QUEUED,
                1, "snap-legacy-" + UUID.randomUUID(), null);
        legacy.setStartedAt(Instant.now().minusSeconds(5));
        assertThat(legacy.getDefinitionSnapshot()).isNull();
        runRepository.saveAndFlush(legacy);

        TaskRunStore.AttemptStart start = runStore.beginAttempt(legacy.getRunId(), true);
        assertThat(start).isNotNull();
        assertThat(start.run().attempt()).isEqualTo(2);
        assertThat(start.task().handlerType()).isEqualTo("demo.echo");
        assertThat(start.task().params()).containsEntry("message", "current");

        runStore.finishSuccess(legacy.getRunId(), 2);
        TaskRunEntity finished = runRepository.findByRunId(legacy.getRunId()).orElseThrow();
        assertThat(finished.getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(finished.getAttempt()).isEqualTo(2);
        assertThat(finished.getDefinitionSnapshot()).isNull();
    }

    @Test
    void corruptSnapshotFailsClosedWithoutRetry() {
        String code = unique("snap-corrupt");
        TaskDefinitionEntity task = saveTask(code, "demo.echo", 5, 0, "{}");

        TaskRunEntity run = new TaskRunEntity(
                UUID.randomUUID(), task.getId(), code, TriggerType.MANUAL, TaskStatus.QUEUED,
                1, "snap-corrupt-" + UUID.randomUUID(), null);
        run.setDefinitionSnapshot("{not-json");
        runRepository.saveAndFlush(run);

        TaskRunStore.AttemptStart start = runStore.beginAttempt(run.getRunId(), false);
        assertThat(start).isNull();
        TaskRunEntity failed = runRepository.findByRunId(run.getRunId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(failed.getAttempt()).isEqualTo(1);
        assertThat(failed.getFinishedAt()).isNotNull();
        assertThat(failed.getErrorMessage()).contains("snapshot");
        assertThat(runLogRepository.findByRunIdOrderByIdAsc(run.getRunId()))
                .anySatisfy(log -> {
                    assertThat(log.getLevel()).isEqualTo("ERROR");
                    assertThat(log.getMessage()).contains("snapshot");
                });
    }

    @Test
    void runWhoseTaskWasDeletedAndRecreatedIsCanceledInsteadOfExecuting() {
        String code = unique("snap-identity");
        TaskDefinitionEntity original = saveTask(code, "demo.echo", 1, 0, "{}");
        String otherCode = unique("snap-identity-other");
        TaskDefinitionEntity other = saveTask(otherCode, "demo.echo", 1, 0, "{}");

        // The run's code matches the original task, but its task_id belongs to
        // another task (the equivalent of the original being deleted and the
        // same code re-created with a new id).
        TaskRunEntity stale = new TaskRunEntity(
                UUID.randomUUID(), other.getId(), code, TriggerType.MANUAL, TaskStatus.QUEUED,
                1, "snap-identity-" + UUID.randomUUID(), null);
        stale.setStartedAt(Instant.now().minusSeconds(5));
        runRepository.saveAndFlush(stale);
        assertThat(original.getId()).isNotEqualTo(other.getId());

        TaskRunStore.AttemptStart start = runStore.beginAttempt(stale.getRunId(), false);
        assertThat(start).isNull();
        TaskRunEntity canceled = runRepository.findByRunId(stale.getRunId()).orElseThrow();
        assertThat(canceled.getStatus()).isEqualTo(TaskStatus.CANCELED);
        assertThat(canceled.getAttempt()).isEqualTo(1);
        assertThat(canceled.getErrorMessage()).contains("disabled or deleted");
    }

    @Test
    void cancelPendingRetriesCancelsQueuedRunsNotPresentInMemory() {
        String initialCode = unique("snap-cancel-initial");
        TaskDefinitionEntity initialTask = saveTask(initialCode, "demo.echo", 3, 0, "{}");
        TaskRun initialRun = runStore.createManualRun(initialCode, "snap-cancel-" + UUID.randomUUID());
        TaskDefinitionEntity disabled = taskRepository.findByCode(initialCode).orElseThrow();
        disabled.setEnabled(false);
        taskRepository.saveAndFlush(disabled);

        // No executor submitted this run, so it cannot be in the in-memory
        // pending-retry map; cancellation must still reach the database. The
        // same database cancellation covers a backoff=0 retry (dispatched
        // without ever entering that map) and a retry whose pending entry has
        // not been registered yet: the row is canceled wherever it is QUEUED.
        runExecutor.cancelPendingRetries(initialCode);
        TaskRunEntity canceledInitial = runRepository.findByRunId(initialRun.runId()).orElseThrow();
        assertThat(canceledInitial.getStatus()).isEqualTo(TaskStatus.CANCELED);
        assertThat(canceledInitial.getAttempt()).isEqualTo(1);
        assertThat(canceledInitial.getFinishedAt()).isNotNull();
        assertThat(canceledInitial.getErrorMessage()).contains("run canceled");

        // A QUEUED run that already started attempt 1 was waiting for a retry
        // (possibly a backoff=0 retry that bypasses the pending map); it keeps
        // the retry-canceled reason.
        String retryCode = unique("snap-cancel-retry");
        TaskDefinitionEntity retryTask = saveTask(retryCode, "demo.echo", 3, 0, "{}");
        TaskRunEntity retryPending = new TaskRunEntity(
                UUID.randomUUID(), retryTask.getId(), retryCode, TriggerType.MANUAL,
                TaskStatus.QUEUED, 1, "snap-cancel-retry-" + UUID.randomUUID(), null);
        retryPending.setStartedAt(Instant.now().minusSeconds(5));
        runRepository.saveAndFlush(retryPending);

        runExecutor.cancelPendingRetries(retryCode);
        TaskRunEntity canceledRetry = runRepository.findByRunId(retryPending.getRunId()).orElseThrow();
        assertThat(canceledRetry.getStatus()).isEqualTo(TaskStatus.CANCELED);
        assertThat(canceledRetry.getFinishedAt()).isNotNull();
        assertThat(canceledRetry.getErrorMessage()).contains("retry canceled");
        assertThat(initialTask.getId()).isNotNull();
    }

    private TaskDefinitionEntity saveTask(
            String code, String handlerType, int retryMaxAttempts, int retryBackoffSeconds, String params) {
        TaskDefinitionEntity task = new TaskDefinitionEntity(
                code,
                "Snapshot " + code,
                handlerType,
                farFutureCron(),
                "Asia/Shanghai",
                params,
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

    private Map<String, Object> getRun(String runId) {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate, "/api/v1/scheduler/runs/" + runId, adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }
}
