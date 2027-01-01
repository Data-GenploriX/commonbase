package io.github.datagenplorix.commonbase.scheduler;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.quartz.Scheduler;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.scheduling.quartz.SchedulerFactoryBean;

import io.github.datagenplorix.commonbase.scheduler.backend.SchedulerStartupRecovery;
import io.github.datagenplorix.commonbase.scheduler.config.QuartzStartupDeferral;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunStore;
import io.github.datagenplorix.commonbase.scheduler.service.SchedulerReconciliationService;

/**
 * H6: startup recovery must finish before Quartz is allowed to acquire
 * triggers. These tests pin the call order of the startup entry point; the
 * real-Quartz counterpart lives in {@link SchedulerStartupOrderIntegrationTest}.
 */
class SchedulerStartupRecoveryOrderingTest {

    private final SchedulerReconciliationService reconciliation =
            mock(SchedulerReconciliationService.class);
    private final TaskRunStore runStore = mock(TaskRunStore.class);
    private final TaskRunExecutor runExecutor = mock(TaskRunExecutor.class);
    private final Scheduler quartzScheduler = mock(Scheduler.class);
    private final QuartzStartupDeferral deferral = new QuartzStartupDeferral();

    @Test
    void interruptedAndQueuedRunsAreRecoveredBeforeQuartzStarts() throws Exception {
        deferral.markDeferred();
        UUID runId = UUID.randomUUID();
        when(runStore.failInterruptedRunningRuns(any(Instant.class))).thenReturn(2);
        when(runStore.recoverQueuedRuns(any(Instant.class)))
                .thenReturn(List.of(new TaskRunStore.RecoveryDispatch(runId, true)));
        when(quartzScheduler.isInStandbyMode()).thenReturn(true);

        recovery().run(args());

        InOrder order = Mockito.inOrder(reconciliation, runStore, runExecutor, quartzScheduler);
        order.verify(reconciliation).reconcile();
        order.verify(runStore).failInterruptedRunningRuns(any(Instant.class));
        order.verify(runStore).recoverQueuedRuns(any(Instant.class));
        order.verify(runExecutor).submitRecovery(runId, true);
        order.verify(quartzScheduler).isInStandbyMode();
        order.verify(quartzScheduler).start();
    }

    @Test
    void quartzIsStartedEvenWhenRunRecoveryFails() throws Exception {
        deferral.markDeferred();
        when(runStore.failInterruptedRunningRuns(any(Instant.class)))
                .thenThrow(new IllegalStateException("database unavailable"));
        when(quartzScheduler.isInStandbyMode()).thenReturn(true);

        recovery().run(args());

        verify(runStore).failInterruptedRunningRuns(any(Instant.class));
        verify(runStore, never()).recoverQueuedRuns(any(Instant.class));
        verify(runExecutor, never()).submitRecovery(any(), anyBoolean());
        verify(quartzScheduler).start();
    }

    @Test
    void schedulerIsNotStartedWhenAutoStartupWasNotDeferred() throws Exception {
        // For example spring.quartz.auto-startup=false, or no Quartz scheduler
        // in the context: the deferral flag stays unset and recovery must not
        // override the operator's choice.
        when(runStore.failInterruptedRunningRuns(any(Instant.class))).thenReturn(0);
        when(runStore.recoverQueuedRuns(any(Instant.class))).thenReturn(List.of());

        recovery().run(args());

        verify(reconciliation).reconcile();
        verify(runStore).failInterruptedRunningRuns(any(Instant.class));
        verify(runStore).recoverQueuedRuns(any(Instant.class));
        verify(quartzScheduler, never()).start();
    }

    @Test
    void alreadyRunningSchedulerIsNotStartedAgain() throws Exception {
        deferral.markDeferred();
        when(runStore.failInterruptedRunningRuns(any(Instant.class))).thenReturn(0);
        when(runStore.recoverQueuedRuns(any(Instant.class))).thenReturn(List.of());
        when(quartzScheduler.isInStandbyMode()).thenReturn(false);

        recovery().run(args());

        verify(quartzScheduler).isInStandbyMode();
        verify(quartzScheduler, never()).start();
    }

    @Test
    void recoveryRestoresAutoStartupForLaterContextRestarts() throws Exception {
        SchedulerFactoryBean schedulerFactory = mock(SchedulerFactoryBean.class);
        deferral.markDeferred(schedulerFactory);
        when(runStore.failInterruptedRunningRuns(any(Instant.class))).thenReturn(0);
        when(runStore.recoverQueuedRuns(any(Instant.class))).thenReturn(List.of());
        when(quartzScheduler.isInStandbyMode()).thenReturn(true);

        recovery().run(args());

        InOrder order = Mockito.inOrder(quartzScheduler, schedulerFactory);
        order.verify(quartzScheduler).start();
        order.verify(schedulerFactory).setAutoStartup(true);
    }

    @Test
    void recoveryStillRunsWithoutAQuartzScheduler() {
        when(runStore.failInterruptedRunningRuns(any(Instant.class))).thenReturn(1);
        when(runStore.recoverQueuedRuns(any(Instant.class))).thenReturn(List.of());
        SchedulerStartupRecovery withoutQuartz = new SchedulerStartupRecovery(
                reconciliation, runStore, runExecutor, null, new QuartzStartupDeferral());

        withoutQuartz.run(args());

        verify(reconciliation).reconcile();
        verify(runStore).failInterruptedRunningRuns(any(Instant.class));
        verify(runStore).recoverQueuedRuns(any(Instant.class));
    }

    private SchedulerStartupRecovery recovery() {
        return new SchedulerStartupRecovery(
                reconciliation, runStore, runExecutor, quartzScheduler, deferral);
    }

    private static DefaultApplicationArguments args() {
        return new DefaultApplicationArguments(new String[0]);
    }
}
