package io.github.datagenplorix.commonbase.governance.connector;

import java.util.List;

/**
 * Primary key or index metadata. Primary keys use {@code name="primary"} from
 * the dialect (the physical PK name when available) and {@code primaryKey=true}.
 */
public record IndexMetadata(String name, boolean primaryKey, boolean unique, List<String> columnNames) {

    public IndexMetadata {
        columnNames = columnNames == null ? List.of() : List.copyOf(columnNames);
    }
}
