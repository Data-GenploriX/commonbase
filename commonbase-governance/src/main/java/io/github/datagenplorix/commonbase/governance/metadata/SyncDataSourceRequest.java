package io.github.datagenplorix.commonbase.governance.metadata;

import java.util.List;

/**
 * {@code POST /api/v1/governance/data-sources/{id}/sync} optional request
 * body. An absent or empty {@code schemas} list syncs all non-system schemas.
 */
public record SyncDataSourceRequest(List<String> schemas) {
}
