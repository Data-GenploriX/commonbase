package io.github.datagenplorix.commonbase.scheduler.api;

import java.time.Instant;

/**
 * Current scheduling state of one task as reported by a
 * {@link SchedulerBackend}. A paused schedule has no next fire time.
 */
public record ScheduleState(String taskCode, boolean scheduled, boolean paused, Instant nextFireTime) {

    public static ScheduleState unscheduled(String taskCode) {
        return new ScheduleState(taskCode, false, false, null);
    }

    public static ScheduleState scheduled(String taskCode, boolean paused, Instant nextFireTime) {
        return new ScheduleState(taskCode, true, paused, paused ? null : nextFireTime);
    }
}
