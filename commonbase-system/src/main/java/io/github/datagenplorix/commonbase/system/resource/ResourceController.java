package io.github.datagenplorix.commonbase.system.resource;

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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.ClientIpResolver;

@RestController
@RequestMapping("/api/v1/system/resources")
public class ResourceController {

    private final ResourceService resourceService;
    private final ClientIpResolver clientIpResolver;

    public ResourceController(ResourceService resourceService, ClientIpResolver clientIpResolver) {
        this.resourceService = resourceService;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping("/tree")
    @PreAuthorize("hasAuthority('system:resource:read')")
    public ResourceTreeResponse tree() {
        return new ResourceTreeResponse(resourceService.tree());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('system:resource:create')")
    public ResourceView create(
            @Valid @RequestBody ResourceRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return resourceService.create(request, AuditContext.from(authentication, httpRequest, clientIpResolver));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('system:resource:update')")
    public ResourceView update(
            @PathVariable long id,
            @Valid @RequestBody ResourceRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return resourceService.update(id, request, AuditContext.from(authentication, httpRequest, clientIpResolver));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('system:resource:delete')")
    public void delete(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        resourceService.delete(id, AuditContext.from(authentication, httpRequest, clientIpResolver));
    }
}
