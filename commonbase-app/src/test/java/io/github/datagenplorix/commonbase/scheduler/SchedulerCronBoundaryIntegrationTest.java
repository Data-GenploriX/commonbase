package io.github.datagenplorix.commonbase.scheduler;

import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.farFutureCron;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.get;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.post;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.put;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.taskPayload;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.ScheduleState;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.scheduler.service.TaskDefinitionService;
import io.github.datagenplorix.commonbase.scheduler.web.CreateTaskRequest;
import io.github.datagenplorix.commonbase.scheduler.web.UpdateTaskRequest;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * M7 boundary: the scheduler accepts cron expressions up to 120 characters,
 * matching {@code QRTZ_CRON_TRIGGERS.CRON_EXPRESSION VARCHAR(120)} (V4). Longer
 * Quartz-valid expressions (121-128) must be rejected with 400 before the
 * definition is committed or an existing trigger is replaced, so a rejected
 * update can never leave the old trigger running with a new definition (or a
 * new definition with no trigger).
 */
@SchedulerIntegrationTest
class SchedulerCronBoundaryIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private TaskDefinitionService taskDefinitionService;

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
                    "delete from audit_log where resource_type = 'scheduler_task' and resource_id = ?", code);
        }
        createdCodes.clear();
    }

    @Test
    void createAccepts120CharacterCronAndRejects121To128() {
        String accepted = unique("cron-120");
        createdCodes.add(accepted);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(accepted, "demo.echo", cronOfLength(120)), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        TaskDefinitionEntity persisted = taskRepository.findByCode(accepted).orElseThrow();
        assertThat(persisted.getCronExpression()).hasSize(120);
        assertThat(schedulerBackend.state(accepted)).isPresent();
        assertThat(schedulerBackend.state(accepted).orElseThrow().nextFireTime()).isNotNull();

        for (int length : new int[] {121, 126, 128}) {
            String rejected = unique("cron-" + length);
            // Register for cleanup defensively even though nothing should exist.
            createdCodes.add(rejected);
            ResponseEntity<Map<String, Object>> response = post(
                    restTemplate, "/api/v1/scheduler/tasks",
                    taskPayload(rejected, "demo.echo", cronOfLength(length)), adminToken);
            assertThat(response.getStatusCode()).as("create with %d-char cron", length)
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(taskRepository.findByCode(rejected)).as("definition row for %d-char cron", length).isEmpty();
            assertThat(schedulerBackend.state(rejected)).as("trigger for %d-char cron", length).isEmpty();
        }
    }

    @Test
    void updateRejectsOverlongCronWithoutChangingDefinitionOrTrigger() {
        String code = unique("cron-update");
        long id = createTask(code, farFutureCron());
        TaskDefinitionEntity before = taskRepository.findByCode(code).orElseThrow();
        ScheduleState stateBefore = schedulerBackend.state(code).orElseThrow();
        assertThat(stateBefore.nextFireTime()).isNotNull();

        for (int length : new int[] {121, 126, 128}) {
            Map<String, Object> update = taskPayload(code, "demo.echo", cronOfLength(length));
            update.remove("code");
            update.put("name", "Must Not Apply " + length);
            update.put("params", Map.of("message", "must-not-apply-" + length));
            ResponseEntity<Map<String, Object>> rejected = put(
                    restTemplate, "/api/v1/scheduler/tasks/" + id, update, adminToken);
            assertThat(rejected.getStatusCode()).as("update with %d-char cron", length)
                    .isEqualTo(HttpStatus.BAD_REQUEST);

            TaskDefinitionEntity current = taskRepository.findByCode(code).orElseThrow();
            assertThat(current.getCronExpression()).isEqualTo(farFutureCron());
            assertThat(current.getName()).isEqualTo(before.getName());
            assertThat(current.getParams()).isEqualTo(before.getParams());
            assertThat(current.getVersion()).as("rejected update must not bump the row version").isEqualTo(before.getVersion());
            ScheduleState stateAfter = schedulerBackend.state(code).orElseThrow();
            assertThat(stateAfter.scheduled()).isTrue();
            assertThat(stateAfter.paused()).isFalse();
            assertThat(stateAfter.nextFireTime()).isEqualTo(stateBefore.nextFireTime());
            assertThat(get(restTemplate, "/api/v1/scheduler/tasks/" + id, adminToken).getBody())
                    .containsEntry("cronExpression", farFutureCron())
                    .containsEntry("name", before.getName());
        }

        // A valid 120-character update replaces the trigger normally.
        Map<String, Object> valid = taskPayload(code, "demo.echo", cronOfLength(120));
        valid.remove("code");
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id, valid, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(taskRepository.findByCode(code).orElseThrow().getCronExpression()).hasSize(120);
        assertThat(schedulerBackend.state(code)).isPresent();
        assertThat(schedulerBackend.state(code).orElseThrow().nextFireTime()).isNotNull();
    }

    @Test
    void serviceRejectsOverlongCronBeforePersistingOrScheduling() {
        String createCode = unique("cron-svc-create");
        createdCodes.add(createCode);
        CreateTaskRequest overlongCreate = new CreateTaskRequest(
                createCode, "Overlong create", "demo.echo", cronOfLength(121), "Asia/Shanghai",
                Map.of(), true, null, 1, 60, ConcurrencyPolicy.DISALLOW, MisfirePolicy.DO_NOTHING);
        assertThatThrownBy(() -> taskDefinitionService.create(overlongCreate, null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("120");
        assertThat(taskRepository.findByCode(createCode)).isEmpty();
        assertThat(schedulerBackend.state(createCode)).isEmpty();

        String updateCode = unique("cron-svc-update");
        createdCodes.add(updateCode);
        CreateTaskRequest validCreate = new CreateTaskRequest(
                updateCode, "Valid 120", "demo.echo", cronOfLength(120), "Asia/Shanghai",
                Map.of("message", "old"), true, null, 1, 60,
                ConcurrencyPolicy.DISALLOW, MisfirePolicy.DO_NOTHING);
        var created = taskDefinitionService.create(validCreate, null);
        TaskDefinitionEntity before = taskRepository.findByCode(updateCode).orElseThrow();
        ScheduleState stateBefore = schedulerBackend.state(updateCode).orElseThrow();

        UpdateTaskRequest overlongUpdate = new UpdateTaskRequest(
                "Must Not Apply", "demo.echo", cronOfLength(126), "Asia/Shanghai",
                Map.of("message", "new"), true, 30, 1, 60,
                ConcurrencyPolicy.DISALLOW, MisfirePolicy.DO_NOTHING);
        assertThatThrownBy(() -> taskDefinitionService.update(created.id(), overlongUpdate, null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("120");

        TaskDefinitionEntity after = taskRepository.findByCode(updateCode).orElseThrow();
        assertThat(after.getCronExpression()).isEqualTo(cronOfLength(120));
        assertThat(after.getName()).isEqualTo(before.getName());
        assertThat(after.getParams()).isEqualTo(before.getParams());
        assertThat(after.getTimeoutSeconds()).isNull();
        assertThat(after.getVersion()).isEqualTo(before.getVersion());
        ScheduleState stateAfter = schedulerBackend.state(updateCode).orElseThrow();
        assertThat(stateAfter.nextFireTime()).isEqualTo(stateBefore.nextFireTime());

        UpdateTaskRequest validUpdate = new UpdateTaskRequest(
                "Updated", "demo.echo", farFutureCron(), "Asia/Shanghai",
                Map.of("message", "new"), true, 30, 1, 60,
                ConcurrencyPolicy.DISALLOW, MisfirePolicy.DO_NOTHING);
        var updated = taskDefinitionService.update(created.id(), validUpdate, null);
        assertThat(updated.cronExpression()).isEqualTo(farFutureCron());
        assertThat(taskRepository.findByCode(updateCode).orElseThrow().getName()).isEqualTo("Updated");
        assertThat(schedulerBackend.state(updateCode).orElseThrow().nextFireTime()).isNotNull();
    }

    private long createTask(String code, String cron) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", cron), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        return ((Number) created.getBody().get("id")).longValue();
    }

    private static String cronOfLength(int length) {
        String cron;
        if (length == 120) {
            cron = "0 0,1,2 0 1 1 ? " + years(2026, 21);
        } else if (length == 121) {
            cron = "0 0 0 1 1 ? " + years(2026, 22);
        } else if (length == 126) {
            cron = "0 0 0 1 1 ? " + years(2026, 23);
        } else if (length == 128) {
            cron = "0,1 0 0 1 1 ? " + years(2026, 23);
        } else {
            throw new IllegalArgumentException("unsupported boundary length: " + length);
        }
        assertThat(cron).hasSize(length);
        return cron;
    }

    private static String years(int firstYear, int count) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(firstYear + i);
        }
        return builder.toString();
    }
}
