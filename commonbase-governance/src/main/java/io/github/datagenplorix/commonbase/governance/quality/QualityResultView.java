package io.github.datagenplorix.commonbase.governance.quality;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * REST representation of a quality check result (QualityResultView in
 * docs/architecture/phase-4.md). Results are read-only in Phase 4.
 */
public record QualityResultView(
        long id,
        long ruleId,
        UUID runId,
        String status,
        boolean passed,
        Map<String, Object> metrics,
        String message,
        Instant checkedAt) {
}
