package io.github.datagenplorix.commonbase.scheduler.backend;

import java.time.Instant;
import java.util.Date;

import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunCoordinator;

/**
 * Thin Quartz adapter: turns one trigger firing into a CRON run through the
 * shared {@link TaskRunCoordinator}. All business semantics live outside
 * Quartz.
 */
@DisallowConcurrentExecution
public class SchedulerQuartzJob implements Job {

    public static final String TASK_CODE = "taskCode";

    @Autowired
    private TaskRunCoordinator coordinator;

    @Override
    public void execute(JobExecutionContext context) throws JobExecutionException {
        String taskCode = context.getMergedJobDataMap().getString(TASK_CODE);
        if (taskCode == null || taskCode.isBlank()) {
            return;
        }
        Date scheduledFireTime = context.getScheduledFireTime();
        Instant fireTime = scheduledFireTime == null ? Instant.now() : scheduledFireTime.toInstant();
        try {
            coordinator.fireScheduled(taskCode, fireTime);
        } catch (RuntimeException exception) {
            JobExecutionException failure =
                    new JobExecutionException("failed to handle firing for task " + taskCode, exception);
            failure.setRefireImmediately(false);
            throw failure;
        }
    }
}
