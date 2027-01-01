package io.github.datagenplorix.commonbase.scheduler.config;

import org.springframework.scheduling.quartz.SchedulerFactoryBean;

/**
 * Shared state between {@link QuartzStartupConfiguration} and
 * {@code SchedulerStartupRecovery}.
 *
 * <p>It records whether Quartz's own auto-startup was deferred so that startup
 * recovery can run first. Only when the auto-start was actually deferred does
 * recovery start the scheduler; an explicit
 * {@code spring.quartz.auto-startup=false} or a context without a Quartz
 * scheduler (for example the in-memory fake backend tests) keeps its original
 * semantics.</p>
 *
 * <p>Once recovery has started the scheduler, the factory's auto-startup flag
 * is restored. Spring Framework 7's test context lifecycle pauses and
 * restarts cached contexts; a later restart only restarts lifecycle beans that
 * have auto-startup enabled. Keeping the flag disabled would leave Quartz in
 * standby after a context restart even though recovery already completed.</p>
 */
public class QuartzStartupDeferral {

    private volatile boolean deferred;
    private volatile SchedulerFactoryBean schedulerFactory;

    /**
     * Marks that Quartz would have auto-started during context refresh but was
     * deferred to startup recovery.
     */
    public void markDeferred() {
        this.deferred = true;
    }

    /**
     * Records the deferred factory so auto-startup can be restored after
     * recovery has started Quartz.
     */
    public void markDeferred(SchedulerFactoryBean schedulerFactory) {
        this.schedulerFactory = schedulerFactory;
        this.deferred = true;
    }

    /**
     * Whether startup recovery is responsible for starting Quartz.
     */
    public boolean isDeferred() {
        return deferred;
    }

    /**
     * Restores the factory's auto-startup flag after recovery has started
     * Quartz, so subsequent context restarts start the scheduler through
     * Spring's lifecycle. No-op when auto-startup was never deferred (for
     * example an explicit {@code spring.quartz.auto-startup=false}).
     */
    public void enableAutoStartupAfterRecovery() {
        SchedulerFactoryBean factory = this.schedulerFactory;
        if (factory != null) {
            factory.setAutoStartup(true);
        }
    }
}
