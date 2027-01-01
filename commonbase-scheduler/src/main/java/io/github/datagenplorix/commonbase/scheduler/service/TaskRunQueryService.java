package io.github.datagenplorix.commonbase.scheduler.service;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.mapper.TaskModelMapper;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunLogRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.scheduler.web.TaskRunLogView;
import io.github.datagenplorix.commonbase.scheduler.web.TaskRunView;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Read-only queries for runs and run logs.
 */
@Service
public class TaskRunQueryService {

    private final TaskRunRepository runRepository;
    private final TaskRunLogRepository logRepository;
    private final TaskModelMapper mapper;

    public TaskRunQueryService(
            TaskRunRepository runRepository,
            TaskRunLogRepository logRepository,
            TaskModelMapper mapper) {
        this.runRepository = runRepository;
        this.logRepository = logRepository;
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public PageResult<TaskRunView> list(String taskCode, TaskStatus status, int page, int size) {
        PageResult.requireValidPage(page, size);
        String code = taskCode == null ? null : taskCode.trim();
        boolean hasCode = code != null && !code.isEmpty();
        Pageable pageable = PageRequest.of(page - 1, size,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        Page<TaskRunEntity> result;
        if (hasCode && status != null) {
            result = runRepository.findByTaskCodeAndStatus(code, status, pageable);
        } else if (hasCode) {
            result = runRepository.findByTaskCode(code, pageable);
        } else if (status != null) {
            result = runRepository.findByStatus(status, pageable);
        } else {
            result = runRepository.findAll(pageable);
        }
        List<TaskRunView> items = result.getContent().stream()
                .map(entity -> TaskRunView.from(mapper.toRun(entity)))
                .toList();
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    @Transactional(readOnly = true)
    public TaskRunView get(UUID runId) {
        return TaskRunView.from(mapper.toRun(findRun(runId)));
    }

    @Transactional(readOnly = true)
    public PageResult<TaskRunLogView> logs(UUID runId, int page, int size) {
        PageResult.requireValidPage(page, size);
        findRun(runId);
        Page<TaskRunLogEntity> result = logRepository.findByRunIdOrderByIdAsc(
                runId, PageRequest.of(page - 1, size));
        List<TaskRunLogView> items = result.getContent().stream()
                .map(entity -> new TaskRunLogView(
                        entity.getId(),
                        entity.getRunId().toString(),
                        entity.getAttempt(),
                        entity.getLevel(),
                        entity.getMessage(),
                        entity.getCreatedAt()))
                .toList();
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    private TaskRunEntity findRun(UUID runId) {
        return runRepository.findByRunId(runId)
                .orElseThrow(() -> new NotFoundException("run not found: " + runId));
    }
}
