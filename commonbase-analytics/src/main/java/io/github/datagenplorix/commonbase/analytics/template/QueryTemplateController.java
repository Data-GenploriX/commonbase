package io.github.datagenplorix.commonbase.analytics.template;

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
 * Phase 6A query template endpoints. Templates only store query plans; they are
 * read with {@code analytics:template:read} and changed with
 * {@code analytics:template:manage}.
 */
@RestController
@RequestMapping("/api/v1/analytics/templates")
public class QueryTemplateController {

    private final QueryTemplateService templateService;

    public QueryTemplateController(QueryTemplateService templateService) {
        this.templateService = templateService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('analytics:template:read')")
    public PageResult<QueryTemplateView> list(
            @RequestParam(required = false) UUID datasetId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        return templateService.list(datasetId, keyword, page, size, authentication.getName());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('analytics:template:read')")
    public QueryTemplateView get(@PathVariable UUID id, Authentication authentication) {
        return templateService.get(id, authentication.getName());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('analytics:template:manage')")
    public QueryTemplateView create(
            @RequestBody QueryTemplateRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return templateService.create(request, AuditContext.from(authentication, httpRequest));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('analytics:template:manage')")
    public QueryTemplateView update(
            @PathVariable UUID id,
            @RequestBody QueryTemplateRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return templateService.update(id, request, AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('analytics:template:manage')")
    public void delete(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        templateService.delete(id, AuditContext.from(authentication, httpRequest));
    }
}
