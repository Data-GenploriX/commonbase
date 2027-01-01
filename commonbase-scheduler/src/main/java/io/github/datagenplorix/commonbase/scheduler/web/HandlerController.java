package io.github.datagenplorix.commonbase.scheduler.web;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.scheduler.service.TaskDefinitionService;

@RestController
@RequestMapping("/api/v1/scheduler/handlers")
public class HandlerController {

    private final TaskDefinitionService taskService;

    public HandlerController(TaskDefinitionService taskService) {
        this.taskService = taskService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('scheduler:task:read')")
    public HandlerListResponse list() {
        return taskService.listHandlers();
    }
}
