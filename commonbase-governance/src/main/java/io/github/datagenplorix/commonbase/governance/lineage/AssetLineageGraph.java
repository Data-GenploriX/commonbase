package io.github.datagenplorix.commonbase.governance.lineage;

import java.util.List;

/**
 * Asset-level lineage graph response.
 */
public record AssetLineageGraph(List<AssetLineageNode> nodes, List<LineageEdgeView> edges) {
}
