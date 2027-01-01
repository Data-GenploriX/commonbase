package io.github.datagenplorix.commonbase.scheduler.execution;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.datagenplorix.commonbase.scheduler.api.TaskLogger;

/**
 * Default immutable snapshot of one attempt plus mutable timeout/cancel flags.
 */
final class DefaultTaskContext implements MutableTaskContext {

    private final UUID runId;
    private final String taskCode;
    private final int attempt;
    private final String idempotencyKey;
    private final Map<String, Object> params;
    private final TaskLogger logger;
    private final Integer timeoutSeconds;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicBoolean timedOut = new AtomicBoolean(false);

    DefaultTaskContext(
            UUID runId,
            String taskCode,
            int attempt,
            String idempotencyKey,
            Map<String, Object> params,
            Integer timeoutSeconds,
            TaskLogger logger) {
        this.runId = runId;
        this.taskCode = taskCode;
        this.attempt = attempt;
        this.idempotencyKey = idempotencyKey;
        this.params = params == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(params));
        this.timeoutSeconds = timeoutSeconds;
        this.logger = logger;
    }

    @Override
    public UUID runId() {
        return runId;
    }

    @Override
    public String taskCode() {
        return taskCode;
    }

    @Override
    public int attempt() {
        return attempt;
    }

    @Override
    public String idempotencyKey() {
        return idempotencyKey;
    }

    @Override
    public Map<String, Object> params() {
        return params;
    }

    @Override
    public TaskLogger logger() {
        return logger;
    }

    @Override
    public Integer timeoutSeconds() {
        return timeoutSeconds;
    }

    @Override
    public boolean isCancelled() {
        return cancelled.get();
    }

    @Override
    public boolean isTimedOut() {
        return timedOut.get();
    }

    @Override
    public void markTimedOut() {
        timedOut.set(true);
    }

    @Override
    public void markCancelled() {
        cancelled.set(true);
    }
}
