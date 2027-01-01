package io.github.datagenplorix.commonbase.scheduler.execution;

import java.util.UUID;

import io.github.datagenplorix.commonbase.scheduler.api.TaskLogger;

/**
 * Default {@link TaskLogger} writing each entry to {@code sched_task_run_log}.
 */
final class DefaultTaskLogger implements TaskLogger {

    private final UUID runId;
    private final int attempt;
    private final TaskRunLogService logService;

    DefaultTaskLogger(UUID runId, int attempt, TaskRunLogService logService) {
        this.runId = runId;
        this.attempt = attempt;
        this.logService = logService;
    }

    @Override
    public void debug(String message) {
        write("DEBUG", message);
    }

    @Override
    public void info(String message) {
        write("INFO", message);
    }

    @Override
    public void warn(String message) {
        write("WARN", message);
    }

    @Override
    public void error(String message) {
        write("ERROR", message);
    }

    private void write(String level, String message) {
        logService.append(runId, attempt, level, message);
    }
}
