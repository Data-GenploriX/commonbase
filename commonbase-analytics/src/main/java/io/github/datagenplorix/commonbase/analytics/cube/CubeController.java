package io.github.datagenplorix.commonbase.analytics.cube;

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

import io.github.datagenplorix.commonbase.analytics.query.QueryPageResult;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Phase 6B cube endpoints: CRUD and aggregated query. Queries always execute
 * through the Phase 5 engine (column permissions, masking, audit); this
 * controller never evaluates data policies itself.
 */
@RestController
@RequestMapping("/api/v1/analytics/cubes")
public class CubeController {

    private final CubeService cubeService;
    private final CubeQueryService cubeQueryService;

    public CubeController(CubeService cubeService, CubeQueryService cubeQueryService) {
        this.cubeService = cubeService;
        this.cubeQueryService = cubeQueryService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('analytics:cube:read')")
    public PageResult<CubeView> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return cubeService.list(keyword, enabled, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('analytics:cube:read')")
    public CubeDetailView get(@PathVariable UUID id, Authentication authentication) {
        return cubeService.get(id, authentication.getName());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('analytics:cube:create')")
    public CubeDetailView create(
            @RequestBody CreateCubeRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return cubeService.create(
                request,
                authentication.getName(),
                AuditContext.from(authentication, httpRequest));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('analytics:cube:update')")
    public CubeDetailView update(
            @PathVariable UUID id,
            @RequestBody UpdateCubeRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return cubeService.update(
                id,
                request,
                authentication.getName(),
                AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('analytics:cube:delete')")
    public void delete(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        cubeService.delete(id, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/query")
    @PreAuthorize("hasAuthority('analytics:cube:query')")
    public QueryPageResult query(
            @PathVariable UUID id,
            @RequestBody CubeQueryRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return cubeQueryService.query(
                id, request, authentication.getName(), AuditContext.from(authentication, httpRequest));
    }
}
