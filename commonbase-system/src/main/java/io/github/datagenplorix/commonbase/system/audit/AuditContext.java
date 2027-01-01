package io.github.datagenplorix.commonbase.system.audit;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.core.Authentication;

import io.github.datagenplorix.commonbase.system.security.ClientIpResolver;

/**
 * Caller information attached to audit records. Controllers build it from the
 * authenticated principal and the current HTTP request.
 *
 * <p>{@code admin} reflects whether the caller currently holds the ADMIN role
 * (the {@code ROLE_ADMIN} authority loaded from the database for this request).
 * Services use it to enforce privilege-delegation rules in addition to method
 * security on the controllers.</p>
 */
public record AuditContext(String actor, String ip, String requestId, boolean admin) {

    private static final String ADMIN_AUTHORITY = "ROLE_ADMIN";
    private static volatile ClientIpResolver clientIpResolver;

    /**
     * Registers the resolver used by the two-argument
     * {@link #from(Authentication, HttpServletRequest)} overload. The Spring
     * {@code ClientIpResolver} bean calls this from {@code @PostConstruct}; a
     * {@code null} value restores the direct-peer fallback (useful in tests).
     */
    public static void setClientIpResolver(ClientIpResolver resolver) {
        AuditContext.clientIpResolver = resolver;
    }

    /**
     * Compatibility overload for callers outside the system module. Uses the
     * registered trusted-proxy-aware resolver when available; otherwise it
     * falls back to a request attribute set by {@code ClientIpFilter}, then to
     * the direct peer address.
     */
    public static AuditContext from(Authentication authentication, HttpServletRequest request) {
        return from(authentication, request, clientIpResolver);
    }

    public static AuditContext from(
            Authentication authentication, HttpServletRequest request, ClientIpResolver clientIpResolver) {
        String actor = "anonymous";
        if (authentication != null && authentication.getName() != null
                && !authentication.getName().isBlank()) {
            actor = authentication.getName();
        } else if (request != null && request.getUserPrincipal() != null
                && request.getUserPrincipal().getName() != null
                && !request.getUserPrincipal().getName().isBlank()) {
            actor = request.getUserPrincipal().getName();
        }
        boolean admin = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> ADMIN_AUTHORITY.equals(authority.getAuthority()));
        String ip = null;
        if (request != null) {
            Object resolved = request.getAttribute(ClientIpResolver.REQUEST_ATTRIBUTE);
            if (resolved instanceof String value && !value.isBlank()) {
                ip = value;
            } else if (clientIpResolver != null) {
                ip = clientIpResolver.resolve(request);
            } else {
                ip = request.getRemoteAddr();
            }
        }
        String requestId = request == null ? null : request.getHeader("X-Request-Id");
        return new AuditContext(actor, ip, requestId, admin);
    }

    public static AuditContext of(String actor, boolean admin) {
        return new AuditContext(actor, null, null, admin);
    }

    public static AuditContext system(String actor) {
        return new AuditContext(actor, null, null, false);
    }

    public AuditEvent success(String action, String resourceType, String resourceId, String detail) {
        return new AuditEvent(actor, action, resourceType, resourceId, AuditResult.SUCCESS, requestId, ip, detail);
    }

    public AuditEvent denied(String action, String resourceType, String resourceId, String detail) {
        return new AuditEvent(actor, action, resourceType, resourceId, AuditResult.DENIED, requestId, ip, detail);
    }

    public AuditEvent failure(String action, String resourceType, String resourceId, String detail) {
        return new AuditEvent(actor, action, resourceType, resourceId, AuditResult.FAILED, requestId, ip, detail);
    }
}
