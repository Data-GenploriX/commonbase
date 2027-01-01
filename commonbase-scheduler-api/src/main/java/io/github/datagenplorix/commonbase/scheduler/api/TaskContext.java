package io.github.datagenplorix.commonbase.scheduler.api;

import java.util.Map;
import java.util.UUID;

/**
 * Execution context handed to a {@link TaskHandler} for exactly one attempt.
 */
public interface TaskContext {

    UUID runId();

    String taskCode();

    int attempt();

    String idempotencyKey();

    Map<String, Object> params();

    TaskLogger logger();

    /**
     * @return configured timeout in seconds, or {@code null} when unbounded
     */
    Integer timeoutSeconds();

    boolean isCancelled();

    boolean isTimedOut();
}
