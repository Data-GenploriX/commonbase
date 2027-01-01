package io.github.datagenplorix.commonbase.governance.lineage;

import java.util.List;

/**
 * Column-level lineage graph response.
 */
public record ColumnLineageGraph(List<ColumnLineageNode> nodes, List<LineageEdgeView> edges) {
}
