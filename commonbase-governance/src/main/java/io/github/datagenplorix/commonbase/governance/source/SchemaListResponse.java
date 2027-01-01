package io.github.datagenplorix.commonbase.governance.source;

import java.util.List;

/**
 * {@code GET /api/v1/governance/data-sources/{id}/schemas} response body.
 */
public record SchemaListResponse(List<String> items) {
}
