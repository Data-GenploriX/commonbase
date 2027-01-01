package io.github.datagenplorix.commonbase.scheduler;

import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.farFutureCron;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.get;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.idOf;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.post;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.put;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.resourceId;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.taskPayload;
import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;

/**
 * Authentication/authorization checks for the scheduler REST API.
 */
@SchedulerIntegrationTest
class SchedulerPermissionsIntegrationTest {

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

    private final List<String> createdCodes = new ArrayList<>();
    private final List<Long> createdRoleIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<String> createdUsernames = new ArrayList<>();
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
        for (String username : createdUsernames) {
            jdbcTemplate.update("delete from audit_log where actor = ?", username);
        }
        for (Long userId : createdUserIds) {
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'user' and resource_id = ?",
                    String.valueOf(userId));
            jdbcTemplate.update("delete from sys_user where id = ?", userId);
        }
        for (Long roleId : createdRoleIds) {
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'role' and resource_id = ?",
                    String.valueOf(roleId));
            jdbcTemplate.update("delete from sys_role where id = ?", roleId);
        }
        createdUsernames.clear();
        createdUserIds.clear();
        createdRoleIds.clear();
    }

    @Test
    void unauthenticatedRequestsReturn401() {
        for (String url : List.of(
                "/api/v1/scheduler/tasks",
                "/api/v1/scheduler/tasks?page=1&size=10",
                "/api/v1/scheduler/runs",
                "/api/v1/scheduler/handlers")) {
            ResponseEntity<Map<String, Object>> response = get(restTemplate, url, null);
            assertThat(response.getStatusCode()).as("unauthenticated GET %s", url)
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(response.getBody()).containsEntry("error", "unauthorized");
        }
        ResponseEntity<Map<String, Object>> postResponse = post(
                restTemplate, "/api/v1/scheduler/tasks", Map.of("code", "no-auth"), null);
        assertThat(postResponse.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(postResponse.getBody()).containsEntry("error", "unauthorized");
    }

    @Test
    void readOnlyRoleCanReadButCannotMutateScheduler() {
        long readResourceId = resourceId(restTemplate, adminToken, "scheduler:task:read");
        long roleId = createRole("SCHED_READ", List.of(readResourceId));
        String username = unique("sched-reader");
        String password = "reader-pass-123";
        createUser(username, password, List.of(roleId));
        String readerToken = loginAndGetToken(restTemplate, username, password);

        String code = unique("perm-task");
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(code, "demo.echo", farFutureCron()), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdCodes.add(code);
        long id = ((Number) created.getBody().get("id")).longValue();

        assertThat(get(restTemplate, "/api/v1/scheduler/tasks", readerToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/scheduler/tasks/" + id, readerToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/scheduler/runs", readerToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/scheduler/handlers", readerToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        ResponseEntity<Map<String, Object>> createAttempt = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(unique("perm-denied"), "demo.echo", farFutureCron()), readerToken);
        assertThat(createAttempt.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<Map<String, Object>> updateAttempt = put(
                restTemplate, "/api/v1/scheduler/tasks/" + id,
                taskPayload(code, "demo.echo", farFutureCron()), readerToken);
        assertThat(updateAttempt.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        assertThat(SchedulerTestSupport.delete(
                restTemplate, "/api/v1/scheduler/tasks/" + id, readerToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(restTemplate, "/api/v1/scheduler/tasks/" + id + "/pause", Map.of(), readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(restTemplate, "/api/v1/scheduler/tasks/" + id + "/resume", Map.of(), readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(restTemplate, "/api/v1/scheduler/tasks/" + id + "/trigger", Map.of(), readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void userWithoutSchedulerPermissionsGets403() {
        long roleId = createRole("SCHED_NONE", List.of());
        String username = unique("sched-noperm");
        String password = "noperm-pass-123";
        createUser(username, password, List.of(roleId));
        String token = loginAndGetToken(restTemplate, username, password);

        for (String url : List.of(
                "/api/v1/scheduler/tasks",
                "/api/v1/scheduler/runs",
                "/api/v1/scheduler/handlers")) {
            ResponseEntity<Map<String, Object>> response = get(restTemplate, url, token);
            assertThat(response.getStatusCode()).as("GET %s without permission", url)
                    .isEqualTo(HttpStatus.FORBIDDEN);
        }
        ResponseEntity<Map<String, Object>> createAttempt = post(
                restTemplate, "/api/v1/scheduler/tasks",
                taskPayload(unique("perm-denied"), "demo.echo", farFutureCron()), token);
        assertThat(createAttempt.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private long createRole(String prefix, List<Long> resourceIds) {
        String roleCode = unique(prefix).replace('-', '_').toUpperCase(Locale.ROOT);
        ResponseEntity<Map<String, Object>> roleResponse = post(
                restTemplate,
                "/api/v1/system/roles",
                Map.of("code", roleCode, "name", "Scheduler " + roleCode, "enabled", true),
                adminToken);
        assertThat(roleResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long roleId = idOf(roleResponse);
        createdRoleIds.add(roleId);
        if (!resourceIds.isEmpty()) {
            ResponseEntity<Map<String, Object>> assigned = put(
                    restTemplate,
                    "/api/v1/system/roles/" + roleId + "/resources",
                    Map.of("resourceIds", resourceIds),
                    adminToken);
            assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        return roleId;
    }

    private void createUser(String username, String password, List<Long> roleIds) {
        ResponseEntity<Map<String, Object>> userResponse = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of(
                        "username", username,
                        "password", password,
                        "displayName", "Scheduler Test User",
                        "enabled", true,
                        "roleIds", roleIds),
                adminToken);
        assertThat(userResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdUserIds.add(idOf(userResponse));
        createdUsernames.add(username);
    }
}
