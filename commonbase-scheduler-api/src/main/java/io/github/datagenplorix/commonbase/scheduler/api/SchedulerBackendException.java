package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Scheduler backend failure (for example a Quartz scheduler error), wrapped so
 * that callers never need to depend on scheduler-specific exception types.
 */
public class SchedulerBackendException extends RuntimeException {

    public SchedulerBackendException(String message) {
        super(message);
    }

    public SchedulerBackendException(String message, Throwable cause) {
        super(message, cause);
    }
}
