package io.github.datagenplorix.commonbase.governance.quality;

import java.util.UUID;

import tools.jackson.databind.JsonNode;

/**
 * Request body for creating or updating a quality rule. {@code params} is a
 * JSON object (a JSON object encoded as a string is also accepted). On update
 * {@code null} properties keep the stored value.
 */
public record QualityRuleRequest(
        UUID assetId,
        UUID columnId,
        String name,
        String ruleType,
        JsonNode params,
        String severity,
        Boolean enabled,
        String description) {
}
