package io.github.datagenplorix.commonbase.governance.source;

import java.util.List;

import io.github.datagenplorix.commonbase.governance.connector.SourceTypeInfo;

/**
 * {@code GET /api/v1/governance/source-types} response body.
 */
public record SourceTypeListResponse(List<SourceTypeInfo> items) {
}
