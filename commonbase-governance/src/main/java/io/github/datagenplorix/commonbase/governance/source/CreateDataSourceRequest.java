package io.github.datagenplorix.commonbase.governance.source;

/**
 * {@code POST /api/v1/governance/data-sources} request body. The password is
 * write-only and is never returned by any endpoint.
 */
public record CreateDataSourceRequest(
        String code,
        String name,
        String sourceType,
        String jdbcUrl,
        String username,
        String password,
        String description,
        Boolean enabled) {
}
