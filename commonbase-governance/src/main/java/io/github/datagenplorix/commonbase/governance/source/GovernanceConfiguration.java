package io.github.datagenplorix.commonbase.governance.source;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the governance module configuration properties.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GovernanceProperties.class)
public class GovernanceConfiguration {
}
