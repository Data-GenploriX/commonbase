package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Raised by a {@link JobRuntime} when an attempt exceeds
 * {@link TaskContext#timeoutSeconds()}. The attempt is treated as failed and
 * may be retried according to the task definition.
 */
public class TaskTimeoutException extends RuntimeException {

    public TaskTimeoutException(String message) {
        super(message);
    }

    public TaskTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
