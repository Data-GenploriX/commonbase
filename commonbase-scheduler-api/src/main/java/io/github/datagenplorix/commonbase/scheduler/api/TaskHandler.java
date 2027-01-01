package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Business task executed by a {@link JobRuntime}. Implementations are Spring
 * beans and are discovered by {@link #type()}.
 */
public interface TaskHandler {

    /**
     * @return unique handler type stored in {@code sched_task_definition.handler_type}
     */
    String type();

    String description();

    void execute(TaskContext context) throws Exception;
}
