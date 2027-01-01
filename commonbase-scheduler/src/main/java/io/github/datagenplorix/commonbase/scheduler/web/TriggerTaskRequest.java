package io.github.datagenplorix.commonbase.scheduler.web;

import jakarta.validation.constraints.Size;

/**
 * Optional request body for {@code POST /api/v1/scheduler/tasks/{id}/trigger}.
 * When the key is absent or blank a UUID is generated.
 */
public record TriggerTaskRequest(
        @Size(max = 512, message = "idempotencyKey must be at most 512 characters")
        String idempotencyKey) {
}
