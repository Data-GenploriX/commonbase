package io.github.datagenplorix.commonbase.governance.collection;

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

/**
 * Collection definitions, immediate runs and run history (Phase 7B).
 * Permissions follow V7: {@code governance:collection:read/create/update/delete/run}.
 */
@RestController
@RequestMapping("/api/v1/governance/collections")
public class CollectionController {

    private final CollectionService collectionService;
    private final CollectionRunService runService;

    public CollectionController(
            CollectionService collectionService, CollectionRunService runService) {
        this.collectionService = collectionService;
        this.runService = runService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('governance:collection:read')")
    public PageResult<CollectionView> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return collectionService.list(keyword, enabled, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('governance:collection:read')")
    public CollectionView get(@PathVariable UUID id) {
        return collectionService.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:collection:create')")
    public CollectionView create(
            @RequestBody CollectionRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return collectionService.create(request, AuditContext.from(authentication, httpRequest));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('governance:collection:update')")
    public CollectionView update(
            @PathVariable UUID id,
            @RequestBody CollectionRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return collectionService.update(id, request, AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('governance:collection:delete')")
    public void delete(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        collectionService.delete(id, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/run")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:collection:run')")
    public CollectionRunView run(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return runService.trigger(id, AuditContext.from(authentication, httpRequest));
    }

    @GetMapping("/{id}/runs")
    @PreAuthorize("hasAuthority('governance:collection:read')")
    public PageResult<CollectionRunView> listRuns(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return runService.listRuns(id, page, size);
    }
}
