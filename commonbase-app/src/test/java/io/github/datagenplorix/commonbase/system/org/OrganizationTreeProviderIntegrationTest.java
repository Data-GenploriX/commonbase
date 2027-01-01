package io.github.datagenplorix.commonbase.system.org;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import io.github.datagenplorix.commonbase.system.policy.PolicyIntegrationTest;

@PolicyIntegrationTest
@Import(OrganizationTreeProviderIntegrationTest.FakeProviderConfig.class)
class OrganizationTreeProviderIntegrationTest {

    private static final String BASE = "/api/v1/system/org-trees";

    @TestConfiguration(proxyBeanMethods = false)
    static class FakeProviderConfig {

        @Bean
        OrganizationTreeProvider fakeOrganizationTreeProvider() {
            return new FakeOrganizationTreeProvider();
        }
    }

    static class FakeOrganizationTreeProvider implements OrganizationTreeProvider {

        @Override
        public List<OrganizationTree> listTrees() {
            return List.of(
                    new OrganizationTree("org-a", "Administrative Tree", "Administrative organization tree"),
                    new OrganizationTree("org-b", "Business Tree", "Business organization tree"));
        }

        @Override
        public List<OrganizationNode> getNodes(String treeKey) {
            return List.of(new OrganizationNode("root", null, "Root", "ROOT", 0));
        }

        @Override
        public Set<OrganizationNodeRef> resolveUserNodes(String username) {
            return Set.of(new OrganizationNodeRef("org-a", "root"));
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    void listsTreesFromRegisteredProviders() throws Exception {
        mockMvc.perform(get(BASE)
                        .with(user("org-reader").authorities(new SimpleGrantedAuthority("system:org:read"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.trees", hasSize(2)))
                .andExpect(jsonPath("$.trees[0].treeKey").value("org-a"))
                .andExpect(jsonPath("$.trees[0].name").value("Administrative Tree"))
                .andExpect(jsonPath("$.trees[0].description").value("Administrative organization tree"))
                .andExpect(jsonPath("$.trees[1].treeKey").value("org-b"))
                .andExpect(jsonPath("$.trees[1].name").value("Business Tree"));
    }
}
