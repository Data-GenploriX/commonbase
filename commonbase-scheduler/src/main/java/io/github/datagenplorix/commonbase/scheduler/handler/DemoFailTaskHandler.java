package io.github.datagenplorix.commonbase.scheduler.handler;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;

/**
 * Built-in demo handler that always fails, used to verify failure handling and
 * retries.
 */
@Component
public class DemoFailTaskHandler implements TaskHandler {

    public static final String TYPE = "demo.fail";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String description() {
        return "始终抛出异常，用于验证失败与重试（演示）";
    }

    @Override
    public void execute(TaskContext context) {
        context.logger().warn("demo.fail attempt=" + context.attempt() + " will throw");
        throw new IllegalStateException("demo.fail simulated failure (attempt=" + context.attempt() + ")");
    }
}
