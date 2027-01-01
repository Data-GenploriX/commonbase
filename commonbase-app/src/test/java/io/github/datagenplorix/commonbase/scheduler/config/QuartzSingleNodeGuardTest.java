package io.github.datagenplorix.commonbase.scheduler.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * H1: pure validation tests for the v1 single-node Quartz guard.
 */
class QuartzSingleNodeGuardTest {

    @Test
    void rejectsClusteredQuartzConfigurationWithActionableMessage() {
        assertThatThrownBy(() -> QuartzSingleNodeGuard.validate(Map.of(
                "org.quartz.jobStore.isClustered", "true")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("single scheduler node")
                .hasMessageContaining("spring.quartz.properties.org.quartz.jobStore.isClustered")
                .hasMessageContaining("Set 'org.quartz.jobStore.isClustered' to false")
                .hasMessageContaining("run exactly one application instance");
    }

    @Test
    void rejectsClusteredValueCaseInsensitivelyAndTrimmed() {
        assertThatThrownBy(() -> QuartzSingleNodeGuard.validate(Map.of(
                " org.quartz.jobStore.isClustered ", " TRUE ")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("single scheduler node");
    }

    @Test
    void rejectsClusteredKeyCaseInsensitively() {
        assertThatThrownBy(() -> QuartzSingleNodeGuard.validate(Map.of(
                "ORG.QUARTZ.JOBSTORE.ISCLUSTERED", "true")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("single scheduler node");
    }

    @Test
    void allowsExplicitFalseAndAutoInstanceId() {
        assertThatCode(() -> QuartzSingleNodeGuard.validate(Map.of(
                "org.quartz.jobStore.isClustered", "false",
                "org.quartz.scheduler.instanceId", "AUTO")))
                .doesNotThrowAnyException();
    }

    @Test
    void allowsAutoInstanceIdWhenClusteredFlagIsAbsent() {
        assertThatCode(() -> QuartzSingleNodeGuard.validate(Map.of(
                "org.quartz.scheduler.instanceId", "AUTO")))
                .doesNotThrowAnyException();
    }

    @Test
    void allowsFixedInstanceIdWithoutClustering() {
        assertThatCode(() -> QuartzSingleNodeGuard.validate(Map.of(
                "org.quartz.scheduler.instanceId", "commonbase-node-1")))
                .doesNotThrowAnyException();
    }

    @Test
    void allowsEmptyOrMissingProperties() {
        assertThatCode(() -> QuartzSingleNodeGuard.validate(null)).doesNotThrowAnyException();
        assertThatCode(() -> QuartzSingleNodeGuard.validate(Map.of())).doesNotThrowAnyException();
    }

    @Test
    void ignoresUnrelatedQuartzProperties() {
        Map<String, String> properties = new HashMap<>();
        properties.put("org.quartz.jobStore.isClustered", "false");
        properties.put("org.quartz.jobStore.acquireTriggersWithinLock", "true");
        properties.put("org.quartz.jobStore.tablePrefix", "QRTZ_");
        properties.put("org.quartz.scheduler.instanceId", "AUTO");
        assertThatCode(() -> QuartzSingleNodeGuard.validate(properties)).doesNotThrowAnyException();
    }
}
