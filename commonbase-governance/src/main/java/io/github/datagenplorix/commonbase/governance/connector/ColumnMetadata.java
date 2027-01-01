package io.github.datagenplorix.commonbase.governance.connector;

/**
 * Source-side column metadata read from JDBC. {@code comment} is the source
 * comment and is stored in {@code gov_column.source_comment}.
 */
public record ColumnMetadata(
        String name,
        int ordinalPosition,
        String dataType,
        Boolean nullable,
        String defaultValue,
        String comment) {
}
