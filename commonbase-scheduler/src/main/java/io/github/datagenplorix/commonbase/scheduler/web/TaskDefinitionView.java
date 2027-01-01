package io.github.datagenplorix.commonbase.scheduler.web;

import java.time.Instant;
import java.util.Map;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;

/**
 * REST representation of a task definition (TaskDefinitionView in
 * docs/architecture/phase-3.md).
 */
public record TaskDefinitionView(
        Long id,
        String code,
        String name,
        String handlerType,
        String cronExpression,
        String timezone,
        Map<String, Object> params,
        boolean enabled,
        boolean paused,
        Instant nextFireTime,
        Integer timeoutSeconds,
        int retryMaxAttempts,
        int retryBackoffSeconds,
        ConcurrencyPolicy concurrencyPolicy,
        MisfirePolicy misfirePolicy,
        Instant createdAt,
        Instant updatedAt) {
}
