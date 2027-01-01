package io.github.datagenplorix.commonbase.scheduler.api;

/**
 * Capabilities declared by a {@link SchedulerBackend}. Business code can use
 * this to degrade gracefully when a replacement backend lacks a feature.
 */
public record SchedulerCapabilities(
        boolean cron,
        boolean pauseResume,
        boolean triggerNow,
        boolean retry,
        boolean misfire,
        boolean timeout,
        boolean idempotency,
        boolean runLogs,
        boolean cluster) {

    /**
     * Capabilities of the built-in single-node backends.
     */
    public static SchedulerCapabilities singleNodeFull() {
        return new SchedulerCapabilities(true, true, true, true, true, true, true, true, false);
    }
}
