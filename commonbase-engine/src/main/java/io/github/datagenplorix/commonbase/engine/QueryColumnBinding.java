package io.github.datagenplorix.commonbase.engine;

import java.util.List;

import io.github.datagenplorix.commonbase.system.policy.ResourceRef;

/**
 * Binds a result column of a query to a governed column so the engine can
 * evaluate column-level policies and mask the value.
 *
 * @param columnId     stable governance column UUID (Phase 4)
 * @param outputName   result column label the value is returned under; {@code null}
 *                     when the column is only referenced in the SQL (filter, join)
 *                     and not part of the result. A {@code MASK} policy on such a
 *                     binding is still evaluated and audited, but nothing is
 *                     masked because no value is returned; a {@code DENY} policy
 *                     still rejects the query.
 * @param resourcePath Phase 2 policy path from top to bottom (for example
 *                     {@code [TABLE, COLUMN]}) built by the analytics module
 */
public record QueryColumnBinding(String columnId, String outputName, List<ResourceRef> resourcePath) {

    public QueryColumnBinding {
        if (columnId == null || columnId.isBlank()) {
            throw new IllegalArgumentException("columnId must not be blank");
        }
        columnId = columnId.trim();
        outputName = outputName == null || outputName.isBlank() ? null : outputName.trim();
        if (resourcePath == null) {
            throw new IllegalArgumentException("resourcePath must not be null");
        }
        resourcePath = List.copyOf(resourcePath);
        if (resourcePath.isEmpty()) {
            throw new IllegalArgumentException("resourcePath must not be empty");
        }
    }
}
