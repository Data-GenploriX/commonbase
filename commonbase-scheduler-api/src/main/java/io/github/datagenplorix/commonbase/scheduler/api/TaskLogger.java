package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Per-run logger injected through {@link TaskContext}. The default runtime
 * stores entries in {@code sched_task_run_log}; adapters may forward elsewhere.
 */
public interface TaskLogger {

    void debug(String message);

    void info(String message);

    void warn(String message);

    void error(String message);
}
