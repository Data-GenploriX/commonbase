package io.github.datagenplorix.commonbase.scheduler.backend;

import java.text.ParseException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;

import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.Trigger.TriggerState;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.matchers.GroupMatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.ScheduleState;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackendException;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerCapabilities;
import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunCoordinator;

/**
 * Quartz + PostgreSQL JobStore implementation of the scheduling layer.
 * Schedules are stored as one job and one cron trigger per task; runs and run
 * logs remain in the commonbase business tables.
 */
@Component
@ConditionalOnProperty(name = "commonbase.scheduler.backend", havingValue = "quartz", matchIfMissing = true)
public class QuartzSchedulerBackend extends AbstractSchedulerBackend {

    private static final Logger log = LoggerFactory.getLogger(QuartzSchedulerBackend.class);

    public static final String JOB_GROUP = "commonbase-scheduler-jobs";

    private final Scheduler scheduler;

    public QuartzSchedulerBackend(Scheduler scheduler, TaskRunCoordinator coordinator) {
        super("quartz", SchedulerCapabilities.singleNodeFull(), coordinator);
        this.scheduler = scheduler;
    }

    @Override
    public ScheduleState schedule(TaskDefinition definition) {
        String taskCode = definition.code();
        if (!definition.enabled()) {
            cancel(taskCode);
            return ScheduleState.unscheduled(taskCode);
        }
        if (definition.isManualOnly()) {
            // Manual-only tasks (no cron) are never registered as timers. Remove
            // any trigger left over from an earlier cron definition so a task
            // switched to manual-only stops firing.
            cancel(taskCode);
            return ScheduleState.unscheduled(taskCode);
        }
        try {
            JobKey jobKey = jobKey(taskCode);
            TriggerKey triggerKey = triggerKey(taskCode);
            TriggerState previousState = scheduler.getTriggerState(triggerKey);
            boolean wasPaused = previousState == TriggerState.PAUSED;
            boolean desiredPaused = definition.paused();

            // Leave an unchanged, already registered trigger alone unless its
            // pause state differs from the persisted desired state. This keeps
            // the periodic reconciliation cheap and avoids briefly toggling a
            // paused trigger every interval. If the trigger is missing, it is
            // re-created and paused within this same schedule call when the
            // definition is paused (instead of relying on the old trigger
            // state, which is gone).
            boolean unchanged = false;
            if (scheduler.checkExists(jobKey) && scheduler.checkExists(triggerKey)) {
                unchanged = matches(scheduler.getTrigger(triggerKey), definition);
            }
            if (unchanged) {
                if (desiredPaused && !wasPaused) {
                    scheduler.pauseTrigger(triggerKey);
                } else if (!desiredPaused && wasPaused) {
                    scheduler.resumeTrigger(triggerKey);
                }
            } else {
                CronTrigger trigger = TriggerBuilder.newTrigger()
                        .withIdentity(triggerKey)
                        .forJob(jobKey)
                        .withDescription("commonbase scheduler cron trigger for " + taskCode)
                        .withSchedule(cronSchedule(definition))
                        .build();

                if (scheduler.checkExists(jobKey)) {
                    if (scheduler.checkExists(triggerKey)) {
                        scheduler.rescheduleJob(triggerKey, trigger);
                    } else {
                        scheduler.scheduleJob(trigger);
                    }
                } else {
                    JobDetail job = JobBuilder.newJob(SchedulerQuartzJob.class)
                            .withIdentity(jobKey)
                            .withDescription("commonbase scheduler job for " + taskCode)
                            .usingJobData(SchedulerQuartzJob.TASK_CODE, taskCode)
                            .build();
                    scheduler.scheduleJob(job, trigger);
                }
                if (desiredPaused) {
                    scheduler.pauseTrigger(triggerKey);
                }
            }
        } catch (SchedulerException | ParseException | RuntimeException exception) {
            throw new SchedulerBackendException("failed to schedule task " + taskCode, exception);
        }
        return state(taskCode).orElseGet(() -> ScheduleState.unscheduled(taskCode));
    }

    @Override
    public void cancel(String taskCode) {
        try {
            scheduler.deleteJob(jobKey(taskCode));
        } catch (SchedulerException exception) {
            throw new SchedulerBackendException("failed to cancel task " + taskCode, exception);
        }
    }

    @Override
    public ScheduleState pause(String taskCode) {
        try {
            TriggerKey triggerKey = triggerKey(taskCode);
            if (scheduler.checkExists(triggerKey)) {
                scheduler.pauseTrigger(triggerKey);
            }
        } catch (SchedulerException exception) {
            throw new SchedulerBackendException("failed to pause task " + taskCode, exception);
        }
        return state(taskCode).orElseGet(() -> ScheduleState.unscheduled(taskCode));
    }

    @Override
    public ScheduleState resume(String taskCode) {
        try {
            TriggerKey triggerKey = triggerKey(taskCode);
            if (scheduler.checkExists(triggerKey)) {
                scheduler.resumeTrigger(triggerKey);
            }
        } catch (SchedulerException exception) {
            throw new SchedulerBackendException("failed to resume task " + taskCode, exception);
        }
        return state(taskCode).orElseGet(() -> ScheduleState.unscheduled(taskCode));
    }

    @Override
    public Optional<ScheduleState> state(String taskCode) {
        try {
            TriggerKey triggerKey = triggerKey(taskCode);
            if (!scheduler.checkExists(triggerKey)) {
                return Optional.empty();
            }
            Trigger trigger = scheduler.getTrigger(triggerKey);
            TriggerState triggerState = scheduler.getTriggerState(triggerKey);
            boolean paused = triggerState == TriggerState.PAUSED;
            Instant nextFireTime = !paused && trigger != null && trigger.getNextFireTime() != null
                    ? trigger.getNextFireTime().toInstant()
                    : null;
            return Optional.of(ScheduleState.scheduled(taskCode, paused, nextFireTime));
        } catch (SchedulerException exception) {
            throw new SchedulerBackendException("failed to read state of task " + taskCode, exception);
        }
    }

    @Override
    public void reconcile(Collection<TaskDefinition> definitions) {
        Set<String> enabledCodes = new HashSet<>();
        for (TaskDefinition definition : definitions) {
            if (definition.enabled()) {
                // Keep the code protected from orphan cleanup even when its
                // schedule failed, so an existing trigger is not deleted.
                enabledCodes.add(definition.code());
                try {
                    schedule(definition);
                } catch (RuntimeException exception) {
                    log.error("Failed to reconcile task {}; continuing with remaining tasks",
                            definition.code(), exception);
                }
            } else {
                try {
                    cancel(definition.code());
                } catch (RuntimeException exception) {
                    log.error("Failed to cancel disabled/deleted task {}; continuing with remaining tasks",
                            definition.code(), exception);
                }
            }
        }
        try {
            for (JobKey jobKey : scheduler.getJobKeys(GroupMatcher.jobGroupEquals(JOB_GROUP))) {
                if (!enabledCodes.contains(jobKey.getName())) {
                    scheduler.deleteJob(jobKey);
                }
            }
        } catch (SchedulerException exception) {
            log.error("Failed to remove orphan Quartz jobs; the next reconciliation pass will retry",
                    exception);
        }
    }

    private CronScheduleBuilder cronSchedule(TaskDefinition definition) throws ParseException {
        CronScheduleBuilder builder = CronScheduleBuilder
                .cronSchedule(definition.cronExpression())
                .inTimeZone(TimeZone.getTimeZone(ZoneId.of(definition.timezone())));
        if (definition.misfirePolicy() == MisfirePolicy.FIRE_ONCE_NOW) {
            return builder.withMisfireHandlingInstructionFireAndProceed();
        }
        return builder.withMisfireHandlingInstructionDoNothing();
    }

    private static boolean matches(Trigger trigger, TaskDefinition definition) {
        if (!(trigger instanceof CronTrigger cronTrigger)) {
            return false;
        }
        if (!definition.cronExpression().equals(cronTrigger.getCronExpression())) {
            return false;
        }
        ZoneId definitionZone = ZoneId.of(definition.timezone());
        if (!definitionZone.equals(cronTrigger.getTimeZone().toZoneId())) {
            return false;
        }
        int expectedMisfire = definition.misfirePolicy() == MisfirePolicy.FIRE_ONCE_NOW
                ? CronTrigger.MISFIRE_INSTRUCTION_FIRE_ONCE_NOW
                : CronTrigger.MISFIRE_INSTRUCTION_DO_NOTHING;
        return cronTrigger.getMisfireInstruction() == expectedMisfire;
    }

    private static JobKey jobKey(String taskCode) {
        return JobKey.jobKey(taskCode, JOB_GROUP);
    }

    private static TriggerKey triggerKey(String taskCode) {
        return TriggerKey.triggerKey(taskCode, JOB_GROUP);
    }
}
