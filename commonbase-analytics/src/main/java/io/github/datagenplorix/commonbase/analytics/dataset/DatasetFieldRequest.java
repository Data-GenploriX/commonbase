package io.github.datagenplorix.commonbase.analytics.dataset;

import java.util.UUID;

/**
 * Field entry of a dataset create/update request. On update a present
 * {@code id} keeps the existing field (stable UUID); an absent {@code id}
 * adds a new field.
 */
public record DatasetFieldRequest(
        UUID id,
        String name,
        String description,
        String dataType,
        UUID sourceColumnId) {
}
