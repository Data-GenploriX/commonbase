package io.github.datagenplorix.commonbase.scheduler.backend;

import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerCapabilities;
import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunCoordinator;

/**
 * Shared immediate-trigger behaviour for scheduler backends. The manual
 * trigger creates a run through the common run coordinator, so every backend
 * applies the same idempotency and concurrency rules.
 */
public abstract class AbstractSchedulerBackend implements SchedulerBackend {

    private final String name;
    private final SchedulerCapabilities capabilities;
    private final TaskRunCoordinator coordinator;

    protected AbstractSchedulerBackend(
            String name,
            SchedulerCapabilities capabilities,
            TaskRunCoordinator coordinator) {
        this.name = name;
        this.capabilities = capabilities;
        this.coordinator = coordinator;
    }

    @Override
    public final String name() {
        return name;
    }

    @Override
    public final SchedulerCapabilities capabilities() {
        return capabilities;
    }

    @Override
    public TaskRun triggerNow(TaskDefinition definition, String idempotencyKey) {
        return coordinator.triggerManual(definition.code(), idempotencyKey);
    }
}
