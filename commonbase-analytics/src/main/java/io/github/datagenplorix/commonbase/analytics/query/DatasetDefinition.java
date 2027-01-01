package io.github.datagenplorix.commonbase.analytics.query;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Shared read model of one dataset: the dataset itself, its base physical
 * asset, the resolved governance columns and the dataset fields. It is used by
 * dataset queries, template validation and the cube/dashboard queries.
 *
 * <p>Phase 7 extends the base asset to executable logical models
 * ({@code executionSourceId} + {@code definitionSql}, wrapped as a subquery) and
 * materialized wide tables ({@code materializedAssetId}, queried through the
 * materialized physical table). {@code relationSql} is the rendered
 * {@code FROM} relation for the resolved execution source; it equals the
 * qualified physical table for physical bases.</p>
 *
 * <p>{@code definitionSql}, the wide-table target configuration
 * ({@code targetSourceId}/{@code targetSchemaName}/{@code targetTableName}) and
 * {@code materializedAssetId} expose the resolved execution binding used by
 * product versions to freeze and revalidate what a published product actually
 * reads. They are stable identifiers/SQL text, never data values.</p>
 */
public record DatasetDefinition(
        UUID datasetId,
        String code,
        String name,
        boolean enabled,
        UUID assetId,
        String assetCode,
        String assetName,
        String assetType,
        long sourceId,
        String sourceName,
        String sourceType,
        String schemaName,
        String physicalName,
        boolean assetEnabled,
        boolean assetActive,
        String relationSql,
        Long executionSourceId,
        String definitionSql,
        UUID materializedAssetId,
        Long targetSourceId,
        String targetSchemaName,
        String targetTableName,
        List<DatasetFieldBinding> fields,
        Map<UUID, DatasetFieldBinding> fieldsById) {

    public DatasetDefinition {
        fields = fields == null ? List.of() : List.copyOf(fields);
        fieldsById = fieldsById == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(fieldsById));
    }

    public DatasetFieldBinding requireField(UUID fieldId) {
        if (fieldId == null) {
            throw new BadRequestException("fieldId is required");
        }
        DatasetFieldBinding binding = fieldsById.get(fieldId);
        if (binding == null) {
            throw new BadRequestException("field does not belong to dataset: " + fieldId);
        }
        return binding;
    }

    public String qualifiedTable() {
        if (relationSql != null && !relationSql.isBlank()) {
            return relationSql;
        }
        return SqlIdentifiers.qualifiedTable(schemaName, physicalName, sourceType);
    }

    /** @return whether the base asset is an executable governance definition */
    public boolean isModelBased() {
        return "LOGICAL_MODEL".equals(assetType) || "WIDE_TABLE".equals(assetType);
    }
}
