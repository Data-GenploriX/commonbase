package io.github.datagenplorix.commonbase.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.scheduler.service.SchedulerReconciliationService;

/**
 * H2: periodic reconciliation repairs schedule drift and a single failing task
 * does not prevent the remaining tasks from being reconciled.
 */
@SchedulerIntegrationTest
class SchedulerReconciliationIntegrationTest {

    @Autowired
    private SchedulerReconciliationService reconciliationService;

    @Autowired
    private SchedulerBackend schedulerBackend;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

    @Autowired
    private TaskRunExecutor runExecutor;

    private final List<String> createdCodes = new ArrayList<>();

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
    void reconcileRepairsEnabledUnscheduledAndRemovesDisabledSchedule() {
        TaskDefinitionEntity task = saveTask("demo.echo", "0 15 10 * * ?", true);
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(task.getCode())).isPresent();

        // Simulate drift: enabled definition without a Quartz schedule.
        schedulerBackend.cancel(task.getCode());
        assertThat(schedulerBackend.state(task.getCode())).isEmpty();
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(task.getCode())).isPresent();
        assertThat(schedulerBackend.nextFireTime(task.getCode())).isPresent();

        // Simulate the opposite drift: disabled definition with a stale schedule.
        TaskDefinitionEntity current = taskRepository.findByCode(task.getCode()).orElseThrow();
        current.setEnabled(false);
        taskRepository.saveAndFlush(current);
        reconciliationService.reconcile();
        assertThat(schedulerBackend.state(task.getCode())).isEmpty();
    }

    @Test
    void singleTaskFailureDoesNotBlockRemainingTasks() {
        TaskDefinitionEntity broken = saveTask("demo.echo", "not-a-cron", true);
        TaskDefinitionEntity healthy = saveTask("demo.echo", "0 15 10 * * ?", true);

        reconciliationService.reconcile();

        assertThat(schedulerBackend.state(broken.getCode())).isEmpty();
        assertThat(schedulerBackend.state(healthy.getCode())).isPresent();
        assertThat(schedulerBackend.nextFireTime(healthy.getCode())).isPresent();
    }

    private TaskDefinitionEntity saveTask(String handlerType, String cron, boolean enabled) {
        String code = "reconcile-" + UUID.randomUUID().toString().substring(0, 8);
        TaskDefinitionEntity task = new TaskDefinitionEntity(
                code,
                "Reconcile " + code,
                handlerType,
                cron,
                "Asia/Shanghai",
                "{}",
                enabled,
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
