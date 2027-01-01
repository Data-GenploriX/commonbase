package io.github.datagenplorix.commonbase.scheduler.handler;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;

/**
 * Built-in demo handler that logs its parameters and succeeds.
 */
@Component
public class DemoEchoTaskHandler implements TaskHandler {

    public static final String TYPE = "demo.echo";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String description() {
        return "回显任务参数并成功结束（演示）";
    }

    @Override
    public void execute(TaskContext context) {
        context.logger().info("demo.echo params=" + context.params()
                + " runId=" + context.runId()
                + " attempt=" + context.attempt()
                + " idempotencyKey=" + context.idempotencyKey());
        context.logger().info("demo.echo completed");
    }
}
