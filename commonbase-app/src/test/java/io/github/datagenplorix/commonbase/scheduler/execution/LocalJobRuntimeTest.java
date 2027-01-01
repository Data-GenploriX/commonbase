package io.github.datagenplorix.commonbase.scheduler.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;
import io.github.datagenplorix.commonbase.scheduler.api.TaskLogger;
import io.github.datagenplorix.commonbase.scheduler.api.TaskTimeoutException;

/**
 * Unit tests for the local execution runtime: context propagation, exception
 * propagation, timeout interruption and timeout/cancel flags.
 */
class LocalJobRuntimeTest {

    private final LocalJobRuntime runtime = new LocalJobRuntime();

    @Test
    void executesHandlerAndExposesContext() throws Exception {
        CapturingLogger logger = new CapturingLogger();
        UUID runId = UUID.randomUUID();
        TaskContext context = new DefaultTaskContext(
                runId, "demo.echo", 2, "key-1", Map.of("message", "hi"), 30, logger);
        AtomicBoolean executed = new AtomicBoolean(false);

        runtime.execute(handler(taskContext -> {
            assertThat(taskContext.runId()).isEqualTo(runId);
            assertThat(taskContext.taskCode()).isEqualTo("demo.echo");
            assertThat(taskContext.attempt()).isEqualTo(2);
            assertThat(taskContext.idempotencyKey()).isEqualTo("key-1");
            assertThat(taskContext.params()).containsEntry("message", "hi");
            assertThat(taskContext.timeoutSeconds()).isEqualTo(30);
            assertThat(taskContext.isCancelled()).isFalse();
            assertThat(taskContext.isTimedOut()).isFalse();
            taskContext.logger().info("ran");
            executed.set(true);
        }), context);

        assertThat(executed).isTrue();
        assertThat(logger.messages).containsExactly("INFO:ran");
    }

    @Test
    void propagatesHandlerExceptions() {
        TaskContext context = new DefaultTaskContext(
                UUID.randomUUID(), "demo.fail", 1, "key", Map.of(), null, new CapturingLogger());
        assertThatThrownBy(() -> runtime.execute(handler(taskContext -> {
            throw new IllegalStateException("boom");
        }), context))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");
    }

    @Test
    void propagatesCheckedExceptions() {
        TaskContext context = new DefaultTaskContext(
                UUID.randomUUID(), "demo.io", 1, "key", Map.of(), null, new CapturingLogger());
        assertThatThrownBy(() -> runtime.execute(handler(taskContext -> {
            throw new IOException("disk unavailable");
        }), context))
                .isInstanceOf(IOException.class)
                .hasMessage("disk unavailable");
    }

    @Test
    void completesWithinTimeoutWithoutTimedOutFlag() throws Exception {
        TaskContext context = new DefaultTaskContext(
                UUID.randomUUID(), "demo.echo", 1, "key", Map.of(), 5, new CapturingLogger());
        runtime.execute(handler(taskContext -> {
        }), context);
        assertThat(context.isTimedOut()).isFalse();
        assertThat(context.isCancelled()).isFalse();
    }

    @Test
    void timesOutInterruptsHandlerAndMarksContext() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        TaskContext context = new DefaultTaskContext(
                UUID.randomUUID(), "demo.slow", 1, "key", Map.of(), 1, new CapturingLogger());

        assertThatThrownBy(() -> runtime.execute(handler(taskContext -> {
            try {
                Thread.sleep(30_000L);
            } catch (InterruptedException exception) {
                interrupted.countDown();
                throw exception;
            }
        }), context))
                .isInstanceOf(TaskTimeoutException.class)
                .hasMessageContaining("timed out after 1s");

        assertThat(context.isTimedOut()).isTrue();
        assertThat(context.isCancelled()).isFalse();
        assertThat(interrupted.await(3, TimeUnit.SECONDS))
                .as("handler thread was interrupted on timeout")
                .isTrue();
    }

    @Test
    void reportsStuckHandlerWhenInterruptIsIgnoredAndGraceExpires() throws Exception {
        LocalJobRuntime shortGraceRuntime = new LocalJobRuntime(100L);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        TaskContext context = new DefaultTaskContext(
                UUID.randomUUID(), "demo.stubborn", 1, "key", Map.of(), 1, new CapturingLogger());

        assertThatThrownBy(() -> shortGraceRuntime.execute(handler(taskContext -> {
            started.countDown();
            try {
                Thread.sleep(1500L);
            } catch (InterruptedException ignored) {
                // Deliberately ignore the first interrupt and keep running
                // beyond the grace period.
                try {
                    Thread.sleep(600L);
                } catch (InterruptedException ignoredAgain) {
                    // exit
                }
            }
            finished.countDown();
        }), context))
                .isInstanceOf(TaskHandlerStuckException.class)
                .hasMessageContaining("timed out after 1s")
                .hasMessageContaining("did not stop within 100ms");

        assertThat(context.isTimedOut()).isTrue();
        assertThat(context.isCancelled()).isFalse();
        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(finished.await(3, TimeUnit.SECONDS))
                .as("stubborn handler eventually exits on its own")
                .isTrue();
    }

    private static final class CapturingLogger implements TaskLogger {

        private final List<String> messages = new CopyOnWriteArrayList<>();

        @Override
        public void debug(String message) {
            messages.add("DEBUG:" + message);
        }

        @Override
        public void info(String message) {
            messages.add("INFO:" + message);
        }

        @Override
        public void warn(String message) {
            messages.add("WARN:" + message);
        }

        @Override
        public void error(String message) {
            messages.add("ERROR:" + message);
        }
    }

    private static TaskHandler handler(TaskBody body) {
        return new TaskHandler() {
            @Override
            public String type() {
                return "test.handler";
            }

            @Override
            public String description() {
                return "test handler";
            }

            @Override
            public void execute(TaskContext context) throws Exception {
                body.run(context);
            }
        };
    }

    @FunctionalInterface
    private interface TaskBody {

        void run(TaskContext context) throws Exception;
    }
}
