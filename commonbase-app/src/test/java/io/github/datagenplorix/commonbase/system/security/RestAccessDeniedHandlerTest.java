package io.github.datagenplorix.commonbase.system.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import tools.jackson.databind.ObjectMapper;

import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;

class RestAccessDeniedHandlerTest {

    private final AuditService auditService = mock(AuditService.class);
    private final ObjectMapper objectMapper = mock(ObjectMapper.class);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void deniedRequestIsAuditedWithTrustedProxyClientIp() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("bob", "not-used", List.of()));
        ClientIpResolver resolver = new ClientIpResolver(new ClientIpProperties(List.of("10.0.0.0/8")));
        RestAccessDeniedHandler handler = new RestAccessDeniedHandler(objectMapper, auditService, resolver);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/system/users");
        request.setRemoteAddr("10.0.0.5");
        request.addHeader("X-Forwarded-For", "203.0.113.7");
        MockHttpServletResponse response = new MockHttpServletResponse();

        handler.handle(request, response, new AccessDeniedException("Access is denied"));

        assertThat(response.getStatus()).isEqualTo(403);
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditService).recordIndependent(event.capture());
        assertThat(event.getValue()).satisfies(record -> {
            assertThat(record.actor()).isEqualTo("bob");
            assertThat(record.action()).isEqualTo("ACCESS_DENIED");
            assertThat(record.resourceType()).isEqualTo("http");
            assertThat(record.resourceId()).isEqualTo("GET /api/v1/system/users");
            assertThat(record.result()).isEqualTo(AuditResult.DENIED);
            assertThat(record.ip()).isEqualTo("203.0.113.7");
            assertThat(record.detail()).isEqualTo("authorization_denied");
        });
    }

    @Test
    void auditFailureDoesNotTurn403Into500() {
        doThrow(new RuntimeException("audit database unavailable"))
                .when(auditService).recordIndependent(any());
        RestAccessDeniedHandler handler = new RestAccessDeniedHandler(
                objectMapper, auditService, new ClientIpResolver(new ClientIpProperties(List.of())));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/system/users");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatCode(() -> handler.handle(request, response, new AccessDeniedException("Access is denied")))
                .doesNotThrowAnyException();
        assertThat(response.getStatus()).isEqualTo(403);
        verify(auditService).recordIndependent(any());
    }
}
