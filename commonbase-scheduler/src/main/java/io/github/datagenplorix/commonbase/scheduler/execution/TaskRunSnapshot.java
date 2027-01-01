package io.github.datagenplorix.commonbase.scheduler.execution;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Frozen execution definition of one run, captured when the run is created.
 *
 * <p>Retries and re-dispatched runs execute this snapshot rather than the
 * current task definition, so updating a task's handler, params, timeout or
 * retry policy never changes an already-created run. Runs created before this
 * column existed have no snapshot and fall back to the current definition.</p>
 */
public record TaskRunSnapshot(
        int version,
        String handlerType,
        Map<String, Object> params,
        Integer timeoutSeconds,
        int retryMaxAttempts,
        int retryBackoffSeconds) {

    public static final int CURRENT_VERSION = 1;

    public TaskRunSnapshot {
        if (version != CURRENT_VERSION) {
            throw new IllegalArgumentException("unsupported task run snapshot version: " + version);
        }
        if (handlerType == null || handlerType.isBlank()) {
            throw new IllegalArgumentException("task run snapshot handlerType is required");
        }
        if (timeoutSeconds != null && timeoutSeconds <= 0) {
            throw new IllegalArgumentException("task run snapshot timeoutSeconds must be greater than 0");
        }
        if (retryMaxAttempts < 1) {
            throw new IllegalArgumentException("task run snapshot retryMaxAttempts must be at least 1");
        }
        if (retryBackoffSeconds < 0) {
            throw new IllegalArgumentException("task run snapshot retryBackoffSeconds must not be negative");
        }
        params = params == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(params));
    }
}
