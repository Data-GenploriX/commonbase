package io.github.datagenplorix.commonbase.system.user;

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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.ClientIpResolver;
import io.github.datagenplorix.commonbase.system.security.PageResult;

@RestController
@RequestMapping("/api/v1/system/users")
public class UserController {

    private final UserService userService;
    private final ClientIpResolver clientIpResolver;

    public UserController(UserService userService, ClientIpResolver clientIpResolver) {
        this.userService = userService;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('system:user:read')")
    public PageResult<UserView> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return userService.list(keyword, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('system:user:create')")
    public UserView create(
            @Valid @RequestBody CreateUserRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return userService.create(request, AuditContext.from(authentication, httpRequest, clientIpResolver));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('system:user:update')")
    public UserView update(
            @PathVariable long id,
            @Valid @RequestBody UpdateUserRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return userService.update(id, request, AuditContext.from(authentication, httpRequest, clientIpResolver));
    }

    @PutMapping("/{id}/roles")
    @PreAuthorize("hasAuthority('system:user:assign-role') and hasAuthority('ROLE_ADMIN')")
    public UserView assignRoles(
            @PathVariable long id,
            @Valid @RequestBody AssignRolesRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return userService.assignRoles(id, request, AuditContext.from(authentication, httpRequest, clientIpResolver));
    }

    @PostMapping("/{id}/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('system:user:reset-password')")
    public void resetPassword(
            @PathVariable long id,
            @Valid @RequestBody ResetPasswordRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        userService.resetPassword(id, request, AuditContext.from(authentication, httpRequest, clientIpResolver));
    }
}
