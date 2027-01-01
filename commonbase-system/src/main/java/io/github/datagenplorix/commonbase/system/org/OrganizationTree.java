package io.github.datagenplorix.commonbase.system.org;

/**
 * Metadata of one organization tree. A deployment may host several trees
 * (for example an administrative tree and a business tree).
 */
public record OrganizationTree(String treeKey, String name, String description) {

    public OrganizationTree {
        if (treeKey == null || treeKey.isBlank()) {
            throw new IllegalArgumentException("treeKey must not be blank");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
    }
}
