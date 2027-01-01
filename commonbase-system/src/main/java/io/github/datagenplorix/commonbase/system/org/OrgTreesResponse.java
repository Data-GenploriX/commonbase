package io.github.datagenplorix.commonbase.system.org;

import java.util.List;

/**
 * Response of {@code GET /api/v1/system/org-trees}.
 */
public record OrgTreesResponse(boolean available, List<TreeSummary> trees) {

    public record TreeSummary(String treeKey, String name, String description) {

        public static TreeSummary from(OrganizationTree tree) {
            return new TreeSummary(tree.treeKey(), tree.name(), tree.description());
        }
    }
}
