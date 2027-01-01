package io.github.datagenplorix.commonbase.scheduler.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.scheduler.service.TaskDefinitionService;
import io.github.datagenplorix.commonbase.scheduler.service.TaskTriggerService;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.PageResult;

@RestController
@RequestMapping("/api/v1/scheduler/tasks")
public class TaskController {

    private final TaskDefinitionService taskService;
    private final TaskTriggerService triggerService;

    public TaskController(TaskDefinitionService taskService, TaskTriggerService triggerService) {
        this.taskService = taskService;
        this.triggerService = triggerService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('scheduler:task:read')")
    public PageResult<TaskDefinitionView> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return taskService.list(keyword, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('scheduler:task:read')")
    public TaskDefinitionView get(@PathVariable long id) {
        return taskService.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('scheduler:task:create')")
    public TaskDefinitionView create(
            @Valid @RequestBody CreateTaskRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return taskService.create(request, AuditContext.from(authentication, httpRequest));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('scheduler:task:update')")
    public TaskDefinitionView update(
            @PathVariable long id,
            @Valid @RequestBody UpdateTaskRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return taskService.update(id, request, AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('scheduler:task:delete')")
    public void delete(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        taskService.delete(id, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/pause")
    @PreAuthorize("hasAuthority('scheduler:task:pause')")
    public TaskDefinitionView pause(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return taskService.pause(id, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/resume")
    @PreAuthorize("hasAuthority('scheduler:task:resume')")
    public TaskDefinitionView resume(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return taskService.resume(id, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/trigger")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('scheduler:task:trigger')")
    public TaskRunView trigger(
            @PathVariable long id,
            @Valid @RequestBody(required = false) TriggerTaskRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return triggerService.trigger(id, request, AuditContext.from(authentication, httpRequest));
    }
}
