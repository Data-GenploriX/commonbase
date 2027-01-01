package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Raised by a {@link JobRuntime} when execution was interrupted before the
 * handler completed, for example during application shutdown.
 */
public class TaskCancelledException extends RuntimeException {

    public TaskCancelledException(String message) {
        super(message);
    }

    public TaskCancelledException(String message, Throwable cause) {
        super(message, cause);
    }
}
