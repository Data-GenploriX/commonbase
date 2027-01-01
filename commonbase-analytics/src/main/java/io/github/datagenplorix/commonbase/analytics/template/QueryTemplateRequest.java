package io.github.datagenplorix.commonbase.analytics.template;

import java.util.UUID;

import tools.jackson.databind.JsonNode;

/**
 * {@code POST/PUT /api/v1/analytics/templates} request body.
 * {@code definition} is a JSON object {@code {fields, filters, sort}} validated
 * against the dataset fields; on update {@code datasetId} is ignored when it
 * equals the current value and rejected when it tries to change it.
 */
public record QueryTemplateRequest(
        UUID datasetId,
        String name,
        String description,
        JsonNode definition) {
}
