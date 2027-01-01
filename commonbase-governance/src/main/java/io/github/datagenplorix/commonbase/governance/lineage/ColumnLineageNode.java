package io.github.datagenplorix.commonbase.governance.lineage;

import java.util.UUID;

/**
 * Column node in the column-level lineage graph.
 */
public record ColumnLineageNode(UUID id, String name, UUID assetId, String assetCode, String assetName) {
}
