package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Handling of triggers whose fire time was missed while the scheduler was down.
 */
public enum MisfirePolicy {
    DO_NOTHING,
    FIRE_ONCE_NOW
}
