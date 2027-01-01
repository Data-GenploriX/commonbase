package io.github.datagenplorix.commonbase.system.org;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import io.github.datagenplorix.commonbase.system.policy.PolicyIntegrationTest;

@PolicyIntegrationTest
class OrganizationTreeApiIntegrationTest {

    private static final String BASE = "/api/v1/system/org-trees";

    @Autowired
    private MockMvc mockMvc;

    @Test
    void returnsUnavailableWhenNoProviderIsRegistered() throws Exception {
        mockMvc.perform(get(BASE).with(orgReader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.trees").isArray())
                .andExpect(jsonPath("$.trees", hasSize(0)));
    }

    @Test
    void requiresOrgReadAuthority() throws Exception {
        mockMvc.perform(get(BASE).with(user("someone")
                        .authorities(new SimpleGrantedAuthority("system:user:read"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get(BASE))
                .andExpect(status().isUnauthorized());
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor orgReader() {
        return user("org-reader").authorities(new SimpleGrantedAuthority("system:org:read"));
    }
}
