package io.github.datagenplorix.commonbase.analytics.dashboard;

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
 * Phase 6B dashboard endpoints: CRUD only. Dashboards have no query endpoint;
 * the front end previews each widget through the cube query API.
 */
@RestController
@RequestMapping("/api/v1/analytics/dashboards")
public class DashboardController {

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('analytics:dashboard:read')")
    public PageResult<DashboardView> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return dashboardService.list(keyword, enabled, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('analytics:dashboard:read')")
    public DashboardDetailView get(@PathVariable UUID id) {
        return dashboardService.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('analytics:dashboard:create')")
    public DashboardDetailView create(
            @RequestBody CreateDashboardRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return dashboardService.create(request, AuditContext.from(authentication, httpRequest));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('analytics:dashboard:update')")
    public DashboardDetailView update(
            @PathVariable UUID id,
            @RequestBody UpdateDashboardRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return dashboardService.update(id, request, AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('analytics:dashboard:delete')")
    public void delete(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        dashboardService.delete(id, AuditContext.from(authentication, httpRequest));
    }
}
