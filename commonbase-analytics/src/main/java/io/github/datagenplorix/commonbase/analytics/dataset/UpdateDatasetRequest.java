package io.github.datagenplorix.commonbase.analytics.dataset;

import java.util.List;

/**
 * {@code PUT /api/v1/analytics/datasets/{id}} request body. {@code code} and
 * {@code assetId} are immutable. A present {@code fields} array synchronizes
 * the fields: entries with an id keep/update that field, entries without an id
 * add a field and existing fields missing from the array are deleted (409 when
 * a Cube references them).
 */
public record UpdateDatasetRequest(
        String name,
        String description,
        Boolean enabled,
        List<DatasetFieldRequest> fields) {
}
