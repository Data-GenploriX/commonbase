package io.github.datagenplorix.commonbase.scheduler.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable task definition understood by the scheduler SPI. The {@code code}
 * is the logical identity of the task and never changes after creation.
 *
 * <p>{@code paused} is the persisted desired pause state. When it is
 * {@code true} the backend must keep the cron trigger paused — including when
 * the trigger is created or re-created by reconciliation — while manual
 * triggers, already queued runs and in-flight retries are not affected (a
 * paused task only suppresses cron firings).</p>
 */
public record TaskDefinition(
        String code,
        String name,
        String handlerType,
        String cronExpression,
        String timezone,
        Map<String, Object> params,
        boolean enabled,
        boolean paused,
        Integer timeoutSeconds,
        int retryMaxAttempts,
        int retryBackoffSeconds,
        ConcurrencyPolicy concurrencyPolicy,
        MisfirePolicy misfirePolicy) {

    public TaskDefinition {
        params = params == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(params));
    }

    /**
     * Backward-compatible constructor for callers that do not model the
     * persisted pause state; such a definition is not paused.
     */
    public TaskDefinition(
            String code,
            String name,
            String handlerType,
            String cronExpression,
            String timezone,
            Map<String, Object> params,
            boolean enabled,
            Integer timeoutSeconds,
            int retryMaxAttempts,
            int retryBackoffSeconds,
            ConcurrencyPolicy concurrencyPolicy,
            MisfirePolicy misfirePolicy) {
        this(code, name, handlerType, cronExpression, timezone, params, enabled, false,
                timeoutSeconds, retryMaxAttempts, retryBackoffSeconds, concurrencyPolicy, misfirePolicy);
    }

    /**
     * A manual-only task has no cron expression. It is never registered as a
     * timer; runs are created only through
     * {@link SchedulerBackend#triggerNow(TaskDefinition, String)} or
     * {@link ManualTaskService#trigger(ManualTaskRequest, String)}.
     */
    public boolean isManualOnly() {
        return cronExpression == null || cronExpression.isBlank();
    }
}
