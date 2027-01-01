package io.github.datagenplorix.commonbase.governance.quality;

import java.util.List;
import java.util.UUID;

/**
 * Optional batch quality check body: check the enabled rules of an asset
 * and/or a set of rule ids. At least one of {@code assetId}/{@code ruleIds} is
 * required; when both are present the explicit rule ids are checked and the
 * asset id is recorded on the batch.
 */
public record QualityCheckRequest(UUID assetId, List<Long> ruleIds) {
}
