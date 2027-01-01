package io.github.datagenplorix.commonbase.engine;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverProperties;

/**
 * Registers the engine configuration properties.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({QueryProperties.class, ExternalDriverProperties.class})
public class EngineConfiguration {
}
