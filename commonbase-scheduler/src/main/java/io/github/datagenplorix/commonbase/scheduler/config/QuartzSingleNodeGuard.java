package io.github.datagenplorix.commonbase.scheduler.config;

import java.util.Map;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.quartz.autoconfigure.QuartzProperties;
import org.springframework.stereotype.Component;

/**
 * Startup guard for the v1 single-node scheduler deployment.
 *
 * <p>v1 supports exactly one application instance and a non-clustered Quartz
 * scheduler. Boot's Quartz auto-configuration builds the scheduler from the
 * bound {@link QuartzProperties}; this guard checks the
 * {@code spring.quartz.properties} map that is actually handed to Quartz and
 * fails application startup when {@code org.quartz.jobStore.isClustered} is
 * enabled. The check happens while singleton beans are initialized, before
 * Quartz or the H6 startup recovery can start a scheduler.</p>
 *
 * <p>The guard is deliberately narrow: {@code org.quartz.scheduler.instanceId=AUTO}
 * (the shipped default), an explicit {@code isClustered=false}, fixed
 * non-clustered instance IDs, memory job stores and an explicit
 * {@code spring.quartz.auto-startup=false} are all allowed. Contexts without
 * Boot's Quartz auto-configuration (for example the fake scheduler backend or
 * tests that exclude {@code QuartzAutoConfiguration}) have no
 * {@link QuartzProperties} bean and are not checked.</p>
 *
 * <p>The guard cannot prove that only one process is using the database:
 * two separately started instances would not see each other reliably from
 * configuration alone. Running a single instance remains a deployment
 * constraint; this runtime check is defense in depth against accidentally
 * enabling Quartz clustering.</p>
 */
@Component
public class QuartzSingleNodeGuard implements InitializingBean {

    static final String IS_CLUSTERED_KEY = "org.quartz.jobStore.isClustered";
    private static final String QUARTZ_PROPERTY_PREFIX = "spring.quartz.properties.";
    private static final String FAILURE_PREFIX =
            "commonbase v1 supports only a single scheduler node, but Quartz clustering is enabled: ";

    private final ObjectProvider<QuartzProperties> quartzProperties;

    public QuartzSingleNodeGuard(ObjectProvider<QuartzProperties> quartzProperties) {
        this.quartzProperties = quartzProperties;
    }

    @Override
    public void afterPropertiesSet() {
        QuartzProperties properties = quartzProperties.getIfAvailable();
        if (properties == null) {
            return;
        }
        validate(properties.getProperties());
    }

    /**
     * Validates the effective {@code spring.quartz.properties} map. Matches the
     * Quartz flag case-insensitively and treats only values parsed as
     * {@code true} by Quartz/Java boolean parsing as clustering, so normal
     * single-node values such as {@code false}, absent, or
     * {@code instanceId=AUTO} are not rejected.
     */
    static void validate(Map<String, String> properties) {
        if (properties == null || properties.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            String effectiveKey = key.trim();
            if (!IS_CLUSTERED_KEY.equalsIgnoreCase(effectiveKey)) {
                continue;
            }
            String rawValue = entry.getValue();
            if (rawValue != null && Boolean.parseBoolean(rawValue.trim())) {
                throw new IllegalStateException(FAILURE_PREFIX
                        + "'" + QUARTZ_PROPERTY_PREFIX + effectiveKey + "' (effective Quartz property '"
                        + effectiveKey + "'=" + rawValue.trim() + "). "
                        + "Set 'org.quartz.jobStore.isClustered' to false, remove clustering overrides, "
                        + "and run exactly one application instance; Quartz cluster/multi-node scheduling is "
                        + "Phase 9 and not supported in v1.");
            }
        }
    }
}
