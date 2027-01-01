package io.github.datagenplorix.commonbase.system.policy;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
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

import io.github.datagenplorix.commonbase.system.security.ClientIpResolver;

@RestController
@RequestMapping("/api/v1/system/data-policies")
public class DataPolicyController {

    private final DataPermissionPolicyService policyService;
    private final ClientIpResolver clientIpResolver;

    public DataPolicyController(DataPermissionPolicyService policyService, ClientIpResolver clientIpResolver) {
        this.policyService = policyService;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('system:policy:read')")
    public PolicyPageResult<DataPolicyView> list(
            @RequestParam(required = false) String subjectType,
            @RequestParam(required = false) String subjectId,
            @RequestParam(required = false) String resourceType,
            @RequestParam(required = false) String resourceId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return policyService.list(page, size, subjectType, subjectId, resourceType, resourceId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('system:policy:create')")
    public DataPolicyView create(
            @Valid @RequestBody DataPolicyRequest request,
            HttpServletRequest httpRequest) {
        return policyService.create(
                request, clientIpResolver.resolve(httpRequest), httpRequest.getHeader("X-Request-Id"));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('system:policy:update')")
    public DataPolicyView update(
            @PathVariable long id,
            @Valid @RequestBody DataPolicyRequest request,
            HttpServletRequest httpRequest) {
        return policyService.update(
                id, request, clientIpResolver.resolve(httpRequest), httpRequest.getHeader("X-Request-Id"));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('system:policy:delete')")
    public void delete(@PathVariable long id, HttpServletRequest httpRequest) {
        policyService.delete(
                id, clientIpResolver.resolve(httpRequest), httpRequest.getHeader("X-Request-Id"));
    }
}
