package io.github.datagenplorix.commonbase.governance.model;

import java.util.List;
import java.util.UUID;

/**
 * Field payload used by {@code POST /models} and the field endpoints.
 *
 * <p>On update a {@code null} property keeps the stored value; an empty
 * {@code sourceColumnIds} list clears the generated lineage edges.</p>
 */
public record ModelFieldRequest(
        String name,
        String dataType,
        String expression,
        String description,
        Integer ordinalPosition,
        List<UUID> sourceColumnIds) {
}
