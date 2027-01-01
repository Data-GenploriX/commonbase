package io.github.datagenplorix.commonbase.scheduler.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.quartz.autoconfigure.QuartzAutoConfiguration;
import org.springframework.boot.quartz.autoconfigure.QuartzProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.quartz.SchedulerFactoryBean;

/**
 * H1: Spring context tests proving the guard sees Boot's bound Quartz
 * properties, fails fast on clustering, and does not affect non-clustered or
 * no-Quartz contexts.
 *
 * <p>The lightweight Quartz contexts use the in-memory {@code RAMJobStore},
 * which has no {@code isClustered} property (that flag belongs to the JDBC
 * JobStore and is rejected by {@code StdSchedulerFactory} even when
 * {@code false}). Explicit {@code isClustered=false} acceptance and
 * {@code instanceId=AUTO} handling are therefore pinned by
 * {@link QuartzSingleNodeGuardTest}; the context test below keeps
 * {@code instanceId=AUTO} without {@code isClustered} to verify the real Boot
 * property binding and guard startup path.</p>
 */
class QuartzSingleNodeGuardContextTest {

    private static final String SCHEDULER_NAME = "commonbase-single-node-guard-test";

    private final ApplicationContextRunner quartzContext = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(QuartzAutoConfiguration.class))
            .withUserConfiguration(QuartzSingleNodeGuard.class)
            .withPropertyValues(
                    "spring.quartz.job-store-type=memory",
                    "spring.quartz.auto-startup=false",
                    "spring.quartz.scheduler-name=" + SCHEDULER_NAME);

    @Test
    void startsQuartzWithAutoInstanceId() {
        // RAMJobStore rejects the JDBC-only org.quartz.jobStore.isClustered
        // property even when false; explicit isClustered=false + AUTO is
        // covered by QuartzSingleNodeGuardTest.allowsExplicitFalseAndAutoInstanceId.
        quartzContext.withPropertyValues(
                        "spring.quartz.properties.org.quartz.scheduler.instanceId=AUTO")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(QuartzSingleNodeGuard.class);
                    assertThat(context).hasSingleBean(QuartzProperties.class);
                    assertThat(context.getBean(QuartzProperties.class).getProperties())
                            .containsEntry("org.quartz.scheduler.instanceId", "AUTO");
                    assertThat(context.getBean(SchedulerFactoryBean.class).isAutoStartup()).isFalse();
                });
    }

    @Test
    void startsQuartzWhenClusteredFlagIsAbsent() {
        quartzContext.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(QuartzSingleNodeGuard.class);
        });
    }

    @Test
    void failsFastWhenClusteredIsEnabledThroughSpringQuartzProperties() {
        // The guard must fail before Quartz configures its job store. With a
        // RAMJobStore, isClustered=true would otherwise also fail in
        // StdSchedulerFactory ("No setter for property 'isClustered'"); the
        // stack-trace assertions below pin the failure to the guard's
        // actionable message rather than that incidental RAMJobStore error.
        quartzContext.withPropertyValues(
                        "spring.quartz.properties.org.quartz.jobStore.isClustered=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure()
                            .hasStackTraceContaining("single scheduler node")
                            .hasStackTraceContaining(
                                    "spring.quartz.properties.org.quartz.jobStore.isClustered")
                            .hasStackTraceContaining(
                                    "Set 'org.quartz.jobStore.isClustered' to false");
                });
    }

    @Test
    void guardIsNoOpWithoutQuartzAutoConfiguration() {
        // Emulates the fake scheduler backend / contexts that exclude
        // QuartzAutoConfiguration: no Quartz scheduler exists, so even a
        // leftover clustering property must not fail startup.
        new ApplicationContextRunner()
                .withUserConfiguration(QuartzSingleNodeGuard.class)
                .withPropertyValues(
                        "spring.quartz.auto-startup=false",
                        "spring.quartz.properties.org.quartz.jobStore.isClustered=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(QuartzProperties.class);
                });
    }
}
