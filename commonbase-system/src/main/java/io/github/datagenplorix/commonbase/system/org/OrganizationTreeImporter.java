package io.github.datagenplorix.commonbase.system.org;

import java.util.List;

/**
 * Reserved entry point for future organization tree editing/importing.
 *
 * <p>Phase 2 declares the contract only: there is no implementation, no default
 * bean, no HTTP endpoint and no persistence for organization trees.</p>
 */
public interface OrganizationTreeImporter {

    /**
     * Imports or replaces the nodes of the given tree.
     *
     * @param tree  tree metadata
     * @param nodes full node list of the tree
     * @return the imported tree metadata
     */
    OrganizationTree importTree(OrganizationTree tree, List<OrganizationNode> nodes);
}
