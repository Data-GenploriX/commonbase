package io.github.datagenplorix.commonbase.system.policy;

import java.util.Locale;

/**
 * Stable reference to one data resource on an evaluation path, such as a
 * dataset, a table or a column.
 */
public record ResourceRef(String resourceType, String resourceId) {

    public ResourceRef {
        if (resourceType == null || resourceType.isBlank()) {
            throw new IllegalArgumentException("resourceType must not be blank");
        }
        if (resourceId == null || resourceId.isBlank()) {
            throw new IllegalArgumentException("resourceId must not be blank");
        }
        resourceType = resourceType.trim().toUpperCase(Locale.ROOT);
        resourceId = resourceId.trim();
    }
}
