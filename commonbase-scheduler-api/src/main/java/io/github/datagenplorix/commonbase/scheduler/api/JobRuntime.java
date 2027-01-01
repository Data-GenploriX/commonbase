package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Execution layer SPI: runs one attempt of a task. The default implementation
 * executes the handler in-process.
 */
public interface JobRuntime {

    String name();

    /**
     * Executes one attempt and blocks until the handler returns, fails, times
     * out or is cancelled. Implementations must propagate handler failures.
     */
    void execute(TaskHandler handler, TaskContext context) throws Exception;
}
