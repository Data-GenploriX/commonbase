package io.github.datagenplorix.commonbase.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.boot.quartz.autoconfigure.SchedulerFactoryBeanCustomizer;
import org.springframework.scheduling.quartz.SchedulerFactoryBean;

import io.github.datagenplorix.commonbase.scheduler.config.QuartzStartupConfiguration;
import io.github.datagenplorix.commonbase.scheduler.config.QuartzStartupDeferral;

/**
 * H6: the customizer disables Quartz's SmartLifecycle auto-startup (so it
 * cannot fire triggers before ApplicationRunner recovery) and records that
 * recovery owns the explicit start.
 */
class QuartzStartupConfigurationTest {

    private final QuartzStartupConfiguration configuration = new QuartzStartupConfiguration();

    @Test
    void defersAutoStartupAndRecordsThatRecoveryMustStartQuartz() {
        QuartzStartupDeferral deferral = new QuartzStartupDeferral();
        SchedulerFactoryBean schedulerFactory = mock(SchedulerFactoryBean.class);
        when(schedulerFactory.isAutoStartup()).thenReturn(true);

        SchedulerFactoryBeanCustomizer customizer =
                configuration.deferQuartzStartupUntilRecovery(deferral);
        customizer.customize(schedulerFactory);

        verify(schedulerFactory).setAutoStartup(false);
        assertThat(deferral.isDeferred()).isTrue();
    }

    @Test
    void explicitAutoStartupFalseIsLeftUntouched() {
        QuartzStartupDeferral deferral = new QuartzStartupDeferral();
        SchedulerFactoryBean schedulerFactory = mock(SchedulerFactoryBean.class);
        when(schedulerFactory.isAutoStartup()).thenReturn(false);

        SchedulerFactoryBeanCustomizer customizer =
                configuration.deferQuartzStartupUntilRecovery(deferral);
        customizer.customize(schedulerFactory);

        verify(schedulerFactory, never()).setAutoStartup(anyBoolean());
        assertThat(deferral.isDeferred()).isFalse();
    }
}
