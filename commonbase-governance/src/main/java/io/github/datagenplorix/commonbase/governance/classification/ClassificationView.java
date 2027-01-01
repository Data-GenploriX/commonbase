package io.github.datagenplorix.commonbase.governance.classification;

import java.time.Instant;

/**
 * Public classification representation.
 */
public record ClassificationView(
        Long id,
        String code,
        String name,
        String kind,
        int rank,
        String description,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt) {

    public static ClassificationView from(GovClassification classification) {
        return new ClassificationView(
                classification.getId(),
                classification.getCode(),
                classification.getName(),
                classification.getKind(),
                classification.getRank(),
                classification.getDescription(),
                classification.isEnabled(),
                classification.getCreatedAt(),
                classification.getUpdatedAt());
    }
}
