package io.github.datagenplorix.commonbase.scheduler.fake;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunCoordinator;

/**
 * Registers the in-memory fake scheduler backend for contract tests.
 */
@TestConfiguration
public class FakeSchedulerBackendConfig {

    @Bean
    public SchedulerBackend fakeSchedulerBackend(TaskRunCoordinator coordinator) {
        return new FakeSchedulerBackend(coordinator);
    }
}
