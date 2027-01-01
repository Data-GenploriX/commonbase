package io.github.datagenplorix.commonbase.scheduler.execution;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.timeout;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.handler.TaskHandlerRegistry;

/**
 * Verifies that a timeout whose handler ignores interruption is executed by
 * the real {@link LocalJobRuntime} with a short grace period, and that
 * {@link TaskRunExecutor} fails the run without scheduling a retry (otherwise
 * the retry could overlap the still-running handler).
 */
class TaskRunExecutorStuckHandlerTest {

    @Test
    void stuckHandlerFailureSuppressesRetry() throws Exception {
        TaskRunStore runStore = mock(TaskRunStore.class);
        TaskHandlerRegistry registry = mock(TaskHandlerRegistry.class);
        TaskRunLogService logService = mock(TaskRunLogService.class);
        LocalJobRuntime runtime = new LocalJobRuntime(100L);
        TaskRunExecutor executor = new TaskRunExecutor(runStore, registry, runtime, logService);

        UUID runId = UUID.randomUUID();
        TaskDefinition definition = new TaskDefinition(
                "stuck-task",
                "Stuck",
                "test.stubborn",
                "0 15 10 * * ?",
                "Asia/Shanghai",
                Map.of(),
                true,
                1,
                3,
                0,
                ConcurrencyPolicy.DISALLOW,
                MisfirePolicy.DO_NOTHING);
        TaskRun run = new TaskRun(
                1L,
                runId,
                "stuck-task",
                TriggerType.MANUAL,
                TaskStatus.QUEUED,
                1,
                "key-1",
                null,
                null,
                null,
                null,
                Instant.now());
        TaskHandler handler = new TaskHandler() {
            @Override
            public String type() {
                return "test.stubborn";
            }

            @Override
            public String description() {
                return "ignores the first interrupt";
            }

            @Override
            public void execute(TaskContext context) {
                try {
                    Thread.sleep(1500L);
                } catch (InterruptedException ignored) {
                    try {
                        Thread.sleep(500L);
                    } catch (InterruptedException ignoredAgain) {
                        // exit
                    }
                }
            }
        };

        when(runStore.beginAttempt(runId, false))
                .thenReturn(new TaskRunStore.AttemptStart(run, definition));
        when(registry.find("test.stubborn")).thenReturn(Optional.of(handler));
        when(runStore.finishFailure(eq(runId), eq(1), anyString(), eq(false)))
                .thenReturn(new TaskRunStore.FailureResult(TaskRunStore.FailureResult.Outcome.FAILED, 0));

        try {
            executor.submitInitial(runId);
            verify(runStore, timeout(5000)).finishFailure(
                    eq(runId),
                    eq(1),
                    argThat(message -> message != null && message.contains("did not stop")),
                    eq(false));

            Thread.sleep(700L);
            verify(runStore, times(1)).finishFailure(eq(runId), eq(1), anyString(), anyBoolean());
            verify(runStore, never()).finishFailure(eq(runId), eq(1), anyString(), eq(true));
            verify(runStore, never()).beginAttempt(runId, true);
            verify(runStore, never()).finishSuccess(eq(runId), anyInt());
        } finally {
            executor.shutdown();
        }
    }
}
