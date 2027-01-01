package io.github.datagenplorix.commonbase.governance.connector;

import java.util.List;

/**
 * One physical table or view read from a source schema.
 */
public record TableMetadata(
        String name,
        String type,
        String comment,
        List<ColumnMetadata> columns,
        List<IndexMetadata> indexes) {

    public static final String TABLE = "TABLE";
    public static final String VIEW = "VIEW";

    public TableMetadata {
        columns = columns == null ? List.of() : List.copyOf(columns);
        indexes = indexes == null ? List.of() : List.copyOf(indexes);
    }

    public boolean isView() {
        return VIEW.equals(type);
    }
}
