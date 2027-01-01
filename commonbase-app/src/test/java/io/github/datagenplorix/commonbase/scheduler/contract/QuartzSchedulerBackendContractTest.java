package io.github.datagenplorix.commonbase.scheduler.contract;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.scheduler.SchedulerIntegrationTest;

/**
 * Runs the shared backend contract against the default Quartz scheduler.
 */
@SchedulerIntegrationTest
class QuartzSchedulerBackendContractTest extends SchedulerBackendContractTest {

    @Test
    void usesQuartzBackend() {
        assertThat(backend.name()).isEqualTo("quartz");
    }
}
