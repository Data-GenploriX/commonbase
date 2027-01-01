package io.github.datagenplorix.commonbase.governance.model;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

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

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.PageResult;
import io.github.datagenplorix.commonbase.governance.wide.WideTableBuildService;
import io.github.datagenplorix.commonbase.governance.wide.WideTableBuildView;

@RestController
@RequestMapping("/api/v1/governance/models")
public class ModelController {

    private final ModelService modelService;
    private final WideTableBuildService wideTableBuildService;

    public ModelController(ModelService modelService, WideTableBuildService wideTableBuildService) {
        this.modelService = modelService;
        this.wideTableBuildService = wideTableBuildService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('governance:model:read')")
    public PageResult<ModelView> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String assetType,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return modelService.list(keyword, assetType, enabled, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('governance:model:read')")
    public ModelDetailView get(@PathVariable UUID id) {
        return modelService.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:model:create')")
    public ModelDetailView create(
            @RequestBody CreateModelRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return modelService.create(request, AuditContext.from(authentication, httpRequest));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('governance:model:update')")
    public ModelView update(
            @PathVariable UUID id,
            @RequestBody UpdateModelRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return modelService.update(id, request, AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('governance:model:delete')")
    public void delete(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        modelService.delete(id, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/fields")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:model:update')")
    public ModelFieldView createField(
            @PathVariable UUID id,
            @RequestBody ModelFieldRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return modelService.createField(id, request, AuditContext.from(authentication, httpRequest));
    }

    /**
     * Triggers a full rebuild materialization of a WIDE_TABLE asset. The actual
     * work runs as the manual task {@code gov.wide-table.<assetId>} through
     * {@code ManualTaskService}; the response is the QUEUED build record.
     */
    @PostMapping("/{id}/build")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:wide-table:build')")
    public WideTableBuildView build(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        String actor = authentication == null || authentication.getName() == null
                ? "system"
                : authentication.getName();
        return wideTableBuildService.triggerBuild(
                id, actor, AuditContext.from(authentication, httpRequest));
    }

    /** Build history of one wide table, newest first. */
    @GetMapping("/{id}/builds")
    @PreAuthorize("hasAuthority('governance:wide-table:read')")
    public PageResult<WideTableBuildView> builds(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return wideTableBuildService.listBuilds(id, page, size);
    }

    @PutMapping("/{id}/fields/{fieldId}")
    @PreAuthorize("hasAuthority('governance:model:update')")
    public ModelFieldView updateField(
            @PathVariable UUID id,
            @PathVariable UUID fieldId,
            @RequestBody ModelFieldRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return modelService.updateField(id, fieldId, request, AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/{id}/fields/{fieldId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('governance:model:update')")
    public void deleteField(
            @PathVariable UUID id,
            @PathVariable UUID fieldId,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        modelService.deleteField(id, fieldId, AuditContext.from(authentication, httpRequest));
    }
}
