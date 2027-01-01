package io.github.datagenplorix.commonbase.governance.connector;

import java.util.List;

/**
 * Metadata capabilities advertised by a connector. The string values are part
 * of the public {@code GET /source-types} API.
 */
public record MetadataCapabilities(List<String> capabilities) {

    public static final String SCHEMAS = "SCHEMAS";
    public static final String TABLES = "TABLES";
    public static final String VIEWS = "VIEWS";
    public static final String COLUMNS = "COLUMNS";
    public static final String COMMENTS = "COMMENTS";
    public static final String PRIMARY_KEYS = "PRIMARY_KEYS";
    public static final String INDEXES = "INDEXES";

    public MetadataCapabilities {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
    }

    /**
     * Capabilities supported by the Phase 4 JDBC connectors.
     */
    public static MetadataCapabilities jdbcStandard() {
        return new MetadataCapabilities(List.of(
                SCHEMAS, TABLES, VIEWS, COLUMNS, COMMENTS, PRIMARY_KEYS, INDEXES));
    }
}
