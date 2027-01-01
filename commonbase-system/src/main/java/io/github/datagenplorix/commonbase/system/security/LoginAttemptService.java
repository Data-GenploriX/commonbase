package io.github.datagenplorix.commonbase.system.security;

import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * In-memory failed-login throttle.
 *
 * <p>Two bounded fixed-window counters are kept: one per normalized
 * username+client-IP pair and one per client IP. Counters reset when their
 * window expires; a successful login clears only the username+IP bucket, so an
 * attacker cannot reset the IP-wide counter by logging into an account they
 * control. The bucket map is bounded by {@code max-entries} to prevent
 * unbounded memory growth from random usernames. There is no Redis or other
 * external state; v1 runs a single application instance.</p>
 */
@Component
public class LoginAttemptService {

    private static final int MAX_USERNAME_KEY_LENGTH = 128;
    private static final int MAX_IP_KEY_LENGTH = 64;
    private static final String USER_PREFIX = "user:";
    private static final String IP_PREFIX = "ip:";

    private final Clock clock;
    private final long windowMillis;
    private final int maxUserIpFailures;
    private final int maxIpFailures;
    private final int maxEntries;
    private final ConcurrentHashMap<String, Attempt> attempts = new ConcurrentHashMap<>();

    @Autowired
    public LoginAttemptService(LoginThrottleProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public LoginAttemptService(LoginThrottleProperties properties, Clock clock) {
        this.clock = clock;
        this.windowMillis = properties.window().toMillis();
        this.maxUserIpFailures = properties.maxFailuresPerUserIp();
        this.maxIpFailures = properties.maxFailuresPerIp();
        this.maxEntries = properties.maxEntries();
    }

    /**
     * @return seconds until another attempt is allowed, or empty when the
     *         attempt may proceed
     */
    public OptionalLong retryAfterSeconds(String username, String clientIp) {
        long now = clock.millis();
        long remaining = 0;
        if (maxUserIpFailures > 0) {
            remaining = Math.max(remaining, remainingMillis(userKey(username, clientIp), now, maxUserIpFailures));
        }
        if (maxIpFailures > 0) {
            remaining = Math.max(remaining, remainingMillis(ipKey(clientIp), now, maxIpFailures));
        }
        if (remaining <= 0) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(Math.max(1L, (remaining + 999L) / 1000L));
    }

    public void recordFailure(String username, String clientIp) {
        long now = clock.millis();
        if (maxUserIpFailures > 0) {
            record(userKey(username, clientIp), now);
        }
        if (maxIpFailures > 0) {
            record(ipKey(clientIp), now);
        }
        evictIfNeeded(now);
    }

    public void recordSuccess(String username, String clientIp) {
        if (maxUserIpFailures > 0) {
            attempts.remove(userKey(username, clientIp));
        }
    }

    int trackedEntries() {
        return attempts.size();
    }

    private long remainingMillis(String key, long now, int limit) {
        Attempt attempt = attempts.get(key);
        if (attempt == null) {
            return 0;
        }
        long expiresAt = attempt.windowStartMillis() + windowMillis;
        if (now >= expiresAt || now < attempt.windowStartMillis()) {
            return 0;
        }
        return attempt.failures() >= limit ? expiresAt - now : 0;
    }

    private void record(String key, long now) {
        attempts.compute(key, (ignored, existing) -> {
            if (existing == null || now >= existing.windowStartMillis() + windowMillis
                    || now < existing.windowStartMillis()) {
                return new Attempt(now, 1);
            }
            return new Attempt(existing.windowStartMillis(), existing.failures() + 1);
        });
    }

    private void evictIfNeeded(long now) {
        if (attempts.size() <= maxEntries) {
            return;
        }
        synchronized (attempts) {
            if (attempts.size() <= maxEntries) {
                return;
            }
            for (Map.Entry<String, Attempt> entry : attempts.entrySet()) {
                Attempt attempt = entry.getValue();
                if (now >= attempt.windowStartMillis() + windowMillis || now < attempt.windowStartMillis()) {
                    attempts.remove(entry.getKey(), attempt);
                }
            }
            int excess = attempts.size() - maxEntries;
            if (excess > 0) {
                for (String key : attempts.keySet()) {
                    if (excess <= 0) {
                        break;
                    }
                    if (attempts.remove(key) != null) {
                        excess--;
                    }
                }
            }
        }
    }

    private static String userKey(String username, String clientIp) {
        String normalized = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > MAX_USERNAME_KEY_LENGTH) {
            normalized = normalized.substring(0, MAX_USERNAME_KEY_LENGTH);
        }
        return USER_PREFIX + normalized + "|" + ipKey(clientIp);
    }

    private static String ipKey(String clientIp) {
        if (clientIp == null) {
            return IP_PREFIX + "unknown";
        }
        String value = clientIp.trim();
        if (value.length() > MAX_IP_KEY_LENGTH) {
            value = value.substring(0, MAX_IP_KEY_LENGTH);
        }
        return IP_PREFIX + value;
    }

    private record Attempt(long windowStartMillis, int failures) {
    }
}
