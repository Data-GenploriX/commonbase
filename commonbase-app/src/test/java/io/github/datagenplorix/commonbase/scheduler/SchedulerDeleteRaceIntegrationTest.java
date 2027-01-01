package io.github.datagenplorix.commonbase.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunStore;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.scheduler.service.TaskDefinitionService;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * M1: task deletion locks the task row before checking active runs, in the
 * same lock order as manual/cron run creation. The invariant verified here is
 * that a task row can never be deleted while a run was successfully created
 * for it: either the trigger wins (delete returns 409 and the run exists) or
 * the delete wins (trigger sees no task and no run exists).
 */
@SchedulerIntegrationTest
class SchedulerDeleteRaceIntegrationTest {

    @Autowired
    private TaskDefinitionService taskDefinitionService;

    @Autowired
    private TaskRunStore runStore;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

    private final List<String> createdCodes = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (String code : createdCodes) {
            taskRepository.findByCode(code).ifPresent(taskRepository::delete);
            runRepository.deleteAll(runRepository.findByTaskCode(code));
        }
        createdCodes.clear();
    }

    @Test
    void deleteAndManualTriggerNeverLeaveARunForADeletedTask() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int iteration = 0; iteration < 8; iteration++) {
                TaskDefinitionEntity task = saveTask();
                String code = task.getCode();
                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch start = new CountDownLatch(1);

                Future<Boolean> trigger = pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        runStore.createManualRun(code, "race-" + UUID.randomUUID());
                        return true;
                    } catch (NotFoundException expected) {
                        return false;
                    }
                });
                Future<Boolean> delete = pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        taskDefinitionService.delete(task.getId(), AuditContext.system("delete-race-test"));
                        return true;
                    } catch (ConflictException expected) {
                        return false;
                    }
                });

                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                start.countDown();
                boolean runCreated = trigger.get(15, TimeUnit.SECONDS);
                boolean taskDeleted = delete.get(15, TimeUnit.SECONDS);

                boolean taskExists = taskRepository.findByCode(code).isPresent();
                boolean activeRunExists = runRepository.existsByTaskCodeAndStatusIn(
                        code, EnumSet.of(TaskStatus.QUEUED, TaskStatus.RUNNING));
                assertThat(activeRunExists)
                        .as("iteration %d: an active run must never exist for a deleted task", iteration)
                        .isEqualTo(taskExists);
                assertThat(runCreated).as("iteration %d trigger outcome", iteration).isEqualTo(taskExists);
                assertThat(taskDeleted).as("iteration %d delete outcome", iteration).isEqualTo(!taskExists);

                taskRepository.findByCode(code).ifPresent(taskRepository::delete);
                runRepository.deleteAll(runRepository.findByTaskCode(code));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private TaskDefinitionEntity saveTask() {
        String code = "delete-race-" + UUID.randomUUID().toString().substring(0, 8);
        TaskDefinitionEntity task = new TaskDefinitionEntity(
                code,
                "Delete race " + code,
                "demo.echo",
                "0 15 10 * * ?",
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
}
