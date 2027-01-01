package io.github.datagenplorix.commonbase.governance.classification;

import java.util.List;

/**
 * Replace-all classification assignment request body. {@code targetType} is
 * {@code ASSET} or {@code COLUMN}; {@code targetId} is the target UUID.
 */
public record AssignClassificationsRequest(
        String targetType,
        String targetId,
        List<Long> classificationIds) {
}
