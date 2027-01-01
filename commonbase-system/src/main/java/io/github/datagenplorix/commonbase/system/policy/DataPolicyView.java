package io.github.datagenplorix.commonbase.system.policy;

import java.time.Instant;

/**
 * API view of a data permission policy.
 */
public record DataPolicyView(
        Long id,
        String subjectType,
        String subjectId,
        String resourceType,
        String resourceId,
        String action,
        String effect,
        String maskType,
        boolean enabled,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt) {

    public static DataPolicyView from(DataPermissionPolicy policy) {
        return new DataPolicyView(
                policy.getId(),
                policy.getSubjectType(),
                policy.getSubjectId(),
                policy.getResourceType(),
                policy.getResourceId(),
                policy.getAction(),
                policy.getEffect() == null ? null : policy.getEffect().name(),
                policy.getMaskType() == null ? null : policy.getMaskType().name(),
                policy.isEnabled(),
                policy.getCreatedBy(),
                policy.getCreatedAt(),
                policy.getUpdatedBy(),
                policy.getUpdatedAt());
    }
}
