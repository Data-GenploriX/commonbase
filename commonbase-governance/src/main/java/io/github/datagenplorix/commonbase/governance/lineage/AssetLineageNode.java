package io.github.datagenplorix.commonbase.governance.lineage;

import java.util.UUID;

/**
 * Asset node in the asset-level lineage graph.
 */
public record AssetLineageNode(UUID id, String assetType, String code, String name) {
}
