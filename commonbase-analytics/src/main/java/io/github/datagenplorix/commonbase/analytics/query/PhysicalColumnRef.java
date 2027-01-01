package io.github.datagenplorix.commonbase.analytics.query;

import java.util.UUID;

/**
 * Physical governance column that backs a dataset field when the base asset is
 * a logical model or a wide table.
 *
 * <p>Phase 6 datasets bind a field directly to
 * {@code [DATASET, TABLE assetId, COLUMN sourceColumnId]}. Phase 7 model-based
 * bases additionally include the physical source columns ({@code TABLE
 * sourceAssetId, COLUMN sourceColumnId}) so a data policy on the underlying
 * physical column (DENY or MASK) still applies when the dataset is queried
 * through a model or a materialized wide table.</p>
 *
 * @param assetId  governance asset UUID of the physical column's owner
 * @param columnId governance column UUID
 */
public record PhysicalColumnRef(UUID assetId, UUID columnId) {

    public PhysicalColumnRef {
        if (assetId == null || columnId == null) {
            throw new IllegalArgumentException("assetId and columnId are required");
        }
    }
}
