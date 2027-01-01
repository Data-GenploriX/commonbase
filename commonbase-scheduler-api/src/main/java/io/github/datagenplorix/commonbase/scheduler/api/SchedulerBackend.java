package io.github.datagenplorix.commonbase.scheduler.api;

import java.util.Collection;
import java.util.Optional;

/**
 * Scheduling layer SPI. Implementations must not leak scheduler-specific
 * types through this interface.
 */
public interface SchedulerBackend {

    String name();

    SchedulerCapabilities capabilities();

    /**
     * Registers or replaces the cron schedule for the definition. A disabled
     * definition is removed from the scheduler. {@link TaskDefinition#paused()}
     * is the desired pause state: the trigger is created or aligned paused
     * when it is {@code true} (even when no trigger existed before, for
     * example after trigger loss or during startup reconciliation) and resumed
     * when it is {@code false}. A manual-only definition (no cron expression)
     * is never registered: any previous trigger for the task is removed and
     * the returned state is unscheduled.
     */
    ScheduleState schedule(TaskDefinition definition);

    /**
     * Removes every trigger and job belonging to the task. No-op when the task
     * is not scheduled.
     */
    void cancel(String taskCode);

    /**
     * Pauses the trigger, keeping the job so the task can be resumed.
     */
    ScheduleState pause(String taskCode);

    /**
     * Resumes a paused trigger. No-op when the task is not scheduled.
     */
    ScheduleState resume(String taskCode);

    /**
     * Creates and starts one MANUAL run immediately. This does not require the
     * task to be scheduled (a paused task can still be triggered), but the
     * underlying task definition must be enabled.
     */
    TaskRun triggerNow(TaskDefinition definition, String idempotencyKey);

    /**
     * @return current state, or empty when the task has no schedule
     */
    Optional<ScheduleState> state(String taskCode);

    /**
     * Rebuilds/calibrates schedules from the complete set of task definitions:
     * enabled definitions are (re)scheduled, everything else is removed. Each
     * schedule is aligned to its definition's desired pause state, including
     * when the trigger was missing and is re-created by this pass.
     */
    void reconcile(Collection<TaskDefinition> definitions);

    default Optional<java.time.Instant> nextFireTime(String taskCode) {
        return state(taskCode)
                .filter(state -> state.scheduled() && !state.paused())
                .map(ScheduleState::nextFireTime);
    }
}
