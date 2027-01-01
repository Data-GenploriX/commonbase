package io.github.datagenplorix.commonbase.analytics.query;

import java.util.List;
import java.util.UUID;

/**
 * Dataset field resolved against its governance column.
 *
 * @param fieldId                  stable dataset field UUID
 * @param name                     dataset field output name (alias)
 * @param sourceColumnId           governance column UUID
 * @param sourceColumnName         governance column logical name
 * @param sourceColumnPhysicalName physical column name used in SQL
 * @param fieldDataType            data type stored on the dataset field
 * @param sourceDataType           data type reported by governance metadata
 * @param ordinalPosition          field order in the dataset
 * @param columnActive             whether the governance column still exists
 *                                 on the base asset and is active
 * @param physicalSourceColumns    physical governance columns that back the
 *                                 field when the base is a logical model or a
 *                                 materialized wide table; empty for physical
 *                                 bases (the base column itself is physical)
 */
public record DatasetFieldBinding(
        UUID fieldId,
        String name,
        String sourceColumnId,
        String sourceColumnName,
        String sourceColumnPhysicalName,
        String fieldDataType,
        String sourceDataType,
        int ordinalPosition,
        boolean columnActive,
        List<PhysicalColumnRef> physicalSourceColumns) {

    public DatasetFieldBinding {
        physicalSourceColumns = physicalSourceColumns == null
                ? List.of()
                : List.copyOf(physicalSourceColumns);
    }

    public boolean hasPhysicalColumn() {
        return columnActive
                && sourceColumnPhysicalName != null
                && !sourceColumnPhysicalName.isBlank();
    }
}
