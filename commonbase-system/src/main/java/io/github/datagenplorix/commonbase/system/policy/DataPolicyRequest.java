package io.github.datagenplorix.commonbase.system.policy;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Create/update request body for a data permission policy. Semantic rules
 * (effect, maskType, resourceType) are validated by
 * {@link DataPermissionPolicyService} so they share one error format.
 */
public record DataPolicyRequest(
        @NotBlank(message = "subjectType is required")
        @Size(max = 32, message = "subjectType must be at most 32 characters")
        String subjectType,

        @NotBlank(message = "subjectId is required")
        @Size(max = 128, message = "subjectId must be at most 128 characters")
        String subjectId,

        @NotBlank(message = "resourceType is required")
        @Size(max = 32, message = "resourceType must be at most 32 characters")
        String resourceType,

        @NotBlank(message = "resourceId is required")
        @Size(max = 256, message = "resourceId must be at most 256 characters")
        String resourceId,

        @NotBlank(message = "action is required")
        @Size(max = 32, message = "action must be at most 32 characters")
        String action,

        @NotBlank(message = "effect is required")
        @Size(max = 16, message = "effect must be at most 16 characters")
        String effect,

        @Size(max = 32, message = "maskType must be at most 32 characters")
        String maskType,

        Boolean enabled) {
}
