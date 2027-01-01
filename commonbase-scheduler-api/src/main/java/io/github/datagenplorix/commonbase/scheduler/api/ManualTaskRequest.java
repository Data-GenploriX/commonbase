package io.github.datagenplorix.commonbase.scheduler.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Request to create/reuse a manual-only task definition and trigger one run.
 * Manual-only tasks have no cron expression; they are executed only through
 * {@link ManualTaskService#trigger(ManualTaskRequest, String)}.
 */
public record ManualTaskRequest(
        String taskCode,
        String name,
        String handlerType,
        Map<String, Object> params,
        Integer timeoutSeconds) {

    public ManualTaskRequest {
        if (taskCode == null || taskCode.isBlank()) {
            throw new IllegalArgumentException("taskCode must not be blank");
        }
        if (taskCode.length() > 128) {
            throw new IllegalArgumentException("taskCode must be at most 128 characters");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (name.length() > 128) {
            throw new IllegalArgumentException("name must be at most 128 characters");
        }
        if (handlerType == null || handlerType.isBlank()) {
            throw new IllegalArgumentException("handlerType must not be blank");
        }
        params = params == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(params));
        if (timeoutSeconds != null && timeoutSeconds <= 0) {
            throw new IllegalArgumentException("timeoutSeconds must be positive");
        }
    }
}
