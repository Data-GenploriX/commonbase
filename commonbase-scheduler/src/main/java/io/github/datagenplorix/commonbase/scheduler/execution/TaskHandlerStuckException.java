package io.github.datagenplorix.commonbase.scheduler.execution;

import io.github.datagenplorix.commonbase.scheduler.api.TaskTimeoutException;

/**
 * Raised when a timed-out handler does not stop within the interrupt grace
 * period. The run must fail without a retry, because the previous attempt may
 * still be executing and a retry would overlap it.
 */
public class TaskHandlerStuckException extends TaskTimeoutException {

    public TaskHandlerStuckException(String message) {
        super(message);
    }
}
