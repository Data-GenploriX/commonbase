package io.github.datagenplorix.commonbase.system.org;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only organization tree discovery endpoint. It lists trees from all
 * registered {@link OrganizationTreeProvider} beans and never persists data.
 */
@RestController
@RequestMapping("/api/v1/system/org-trees")
public class OrganizationTreeController {

    private final ObjectProvider<OrganizationTreeProvider> providers;

    public OrganizationTreeController(ObjectProvider<OrganizationTreeProvider> providers) {
        this.providers = providers;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('system:org:read')")
    public OrgTreesResponse listTrees() {
        List<OrganizationTreeProvider> availableProviders = providers.orderedStream().toList();
        if (availableProviders.isEmpty()) {
            return new OrgTreesResponse(false, List.of());
        }
        Map<String, OrganizationTree> treesByKey = new LinkedHashMap<>();
        for (OrganizationTreeProvider provider : availableProviders) {
            List<OrganizationTree> provided = provider.listTrees();
            if (provided == null) {
                continue;
            }
            for (OrganizationTree tree : provided) {
                if (tree != null && tree.treeKey() != null) {
                    treesByKey.putIfAbsent(tree.treeKey(), tree);
                }
            }
        }
        List<OrgTreesResponse.TreeSummary> trees = treesByKey.values().stream()
                .map(OrgTreesResponse.TreeSummary::from)
                .toList();
        return new OrgTreesResponse(true, trees);
    }
}
