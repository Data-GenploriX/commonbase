package io.github.datagenplorix.commonbase.governance.source;

/**
 * {@code PUT /api/v1/governance/data-sources/{id}} request body. {@code code}
 * and {@code sourceType} are immutable; a missing or blank {@code password}
 * keeps the stored cipher unchanged.
 */
public record UpdateDataSourceRequest(
        String name,
        String jdbcUrl,
        String username,
        String password,
        String description,
        Boolean enabled) {
}
