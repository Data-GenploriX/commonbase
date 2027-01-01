package io.github.datagenplorix.commonbase.scheduler.web;

import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;

/**
 * Request body for {@code POST /api/v1/scheduler/tasks}. Semantic validation
 * (handler, cron, timezone, ranges) is done by the service.
 */
public record CreateTaskRequest(
        @NotBlank(message = "code is required")
        @Size(max = 128, message = "code must be at most 128 characters")
        String code,

        @NotBlank(message = "name is required")
        @Size(max = 128, message = "name must be at most 128 characters")
        String name,

        @NotBlank(message = "handlerType is required")
        @Size(max = 128, message = "handlerType must be at most 128 characters")
        String handlerType,

        @Size(max = 120, message = "cronExpression must be at most 120 characters")
        String cronExpression,

        @Size(max = 64, message = "timezone must be at most 64 characters")
        String timezone,

        Map<String, Object> params,

        Boolean enabled,

        Integer timeoutSeconds,

        Integer retryMaxAttempts,

        Integer retryBackoffSeconds,

        ConcurrencyPolicy concurrencyPolicy,

        MisfirePolicy misfirePolicy) {
}
