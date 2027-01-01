package io.github.datagenplorix.commonbase.governance.catalog;

/**
 * {@code PUT /api/v1/governance/assets/{id}} request body. Only business
 * metadata can be edited; code, asset type and physical identity stay
 * immutable.
 */
public record UpdateAssetRequest(String name, String description, Boolean enabled) {
}
