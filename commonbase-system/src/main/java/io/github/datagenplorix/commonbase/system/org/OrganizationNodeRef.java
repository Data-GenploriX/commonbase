package io.github.datagenplorix.commonbase.system.org;

/**
 * Reference to one organization node, unique across trees because the tree key
 * is part of the reference. It is the natural identifier for policy subjects
 * contributed by custom organization trees.
 */
public record OrganizationNodeRef(String treeKey, String nodeId) {

    public OrganizationNodeRef {
        if (treeKey == null || treeKey.isBlank()) {
            throw new IllegalArgumentException("treeKey must not be blank");
        }
        if (nodeId == null || nodeId.isBlank()) {
            throw new IllegalArgumentException("nodeId must not be blank");
        }
    }
}
