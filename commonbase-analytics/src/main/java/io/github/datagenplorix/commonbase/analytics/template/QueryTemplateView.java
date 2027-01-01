package io.github.datagenplorix.commonbase.analytics.template;

import java.time.Instant;
import java.util.UUID;

import io.github.datagenplorix.commonbase.analytics.query.QueryDefinition;

/**
 * Query template view. {@code definition} is returned as a JSON object (not a
 * string); {@code filters} and {@code sort} are always arrays.
 */
public record QueryTemplateView(
        UUID id,
        UUID datasetId,
        String datasetName,
        String name,
        String description,
        QueryDefinition definition,
        String createdBy,
        String updatedBy,
        Instant createdAt,
        Instant updatedAt) {
}
