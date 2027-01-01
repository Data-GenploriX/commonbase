package io.github.datagenplorix.commonbase.system.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;

/**
 * M2: legacy two-argument AuditContext.from callers (other modules) use the
 * resolver registered by the Spring bean, so trusted-proxy IP resolution
 * applies without touching every call site. Global registration is reset after
 * each test; tests needing a custom resolver use the three-argument overload.
 */
class AuditContextResolverTest {

    @AfterEach
    void resetResolver() {
        AuditContext.setClientIpResolver(null);
    }

    @Test
    void twoArgumentOverloadUsesRegisteredResolver() {
        AuditContext.setClientIpResolver(new ClientIpResolver(new ClientIpProperties(List.of("10.0.0.0/8"))));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/system/roles");
        request.setRemoteAddr("10.0.0.5");
        request.addHeader("X-Forwarded-For", "198.51.100.1, 203.0.113.7");
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken("alice", "not-used", List.of());

        AuditContext context = AuditContext.from(authentication, request);

        assertThat(context.actor()).isEqualTo("alice");
        assertThat(context.ip()).isEqualTo("203.0.113.7");
    }

    @Test
    void twoArgumentOverloadFallsBackToDirectPeerWithoutResolver() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/system/roles");
        request.setRemoteAddr("203.0.113.5");
        request.addHeader("X-Forwarded-For", "198.51.100.1");

        AuditContext context = AuditContext.from(null, request);

        assertThat(context.actor()).isEqualTo("anonymous");
        assertThat(context.ip()).isEqualTo("203.0.113.5");
    }
}
