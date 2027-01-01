package io.github.datagenplorix.commonbase.governance.connector;

import java.util.List;

/**
 * Source type descriptor returned by {@code GET /api/v1/governance/source-types}.
 */
public record SourceTypeInfo(String sourceType, String label, List<String> capabilities) {
}
