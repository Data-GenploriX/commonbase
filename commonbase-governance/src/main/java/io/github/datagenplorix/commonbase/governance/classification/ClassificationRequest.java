package io.github.datagenplorix.commonbase.governance.classification;

/**
 * Create/update classification request body. {@code kind} is {@code CATEGORY}
 * or {@code LEVEL}.
 */
public record ClassificationRequest(
        String code,
        String name,
        String kind,
        Integer rank,
        String description,
        Boolean enabled) {
}
