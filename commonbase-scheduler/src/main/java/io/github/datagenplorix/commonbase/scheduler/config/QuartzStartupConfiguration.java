package io.github.datagenplorix.commonbase.scheduler.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.quartz.autoconfigure.SchedulerFactoryBeanCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Defers Quartz's auto-start until {@code SchedulerStartupRecovery} has
 * finished reconciling schedules and recovering runs left behind by a
 * previous process.
 *
 * <p>{@code SchedulerFactoryBean} is a {@code SmartLifecycle} and would
 * otherwise be started during context refresh, i.e. before any
 * {@code ApplicationRunner} runs. Triggers that became due or misfired in the
 * restart window would then fire while stale {@code RUNNING} rows still exist;
 * a {@code DISALLOW} task would silently skip that firing and a one-shot
 * {@code FIRE_ONCE_NOW} trigger could be lost for good. The customizer turns
 * the automatic start off and records the deferral; the recovery runner does
 * its work first and then starts the scheduler explicitly.</p>
 *
 * <p>The deferral only applies to the Quartz backend, and only when Quartz
 * would have auto-started: an explicit
 * {@code spring.quartz.auto-startup=false} is left untouched.</p>
 */
@Configuration(proxyBeanMethods = false)
public class QuartzStartupConfiguration {

    @Bean
    public QuartzStartupDeferral quartzStartupDeferral() {
        return new QuartzStartupDeferral();
    }

    @Bean
    @ConditionalOnProperty(name = "commonbase.scheduler.backend", havingValue = "quartz", matchIfMissing = true)
    public SchedulerFactoryBeanCustomizer deferQuartzStartupUntilRecovery(QuartzStartupDeferral deferral) {
        return schedulerFactory -> {
            if (schedulerFactory.isAutoStartup()) {
                deferral.markDeferred(schedulerFactory);
                schedulerFactory.setAutoStartup(false);
            }
        };
    }
}
