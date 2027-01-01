package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Concurrency policy of a task definition.
 */
public enum ConcurrencyPolicy {
    /** At most one QUEUED/RUNNING run per task. */
    DISALLOW,
    /** Overlapping runs are allowed. */
    ALLOW
}
