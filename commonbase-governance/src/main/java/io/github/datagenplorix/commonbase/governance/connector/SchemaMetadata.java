package io.github.datagenplorix.commonbase.governance.connector;

import java.util.List;

/**
 * Metadata read for one schema (or MySQL database).
 */
public record SchemaMetadata(String schema, List<TableMetadata> tables) {

    public SchemaMetadata {
        tables = tables == null ? List.of() : List.copyOf(tables);
    }
}
