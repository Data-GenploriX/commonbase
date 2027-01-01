package io.github.datagenplorix.commonbase.scheduler.execution;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.JobRuntime;
import io.github.datagenplorix.commonbase.scheduler.api.TaskCancelledException;
import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;
import io.github.datagenplorix.commonbase.scheduler.api.TaskTimeoutException;

/**
 * Default execution runtime: invokes the handler in-process on a virtual
 * thread. When the task declares a timeout the attempt is interrupted and
 * fails with {@link TaskTimeoutException}.
 */
@Component
public class LocalJobRuntime implements JobRuntime {

    private static final Logger log = LoggerFactory.getLogger(LocalJobRuntime.class);

    private final long interruptGraceMillis;

    public LocalJobRuntime() {
        this(2000L);
    }

    @Autowired
    public LocalJobRuntime(
            @Value("${commonbase.scheduler.timeout-grace-millis:2000}") long interruptGraceMillis) {
        this.interruptGraceMillis = Math.max(0L, interruptGraceMillis);
    }

    @Override
    public String name() {
        return "local";
    }

    @Override
    public void execute(TaskHandler handler, TaskContext context) throws Exception {
        Objects.requireNonNull(handler, "handler must not be null");
        Integer timeoutSeconds = context.timeoutSeconds();
        if (timeoutSeconds == null) {
            handler.execute(context);
            return;
        }
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("timeoutSeconds must be greater than 0");
        }

        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = Thread.ofVirtual()
                .name("scheduler-task-" + context.taskCode() + "-" + context.runId())
                .unstarted(() -> {
                    try {
                        handler.execute(context);
                    } catch (Throwable throwable) {
                        failure.set(throwable);
                    }
                });
        worker.start();
        try {
            worker.join(Duration.ofSeconds(timeoutSeconds).toMillis());
            if (worker.isAlive()) {
                if (context instanceof MutableTaskContext mutable) {
                    mutable.markTimedOut();
                }
                worker.interrupt();
                worker.join(interruptGraceMillis);
                if (worker.isAlive()) {
                    log.warn("Task {} run {} attempt {} timed out after {}s and handler did not stop within {}ms; "
                                    + "suppressing retry to avoid overlapping attempts",
                            context.taskCode(), context.runId(), context.attempt(), timeoutSeconds,
                            interruptGraceMillis);
                    throw new TaskHandlerStuckException("task timed out after " + timeoutSeconds
                            + "s and handler did not stop within " + interruptGraceMillis + "ms");
                }
                log.warn("Task {} run {} attempt {} timed out after {}s",
                        context.taskCode(), context.runId(), context.attempt(), timeoutSeconds);
                throw new TaskTimeoutException("task timed out after " + timeoutSeconds + "s");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            if (context instanceof MutableTaskContext mutable) {
                mutable.markCancelled();
            }
            worker.interrupt();
            throw new TaskCancelledException("task execution was interrupted", exception);
        }

        Throwable error = failure.get();
        if (error == null) {
            return;
        }
        if (error instanceof Exception exception) {
            throw exception;
        }
        if (error instanceof Error errorType) {
            throw errorType;
        }
        throw new IllegalStateException(error);
    }
}
