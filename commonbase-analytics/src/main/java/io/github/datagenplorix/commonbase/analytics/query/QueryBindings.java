package io.github.datagenplorix.commonbase.analytics.query;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

import io.github.datagenplorix.commonbase.engine.QueryColumnBinding;
import io.github.datagenplorix.commonbase.system.policy.ResourceRef;
import io.github.datagenplorix.commonbase.system.security.ConflictException;

/**
 * Builds the data permission path and the {@link QueryColumnBinding} instances
 * handed to the query engine.
 *
 * <p>Path for a dataset field:</p>
 * <ul>
 *   <li>physical table/view base: {@code [DATASET datasetId, TABLE assetId,
 *       COLUMN sourceColumnId]};</li>
 *   <li>logical model / wide table base: the same leading segments (model or
 *       wide-table asset and field) followed by {@code [TABLE sourceAssetId,
 *       COLUMN sourceColumnId]} for every physical source column from lineage
 *       (and, for wide tables, for the materialized target column). A data
 *       policy on the physical column therefore still applies to queries through
 *       a model or a materialized wide table.</li>
 * </ul>
 *
 * <p>Model-based fields without any physical source column fail closed in
 * {@link #binding(DatasetDefinition, DatasetFieldBinding, String)}: the physical
 * column policies cannot be evaluated, so the field cannot be queried. The
 * engine is the only component that evaluates policies for query/export; this
 * class never evaluates or copies permission logic.</p>
 */
public final class QueryBindings {

    private QueryBindings() {
    }

    public static List<ResourceRef> columnPath(UUID datasetId, UUID assetId, String sourceColumnId) {
        if (datasetId == null || assetId == null || sourceColumnId == null || sourceColumnId.isBlank()) {
            throw new IllegalArgumentException("datasetId, assetId and sourceColumnId are required");
        }
        return List.of(
                new ResourceRef("DATASET", datasetId.toString()),
                new ResourceRef("TABLE", assetId.toString()),
                new ResourceRef("COLUMN", sourceColumnId));
    }

    /**
     * Path for a dataset field including the physical source columns when the
     * base asset is a logical model or a wide table.
     */
    public static List<ResourceRef> columnPath(DatasetDefinition definition, DatasetFieldBinding field) {
        LinkedHashSet<ResourceRef> path = new LinkedHashSet<>(
                columnPath(definition.datasetId(), definition.assetId(), field.sourceColumnId()));
        appendPhysicalSources(path, field.physicalSourceColumns());
        return List.copyOf(path);
    }

    /**
     * Write-side path used when a dataset field is added or changed: the
     * caller is about to reference a column from a dataset, so only the TABLE
     * and COLUMN segments are evaluated (plus the physical source columns for
     * model/wide-table bases). A DATASET-segment policy is dataset-scoped and
     * cannot protect a dataset that is being created (or a different dataset)
     * from a user holding {@code analytics:dataset:create}; TABLE/COLUMN
     * policies are the enforceable boundary for dataset builders.
     */
    public static List<ResourceRef> tableColumnPath(UUID assetId, String sourceColumnId) {
        if (assetId == null || sourceColumnId == null || sourceColumnId.isBlank()) {
            throw new IllegalArgumentException("assetId and sourceColumnId are required");
        }
        return List.of(
                new ResourceRef("TABLE", assetId.toString()),
                new ResourceRef("COLUMN", sourceColumnId));
    }

    /**
     * @see #tableColumnPath(UUID, String)
     */
    public static List<ResourceRef> tableColumnPath(
            UUID assetId, String sourceColumnId, List<PhysicalColumnRef> physicalSourceColumns) {
        LinkedHashSet<ResourceRef> path = new LinkedHashSet<>(
                tableColumnPath(assetId, sourceColumnId));
        appendPhysicalSources(path, physicalSourceColumns);
        return List.copyOf(path);
    }

    /**
     * @param outputName result column label ({@code field.name} for selected
     *                   fields, {@code null} for filter/sort-only bindings)
     */
    public static QueryColumnBinding binding(
            DatasetDefinition definition, DatasetFieldBinding field, String outputName) {
        requirePhysicalSourcePath(definition, field);
        return new QueryColumnBinding(
                field.sourceColumnId(),
                outputName,
                columnPath(definition, field));
    }

    /**
     * Fails with 409 when a referenced field points at a governance column that
     * is no longer part of the base asset or was marked inactive by a metadata
     * sync, instead of silently querying a stale mapping.
     */
    public static void requireUsableColumn(DatasetFieldBinding field) {
        if (!field.hasPhysicalColumn()) {
            throw new ConflictException("field " + field.name()
                    + " references an inactive or missing governance column: " + field.sourceColumnId());
        }
    }

    /**
     * Fails closed when a logical-model or wide-table field has no physical
     * source column at all: the physical column data policy could not be
     * enforced, so the field must not be queried through the model/wide table.
     */
    private static void requirePhysicalSourcePath(
            DatasetDefinition definition, DatasetFieldBinding field) {
        if (definition.isModelBased() && field.physicalSourceColumns().isEmpty()) {
            throw new ConflictException("field " + field.name()
                    + " of " + definition.assetType().toLowerCase()
                    + " base " + definition.assetId()
                    + " has no physical source column (lineage) and cannot be queried");
        }
    }

    private static void appendPhysicalSources(
            LinkedHashSet<ResourceRef> path, List<PhysicalColumnRef> physicalSourceColumns) {
        if (physicalSourceColumns == null || physicalSourceColumns.isEmpty()) {
            return;
        }
        for (PhysicalColumnRef ref : physicalSourceColumns) {
            if (ref == null) {
                continue;
            }
            path.add(new ResourceRef("TABLE", ref.assetId().toString()));
            path.add(new ResourceRef("COLUMN", ref.columnId().toString()));
        }
    }

    /**
     * Physical source columns for a base column, exposed so the write-side
     * dataset guards can evaluate the same complete path as queries.
     */
    public static List<PhysicalColumnRef> dedupePhysicalSources(List<PhysicalColumnRef> refs) {
        if (refs == null || refs.isEmpty()) {
            return List.of();
        }
        return List.copyOf(new ArrayList<>(new LinkedHashSet<>(refs)));
    }
}
