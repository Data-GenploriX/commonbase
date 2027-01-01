package io.github.datagenplorix.commonbase.system.security;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Failed-login throttle settings. The throttle is in-memory and therefore
 * per application instance; v1 runs a single instance and avoids Redis.
 *
 * @param maxFailuresPerUserIp failures allowed for one username+IP pair in a
 *        window; {@code 0} disables this dimension
 * @param maxFailuresPerIp failures allowed from one IP in a window regardless
 *        of the attempted username; {@code 0} disables this dimension
 * @param window fixed window length after the first failure in a bucket
 * @param maxEntries upper bound for tracked buckets to keep memory bounded
 */
@ConfigurationProperties(prefix = "commonbase.security.login")
public record LoginThrottleProperties(
        Integer maxFailuresPerUserIp,
        Integer maxFailuresPerIp,
        Duration window,
        Integer maxEntries) {

    public LoginThrottleProperties {
        if (maxFailuresPerUserIp == null) {
            maxFailuresPerUserIp = 5;
        }
        if (maxFailuresPerIp == null) {
            maxFailuresPerIp = 50;
        }
        if (window == null) {
            window = Duration.ofMinutes(15);
        }
        if (maxEntries == null) {
            maxEntries = 10_000;
        }
        if (maxFailuresPerUserIp < 0) {
            throw new IllegalStateException("commonbase.security.login.max-failures-per-user-ip must not be negative");
        }
        if (maxFailuresPerIp < 0) {
            throw new IllegalStateException("commonbase.security.login.max-failures-per-ip must not be negative");
        }
        if (window.isZero() || window.isNegative()) {
            throw new IllegalStateException("commonbase.security.login.window must be positive");
        }
        if (maxEntries < 1) {
            throw new IllegalStateException("commonbase.security.login.max-entries must be at least 1");
        }
    }
}
