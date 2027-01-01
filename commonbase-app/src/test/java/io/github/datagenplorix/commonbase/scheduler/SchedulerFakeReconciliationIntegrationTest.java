package io.github.datagenplorix.commonbase.scheduler;

import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.get;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.post;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.put;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.taskPayload;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.app.CommonbaseApplication;
import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.fake.FakeSchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.fake.FakeSchedulerBackendConfig;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.scheduler.service.SchedulerReconciliationService;

/**
 * H2 tests against the in-memory fake backend (Quartz excluded): post-commit
 * schedule failures must not surface as 500, pause/resume must handle an
 * unscheduled task, and reconciliation must repair drift and continue past a
 * single failing task.
 */
@SpringBootTest(
        classes = CommonbaseApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "commonbase.security.jwt.issuer=commonbase-test",
                "commonbase.security.jwt.secret=test-only-commonbase-jwt-secret-0123456789abcdef",
                "commonbase.security.jwt.ttl=PT30M",
                "commonbase.security.bootstrap.username=test-admin",
                "commonbase.security.bootstrap.password=test-password",
                "commonbase.security.bootstrap.display-name=Test Administrator",
                "commonbase.security.bootstrap.roles=ADMIN",
                "commonbase.scheduler.backend=fake",
                "spring.autoconfigure.exclude=org.springframework.boot.quartz.autoconfigure.QuartzAutoConfiguration"
        })
@AutoConfigureTestRestTemplate
@Import(FakeSchedulerBackendConfig.class)
class SchedulerFakeReconciliationIntegrationTest {

    private static final String CRON = "0 15 10 * * ?";
    private static final String UPDATED_CRON = "0 30 11 * * ?";

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private SchedulerBackend schedulerBackend;

    @Autowired
    private SchedulerReconciliationService reconciliationService;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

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
        fakeBackend().clearFailures();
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
    void committedTaskIsReturnedWhenPostCommitScheduleFailsAndReconcileRepairs() {
        String code = unique("fake-fail");
        fakeBackend().failSchedulesFor(code);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", CRON), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        assertThat(created.getBody().get("enabled")).isEqualTo(true);
        assertThat(schedulerBackend.state(code)).isEmpty();
        assertThat(get(restTemplate, "/api/v1/scheduler/tasks/" + idOf(created), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        fakeBackend().clearFailures();
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(code)).isPresent();
        ResponseEntity<Map<String, Object>> repaired = get(
                restTemplate, "/api/v1/scheduler/tasks/" + idOf(created), adminToken);
        assertThat(repaired.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(repaired.getBody().get("nextFireTime")).isNotNull();

        // Update path: a post-commit schedule failure still returns the
        // committed definition (200), and reconciliation applies the new cron.
        String updateCode = unique("fake-update");
        ResponseEntity<Map<String, Object>> updateCreated = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(updateCode, "demo.echo", CRON), adminToken);
        assertThat(updateCreated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(updateCode);
        long updateId = idOf(updateCreated);
        Map<String, Object> updatePayload = taskPayload(updateCode, "demo.echo", UPDATED_CRON);
        updatePayload.remove("code");
        updatePayload.put("name", "Updated " + updateCode);
        fakeBackend().failSchedulesFor(updateCode);
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/scheduler/tasks/" + updateId, updatePayload, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("cronExpression", UPDATED_CRON);
        assertThat(updated.getBody()).containsEntry("name", "Updated " + updateCode);

        fakeBackend().clearFailures();
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(updateCode)).isPresent();
        ResponseEntity<Map<String, Object>> repairedUpdate = get(
                restTemplate, "/api/v1/scheduler/tasks/" + updateId, adminToken);
        assertThat(repairedUpdate.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(repairedUpdate.getBody().get("nextFireTime")).isNotNull();
    }

    @Test
    void pauseAndResumeHandleUnscheduledTaskAndReturn409WhenSchedulingFails() {
        String code = unique("fake-pause");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", CRON), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = idOf(created);

        schedulerBackend.cancel(code);
        assertThat(schedulerBackend.state(code)).isEmpty();
        fakeBackend().failSchedulesFor(code);
        ResponseEntity<Map<String, Object>> pauseFailed = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken);
        assertThat(pauseFailed.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(pauseFailed.getBody()).containsEntry("error", "conflict");

        fakeBackend().clearFailures();
        ResponseEntity<Map<String, Object>> paused = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken);
        assertThat(paused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(paused.getBody()).containsEntry("paused", true);
        assertThat(schedulerBackend.state(code)).isPresent();

        ResponseEntity<Map<String, Object>> resumed = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resumed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resumed.getBody()).containsEntry("paused", false);

        // Resume on an unscheduled task re-schedules it; if scheduling fails it
        // is reported as 409 instead of silently doing nothing.
        schedulerBackend.cancel(code);
        fakeBackend().failSchedulesFor(code);
        ResponseEntity<Map<String, Object>> resumeFailed = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resumeFailed.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        fakeBackend().clearFailures();
        ResponseEntity<Map<String, Object>> resumedAgain = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resumedAgain.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resumedAgain.getBody()).containsEntry("paused", false);
        assertThat(resumedAgain.getBody().get("nextFireTime")).isNotNull();
        assertThat(schedulerBackend.state(code)).isPresent();
    }

    @Test
    void pausedStateSurvivesTriggerLossAndReconcileFollowsDatabase() {
        String code = unique("fake-pause-state");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", CRON), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = idOf(created);

        ResponseEntity<Map<String, Object>> paused = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), adminToken);
        assertThat(paused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(paused.getBody()).containsEntry("paused", true);
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isTrue();

        // Trigger loss: reconcile must rebuild the fake schedule already paused.
        fakeBackend().cancel(code);
        assertThat(schedulerBackend.state(code)).isEmpty();
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();
        ResponseEntity<Map<String, Object>> afterLoss = get(
                restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken);
        assertThat(afterLoss.getBody()).containsEntry("paused", true);
        assertThat(afterLoss.getBody().get("nextFireTime")).isNull();

        // Resume through the API persists active; a divergent paused trigger is
        // then resumed by reconciliation (database is the desired state).
        ResponseEntity<Map<String, Object>> resumed = post(
                restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), adminToken);
        assertThat(resumed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resumed.getBody()).containsEntry("paused", false);
        assertThat(taskRepository.findByCode(code).orElseThrow().isPaused()).isFalse();
        fakeBackend().pause(code);
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isFalse();
        ResponseEntity<Map<String, Object>> active = get(
                restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken);
        assertThat(active.getBody()).containsEntry("paused", false);
        assertThat(active.getBody().get("nextFireTime")).isNotNull();

        // Conversely a divergent active trigger while the database says paused
        // is paused again by reconciliation.
        assertThat(post(restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause",
                Map.of(), adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        fakeBackend().resume(code);
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isFalse();
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(code).orElseThrow().paused()).isTrue();
        assertThat(get(restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken).getBody())
                .containsEntry("paused", true);
    }

    @Test
    void reconcileContinuesAfterSingleTaskFailure() {
        TaskDefinitionEntity broken = saveTask("fake-broken-" + unique("r"));
        TaskDefinitionEntity healthy = saveTask("fake-healthy-" + unique("r"));
        fakeBackend().failSchedulesFor(broken.getCode());

        reconciliationService.reconcile();

        assertThat(schedulerBackend.state(broken.getCode())).isEmpty();
        assertThat(schedulerBackend.state(healthy.getCode())).isPresent();

        fakeBackend().clearFailures();
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(broken.getCode())).isPresent();
    }

    private FakeSchedulerBackend fakeBackend() {
        return (FakeSchedulerBackend) schedulerBackend;
    }

    private TaskDefinitionEntity saveTask(String code) {
        TaskDefinitionEntity task = new TaskDefinitionEntity(
                code,
                "Fake " + code,
                "demo.echo",
                CRON,
                "Asia/Shanghai",
                "{}",
                true,
                null,
                1,
                60,
                ConcurrencyPolicy.DISALLOW,
                MisfirePolicy.DO_NOTHING);
        taskRepository.saveAndFlush(task);
        createdCodes.add(code);
        return task;
    }

    private static long idOf(ResponseEntity<Map<String, Object>> response) {
        return ((Number) response.getBody().get("id")).longValue();
    }
}
