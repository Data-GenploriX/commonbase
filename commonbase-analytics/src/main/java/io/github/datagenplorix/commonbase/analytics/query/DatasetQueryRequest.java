package io.github.datagenplorix.commonbase.analytics.query;

import java.util.List;
import java.util.UUID;

/**
 * {@code POST /api/v1/analytics/datasets/{id}/query|export} request body.
 *
 * @param fields selected dataset field ids (required, non-empty, unique)
 * @param filters optional filters, AND-combined
 * @param sort optional sort instructions, applied in order
 * @param page 1-based page number for queries (default 1; ignored by export)
 * @param size page size 1..200 for queries (default 50; ignored by export)
 */
public record DatasetQueryRequest(
        List<UUID> fields,
        List<FilterRequest> filters,
        List<SortRequest> sort,
        Integer page,
        Integer size) {
}
