package io.github.datagenplorix.commonbase.scheduler.web;

import java.util.UUID;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.service.TaskRunQueryService;
import io.github.datagenplorix.commonbase.system.security.PageResult;

@RestController
@RequestMapping("/api/v1/scheduler/runs")
public class TaskRunController {

    private final TaskRunQueryService runQueryService;

    public TaskRunController(TaskRunQueryService runQueryService) {
        this.runQueryService = runQueryService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('scheduler:task:read')")
    public PageResult<TaskRunView> list(
            @RequestParam(required = false) String taskCode,
            @RequestParam(required = false) TaskStatus status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return runQueryService.list(taskCode, status, page, size);
    }

    @GetMapping("/{runId}")
    @PreAuthorize("hasAuthority('scheduler:task:read')")
    public TaskRunView get(@PathVariable UUID runId) {
        return runQueryService.get(runId);
    }

    @GetMapping("/{runId}/logs")
    @PreAuthorize("hasAuthority('scheduler:task:read')")
    public PageResult<TaskRunLogView> logs(
            @PathVariable UUID runId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return runQueryService.logs(runId, page, size);
    }
}
