package io.github.datagenplorix.commonbase.system.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;

/**
 * Writes the uniform 401 body and records one {@code AUTHENTICATION_FAILED}
 * denied audit event per unauthenticated/failed-JWT request.
 *
 * <p>Only a stable reason code is stored in {@code detail} ({@code
 * missing_token}, {@code token_invalid}, {@code token_expired},
 * {@code user_unavailable}); tokens, Authorization headers, passwords and
 * claims are never recorded. The audit write uses an independent transaction
 * and is best-effort: any audit failure is logged and the 401 response is
 * unchanged. A per-request marker prevents duplicate rows if the entry point is
 * invoked more than once. Login failures ({@code POST /api/v1/auth/login}) are
 * audited by {@code AuthService} as {@code LOGIN} and do not pass through this
 * entry point.</p>
 */
@Component
public class RestAuthenticationEntryPoint implements AuthenticationEntryPoint {

    static final String ACTION_AUTHENTICATION_FAILED = "AUTHENTICATION_FAILED";
    static final String DETAIL_MISSING_TOKEN = "missing_token";
    static final String DETAIL_TOKEN_INVALID = "token_invalid";
    static final String DETAIL_TOKEN_EXPIRED = "token_expired";
    static final String DETAIL_USER_UNAVAILABLE = "user_unavailable";
    private static final String AUDITED_ATTRIBUTE = RestAuthenticationEntryPoint.class.getName() + ".audited";
    private static final Logger log = LoggerFactory.getLogger(RestAuthenticationEntryPoint.class);

    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final ClientIpResolver clientIpResolver;

    public RestAuthenticationEntryPoint(
            ObjectMapper objectMapper, AuditService auditService, ClientIpResolver clientIpResolver) {
        this.objectMapper = objectMapper;
        this.auditService = auditService;
        this.clientIpResolver = clientIpResolver;
    }

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException) throws IOException {
        recordAuthenticationFailure(request, authException);
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        objectMapper.writeValue(response.getOutputStream(), new ApiError("unauthorized", "Authentication is required"));
    }

    /**
     * Best-effort, independent-transaction audit. Must not change the 401
     * response or throw into the security filter chain.
     */
    private void recordAuthenticationFailure(HttpServletRequest request, AuthenticationException authException) {
        if (request == null || request.getAttribute(AUDITED_ATTRIBUTE) != null) {
            return;
        }
        request.setAttribute(AUDITED_ATTRIBUTE, Boolean.TRUE);
        try {
            AccountUnavailableException unavailable = findAccountUnavailable(authException);
            String reason = reasonFor(request, authException);
            String actor = unavailable != null && unavailable.username() != null && !unavailable.username().isBlank()
                    ? unavailable.username()
                    : "anonymous";
            String resourceId = truncate(request.getMethod() + " " + request.getRequestURI(), 256);
            auditService.recordIndependent(new AuditEvent(
                    actor,
                    ACTION_AUTHENTICATION_FAILED,
                    "http",
                    resourceId,
                    AuditResult.DENIED,
                    request.getHeader("X-Request-Id"),
                    clientIpResolver == null ? request.getRemoteAddr() : clientIpResolver.resolve(request),
                    reason));
        } catch (RuntimeException exception) {
            log.error("Failed to record authentication failure audit event", exception);
        }
    }

    /**
     * Maps a security authentication failure to a stable, non-sensitive reason
     * code. The Authorization header is only inspected for presence, never
     * recorded.
     */
    static String reasonFor(HttpServletRequest request, AuthenticationException authException) {
        if (findAccountUnavailable(authException) != null) {
            return DETAIL_USER_UNAVAILABLE;
        }
        boolean jwtFailure = false;
        boolean expired = false;
        Throwable current = authException;
        while (current != null) {
            if (current instanceof JwtValidationException validation) {
                jwtFailure = true;
                for (OAuth2Error error : validation.getErrors()) {
                    if (isExpired(error.getDescription())) {
                        expired = true;
                    }
                }
            }
            if (current instanceof JwtException) {
                jwtFailure = true;
                if (isExpired(current.getMessage())) {
                    expired = true;
                }
            }
            current = current.getCause();
        }
        if (jwtFailure) {
            return expired ? DETAIL_TOKEN_EXPIRED : DETAIL_TOKEN_INVALID;
        }
        String authorization = request == null ? null : request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || authorization.isBlank()
                || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return DETAIL_MISSING_TOKEN;
        }
        // A Bearer header was present but the failure carried no JWT exception
        // (for example an invalid Authorization scheme/token syntax).
        return DETAIL_TOKEN_INVALID;
    }

    private static boolean isExpired(String value) {
        return value != null && value.toLowerCase(Locale.ROOT).contains("expired");
    }

    private static AccountUnavailableException findAccountUnavailable(AuthenticationException authException) {
        Throwable current = authException;
        while (current != null) {
            if (current instanceof AccountUnavailableException unavailable) {
                return unavailable;
            }
            current = current.getCause();
        }
        return null;
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
