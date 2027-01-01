package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Lifecycle of one scheduled run.
 */
public enum TaskStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELED;

    /**
     * @return whether a run in this status still blocks a DISALLOW-concurrency
     *         task or a task deletion
     */
    public boolean isActive() {
        return this == QUEUED || this == RUNNING;
    }

    public boolean isTerminal() {
        return !isActive();
    }
}
