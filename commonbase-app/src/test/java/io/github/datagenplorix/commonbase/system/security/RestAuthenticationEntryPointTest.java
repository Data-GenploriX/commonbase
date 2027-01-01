package io.github.datagenplorix.commonbase.system.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.oauth2.jwt.BadJwtException;

import tools.jackson.databind.ObjectMapper;

import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;

class RestAuthenticationEntryPointTest {

    private final AuditService auditService = mock(AuditService.class);
    private final ObjectMapper objectMapper = mock(ObjectMapper.class);
    private final RestAuthenticationEntryPoint entryPoint = new RestAuthenticationEntryPoint(
            objectMapper, auditService, new ClientIpResolver(new ClientIpProperties(List.of())));

    @Test
    void missingTokenIsAuditedOncePerRequestWithStableReason() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/audit-probe");
        request.setRemoteAddr("203.0.113.9");
        request.addHeader("X-Request-Id", "req-401-1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        entryPoint.commence(request, response, new InsufficientAuthenticationException("Full authentication is required"));
        entryPoint.commence(request, response, new InsufficientAuthenticationException("Full authentication is required"));

        assertThat(response.getStatus()).isEqualTo(401);
        verify(auditService, times(1)).recordIndependent(any(AuditEvent.class));
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditService).recordIndependent(event.capture());
        assertThat(event.getValue()).satisfies(record -> {
            assertThat(record.actor()).isEqualTo("anonymous");
            assertThat(record.action()).isEqualTo("AUTHENTICATION_FAILED");
            assertThat(record.resourceType()).isEqualTo("http");
            assertThat(record.resourceId()).isEqualTo("GET /api/v1/audit-probe");
            assertThat(record.result()).isEqualTo(AuditResult.DENIED);
            assertThat(record.requestId()).isEqualTo("req-401-1");
            assertThat(record.ip()).isEqualTo("203.0.113.9");
            assertThat(record.detail()).isEqualTo("missing_token");
        });
    }

    @Test
    void auditFailureDoesNotChange401Response() {
        doThrow(new RuntimeException("audit database unavailable"))
                .when(auditService).recordIndependent(any());
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/audit-probe");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatCode(() -> entryPoint.commence(
                request, response, new InsufficientAuthenticationException("Full authentication is required")))
                .doesNotThrowAnyException();

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        verify(auditService).recordIndependent(any(AuditEvent.class));
    }

    @Test
    void reasonCodesAreStableForMissingInvalidExpiredAndUnavailableAccounts() {
        MockHttpServletRequest withBearer = new MockHttpServletRequest("GET", "/api/v1/auth/me");
        withBearer.addHeader("Authorization", "Bearer abc.def.ghi");
        MockHttpServletRequest noAuthorization = new MockHttpServletRequest("GET", "/api/v1/auth/me");

        assertThat(RestAuthenticationEntryPoint.reasonFor(
                noAuthorization, new InsufficientAuthenticationException("Full authentication is required")))
                .isEqualTo("missing_token");
        assertThat(RestAuthenticationEntryPoint.reasonFor(
                withBearer,
                new BadCredentialsException(
                        "An error occurred while attempting to decode the Jwt",
                        new BadJwtException("Jwt expired at 2026-12-31T00:00:00Z"))))
                .isEqualTo("token_expired");
        assertThat(RestAuthenticationEntryPoint.reasonFor(
                withBearer,
                new BadCredentialsException(
                        "An error occurred while attempting to decode the Jwt",
                        new BadJwtException("Jwt signature does not match locally computed signature"))))
                .isEqualTo("token_invalid");
        assertThat(RestAuthenticationEntryPoint.reasonFor(
                withBearer,
                new BadCredentialsException(
                        "An error occurred while attempting to decode the Jwt",
                        new BadJwtException("Malformed JWT"))))
                .isEqualTo("token_invalid");
        assertThat(RestAuthenticationEntryPoint.reasonFor(withBearer, new AccountUnavailableException("alice")))
                .isEqualTo("user_unavailable");
    }
}
