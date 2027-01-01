package io.github.datagenplorix.commonbase.market.application;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Product applications and approvals (Phase 8). Permissions follow V8:
 * {@code market:request:create/read/cancel/approve/reject}. The review queue
 * ({@code GET /applications}) requires {@code market:request:approve};
 * {@code /applications/mine} returns only the current user's applications.
 * Approval/rejection bodies are optional.
 */
@RestController
@RequestMapping("/api/v1/market/applications")
public class ApplicationController {

    private final ApplicationService applicationService;

    public ApplicationController(ApplicationService applicationService) {
        this.applicationService = applicationService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('market:request:create')")
    public ApplicationView create(
            @RequestBody ApplicationRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return applicationService.create(request, AuditContext.from(authentication, httpRequest));
    }

    @GetMapping("/mine")
    @PreAuthorize("hasAuthority('market:request:read')")
    public PageResult<ApplicationView> mine(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        return applicationService.listMine(status, page, size, authentication.getName());
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('market:request:cancel')")
    public ApplicationView cancel(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return applicationService.cancel(id, AuditContext.from(authentication, httpRequest));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('market:request:approve')")
    public PageResult<ApplicationView> queue(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID productId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return applicationService.listQueue(status, productId, page, size);
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAuthority('market:request:approve')")
    public ApplicationView approve(
            @PathVariable UUID id,
            @RequestBody(required = false) ApproveApplicationRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return applicationService.approve(id, request, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAuthority('market:request:reject')")
    public ApplicationView reject(
            @PathVariable UUID id,
            @RequestBody(required = false) RejectApplicationRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return applicationService.reject(id, request, AuditContext.from(authentication, httpRequest));
    }
}
