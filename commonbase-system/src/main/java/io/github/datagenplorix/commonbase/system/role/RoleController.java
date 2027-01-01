package io.github.datagenplorix.commonbase.system.role;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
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
import io.github.datagenplorix.commonbase.system.security.ListResult;

@RestController
@RequestMapping("/api/v1/system/roles")
public class RoleController {

    private final RoleService roleService;
    private final ClientIpResolver clientIpResolver;

    public RoleController(RoleService roleService, ClientIpResolver clientIpResolver) {
        this.roleService = roleService;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('system:role:read')")
    public ListResult<RoleView> list() {
        return roleService.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('system:role:create')")
    public RoleView create(
            @Valid @RequestBody CreateRoleRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return roleService.create(request, AuditContext.from(authentication, httpRequest, clientIpResolver));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('system:role:update')")
    public RoleView update(
            @PathVariable long id,
            @Valid @RequestBody UpdateRoleRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return roleService.update(id, request, AuditContext.from(authentication, httpRequest, clientIpResolver));
    }

    @PutMapping("/{id}/resources")
    @PreAuthorize("hasAuthority('system:role:assign-resource') and hasAuthority('ROLE_ADMIN')")
    public RoleView assignResources(
            @PathVariable long id,
            @Valid @RequestBody AssignResourcesRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return roleService.assignResources(
                id, request, AuditContext.from(authentication, httpRequest, clientIpResolver));
    }
}
