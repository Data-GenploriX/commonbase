package io.github.datagenplorix.commonbase.system.org;

/**
 * One node of an organization tree.
 *
 * @param nodeId   stable node identifier, unique within its tree
 * @param parentId parent node id, {@code null} for a root node
 * @param name     display name
 * @param code     optional business code
 * @param sortOrder sibling order, lower first
 */
public record OrganizationNode(
        String nodeId,
        String parentId,
        String name,
        String code,
        Integer sortOrder) {

    public OrganizationNode {
        if (nodeId == null || nodeId.isBlank()) {
            throw new IllegalArgumentException("nodeId must not be blank");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
    }
}
