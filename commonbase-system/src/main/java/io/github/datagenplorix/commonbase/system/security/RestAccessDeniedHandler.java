package io.github.datagenplorix.commonbase.system.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;

@Component
public class RestAccessDeniedHandler implements AccessDeniedHandler {

    private static final Logger log = LoggerFactory.getLogger(RestAccessDeniedHandler.class);

    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final ClientIpResolver clientIpResolver;

    public RestAccessDeniedHandler(
            ObjectMapper objectMapper, AuditService auditService, ClientIpResolver clientIpResolver) {
        this.objectMapper = objectMapper;
        this.auditService = auditService;
        this.clientIpResolver = clientIpResolver;
    }

    @Override
    public void handle(
            HttpServletRequest request,
            HttpServletResponse response,
            AccessDeniedException accessDeniedException) throws IOException {
        recordAccessDenied(request);
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getOutputStream(), new ApiError("forbidden", "Access is denied"));
    }

    /**
     * Records the denial in an independent transaction. Auditing is
     * best-effort here: a failure is logged and must never replace the 403
     * response with a 500.
     */
    private void recordAccessDenied(HttpServletRequest request) {
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            AuditContext context = AuditContext.from(authentication, request, clientIpResolver);
            String resourceId = request.getMethod() + " " + request.getRequestURI();
            auditService.recordIndependent(
                    context.denied("ACCESS_DENIED", "http", truncate(resourceId, 256), "authorization_denied"));
        } catch (RuntimeException exception) {
            log.error("Failed to record access denied audit event", exception);
        }
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
