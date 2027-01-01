package io.github.datagenplorix.commonbase.app;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Verifies that method security works with Spring Security Test users that
 * have no Bearer token, which the data-policy tests rely on.
 *
 * <p>The unique Quartz scheduler name keeps this test context's Quartz
 * connection providers isolated from the main scheduler context (Quartz
 * registers providers in a JVM-wide registry keyed by scheduler name).</p>
 */
@SpringBootTest(properties = {
        "commonbase.security.jwt.issuer=commonbase-test",
        "commonbase.security.jwt.secret=test-only-commonbase-jwt-secret-0123456789abcdef",
        "commonbase.security.jwt.ttl=PT30M",
        "commonbase.security.bootstrap.username=test-admin",
        "commonbase.security.bootstrap.password=test-password",
        "commonbase.security.bootstrap.display-name=Test Administrator",
        "commonbase.security.bootstrap.roles=ADMIN",
        "spring.quartz.scheduler-name=commonbase-scheduler-method-security-test"
})
@AutoConfigureMockMvc
class MethodSecurityMockMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @WithMockUser(username = "mock-user", authorities = "system:user:read")
    void withMockUserAuthorityCanAccessProtectedEndpoint() throws Exception {
        mockMvc.perform(get("/api/v1/system/users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
    }

    @Test
    void requestPostProcessorAuthorityCanAccessProtectedEndpoint() throws Exception {
        mockMvc.perform(get("/api/v1/system/users")
                        .with(user("mock-user").authorities(new SimpleGrantedAuthority("system:user:read"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
    }

    @Test
    @WithMockUser(username = "mock-user")
    void authenticatedUserWithoutAuthorityGets403() throws Exception {
        mockMvc.perform(get("/api/v1/system/users"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));
    }

    @Test
    void anonymousGets401() throws Exception {
        mockMvc.perform(get("/api/v1/system/users"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }
}
