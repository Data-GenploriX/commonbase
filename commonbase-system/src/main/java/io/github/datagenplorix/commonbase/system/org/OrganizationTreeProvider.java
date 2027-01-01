package io.github.datagenplorix.commonbase.system.org;

import java.util.List;
import java.util.Set;

/**
 * SPI for contributing organization trees. Implementations are ordinary Spring
 * beans; the system module ships none by default. Multiple providers can be
 * registered and each may expose several trees.
 */
public interface OrganizationTreeProvider {

    /**
     * Metadata of every tree provided by this implementation.
     */
    List<OrganizationTree> listTrees();

    /**
     * All nodes of one tree. The list may be flat; {@link OrganizationNode#parentId()}
     * describes the hierarchy.
     */
    List<OrganizationNode> getNodes(String treeKey);

    /**
     * Nodes the given user belongs to. A user can belong to multiple nodes and
     * multiple trees at the same time.
     */
    Set<OrganizationNodeRef> resolveUserNodes(String username);
}
