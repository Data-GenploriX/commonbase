package io.github.datagenplorix.commonbase.scheduler.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables Spring's scheduled task support for the scheduler module's periodic
 * reconciliation.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulerSchedulingConfiguration {
}
