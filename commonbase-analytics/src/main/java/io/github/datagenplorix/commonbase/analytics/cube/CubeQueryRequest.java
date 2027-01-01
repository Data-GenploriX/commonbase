package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.List;
import java.util.UUID;

import io.github.datagenplorix.commonbase.analytics.query.FilterRequest;

/**
 * {@code POST /api/v1/analytics/cubes/{id}/query} request body.
 *
 * @param dimensions selected cube dimension ids (may be empty when measures are
 *                   selected)
 * @param measures   selected cube measure ids (may be empty when dimensions are
 *                   selected)
 * @param filters    optional filters on fields of the cube's dataset,
 *                   AND-combined and bound as prepared-statement parameters
 * @param page       1-based page number (default 1)
 * @param size       page size 1..200 (default 50)
 */
public record CubeQueryRequest(
        List<UUID> dimensions,
        List<UUID> measures,
        List<FilterRequest> filters,
        Integer page,
        Integer size) {
}
