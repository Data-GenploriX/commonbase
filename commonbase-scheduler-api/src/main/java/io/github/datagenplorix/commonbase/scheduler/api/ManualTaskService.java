package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Public scheduler facade for governance and other business modules that need
 * to run a task immediately without owning Quartz or scheduler internals.
 *
 * <p>The implementation reuses one manual-only task definition per task code,
 * triggers a normal manual run through the scheduler, and returns the
 * scheduler run. It must not expose scheduler implementation types. A task
 * code that already belongs to a cron-scheduled definition is rejected with a
 * conflict: only manual-only definitions are created/reused here.</p>
 */
public interface ManualTaskService {

    /**
     * Ensures a manual-only task definition exists for {@code request.taskCode}
     * and triggers one run. The task code is stable for a governance definition
     * (for example a collection or quality rule); the actor is recorded in
     * scheduler audits. A task code already used by a cron-scheduled definition
     * is rejected with a conflict and no run is created.
     */
    TaskRun trigger(ManualTaskRequest request, String actor);
}
