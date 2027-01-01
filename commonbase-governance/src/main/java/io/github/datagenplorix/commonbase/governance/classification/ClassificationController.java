package io.github.datagenplorix.commonbase.governance.classification;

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

/**
 * Classification catalog and assignment endpoints (Phase 4A).
 */
@RestController
@RequestMapping("/api/v1/governance")
public class ClassificationController {

    private final ClassificationService classificationService;

    public ClassificationController(ClassificationService classificationService) {
        this.classificationService = classificationService;
    }

    @GetMapping("/classifications")
    @PreAuthorize("hasAuthority('governance:classification:read')")
    public ClassificationListResponse list(
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) Boolean enabled) {
        return classificationService.list(kind, enabled);
    }

    @PostMapping("/classifications")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:classification:manage')")
    public ClassificationView create(
            @RequestBody ClassificationRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return classificationService.create(request, AuditContext.from(authentication, httpRequest));
    }

    @PutMapping("/classifications/{id}")
    @PreAuthorize("hasAuthority('governance:classification:manage')")
    public ClassificationView update(
            @PathVariable long id,
            @RequestBody ClassificationRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return classificationService.update(id, request, AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/classifications/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('governance:classification:manage')")
    public void delete(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        classificationService.delete(id, AuditContext.from(authentication, httpRequest));
    }

    @GetMapping("/classification-assignments")
    @PreAuthorize("hasAuthority('governance:classification:read')")
    public ClassificationListResponse getAssignments(
            @RequestParam String targetType,
            @RequestParam String targetId) {
        return classificationService.getAssignments(targetType, targetId);
    }

    @PutMapping("/classification-assignments")
    @PreAuthorize("hasAuthority('governance:classification:manage')")
    public ClassificationListResponse assign(
            @RequestBody AssignClassificationsRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return classificationService.assign(request, AuditContext.from(authentication, httpRequest));
    }
}
