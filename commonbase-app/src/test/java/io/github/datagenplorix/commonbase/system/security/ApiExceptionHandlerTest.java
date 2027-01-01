package io.github.datagenplorix.commonbase.system.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;

class ApiExceptionHandlerTest {

    private final AuditService auditService = mock(AuditService.class);
    private final ApiExceptionHandler handler =
            new ApiExceptionHandler(auditService, new ClientIpResolver(new ClientIpProperties(List.of())));

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void serviceForbiddenIsAuditedIndependentlyAndStillReturns403() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "alice", "not-used", List.of(new SimpleGrantedAuthority("system:role:update"))));
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/v1/system/roles/1");
        request.setRemoteAddr("203.0.113.9");
        request.addHeader("X-Request-Id", "req-123");

        ResponseEntity<ApiError> response = handler.handleForbidden(
                new ForbiddenException("only ADMIN can modify the ADMIN role"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).isEqualTo(
                new ApiError("forbidden", "only ADMIN can modify the ADMIN role"));
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditService).recordIndependent(event.capture());
        assertThat(event.getValue())
                .satisfies(record -> {
                    assertThat(record.actor()).isEqualTo("alice");
                    assertThat(record.action()).isEqualTo("ACCESS_DENIED");
                    assertThat(record.resourceType()).isEqualTo("http");
                    assertThat(record.resourceId()).isEqualTo("PUT /api/v1/system/roles/1");
                    assertThat(record.result()).isEqualTo(AuditResult.DENIED);
                    assertThat(record.ip()).isEqualTo("203.0.113.9");
                    assertThat(record.requestId()).isEqualTo("req-123");
                    assertThat(record.detail()).isEqualTo("authorization_denied");
                });
    }

    @Test
    void auditFailureDoesNotTurnForbiddenIntoServerError() {
        doThrow(new RuntimeException("audit database unavailable"))
                .when(auditService).recordIndependent(any());

        ResponseEntity<ApiError> response = handler.handleForbidden(
                new ForbiddenException("only ADMIN can modify the ADMIN role"),
                new MockHttpServletRequest("PUT", "/api/v1/system/roles/1"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().error()).isEqualTo("forbidden");
    }

    @Test
    void optimisticLockConflictMapsTo409() {
        ResponseEntity<ApiError> response = handler.handleOptimisticLock(
                new ObjectOptimisticLockingFailureException("SysUser", 1L));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().error()).isEqualTo("conflict");
        assertThat(response.getBody().message()).contains("concurrently");
    }

    @Test
    void tooManyRequestsMapsTo429WithRetryAfter() {
        ResponseEntity<ApiError> response = handler.handleTooManyRequests(new TooManyRequestsException(42L));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("42");
        assertThat(response.getBody().error()).isEqualTo("too_many_requests");
        assertThat(response.getBody().message()).contains("Too many failed login attempts");
    }
}
