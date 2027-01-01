package io.github.datagenplorix.commonbase.scheduler.execution;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogRepository;

/**
 * Default {@link io.github.datagenplorix.commonbase.scheduler.api.TaskLogger}
 * storage: appends one row to {@code sched_task_run_log}.
 */
@Service
public class TaskRunLogService {

    private static final int MAX_MESSAGE_LENGTH = 4000;

    private final TaskRunLogRepository repository;

    public TaskRunLogService(TaskRunLogRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public void append(UUID runId, int attempt, String level, String message) {
        String text = message == null ? "" : message;
        if (text.length() > MAX_MESSAGE_LENGTH) {
            text = text.substring(0, MAX_MESSAGE_LENGTH);
        }
        repository.save(new TaskRunLogEntity(
                runId,
                attempt,
                level == null ? "INFO" : level,
                text));
    }
}
