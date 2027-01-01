package io.github.datagenplorix.commonbase.governance.quality;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * REST representation of a quality rule (QualityRuleView in
 * docs/architecture/phase-4.md). {@code params} is returned as a JSON object.
 */
public record QualityRuleView(
        long id,
        UUID assetId,
        UUID columnId,
        String name,
        String ruleType,
        Map<String, Object> params,
        String severity,
        boolean enabled,
        String description,
        Instant createdAt,
        Instant updatedAt) {
}
