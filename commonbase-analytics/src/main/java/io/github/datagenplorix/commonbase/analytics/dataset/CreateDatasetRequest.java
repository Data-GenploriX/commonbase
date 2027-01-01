package io.github.datagenplorix.commonbase.analytics.dataset;

import java.util.List;
import java.util.UUID;

/**
 * {@code POST /api/v1/analytics/datasets} request body. The base asset must be
 * a PHYSICAL_TABLE or PHYSICAL_VIEW; logical models and wide tables are
 * rejected with 400.
 */
public record CreateDatasetRequest(
        String code,
        String name,
        String description,
        UUID assetId,
        Boolean enabled,
        List<DatasetFieldRequest> fields) {
}
