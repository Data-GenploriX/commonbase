package io.github.datagenplorix.commonbase.system.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

class LoginAttemptServiceTest {

    private static final String IP = "203.0.113.10";

    @Test
    void locksUsernameIpPairAndSuccessClearsOnlyThatPair() {
        MutableClock clock = new MutableClock();
        LoginAttemptService service = new LoginAttemptService(properties(2, 5), clock);

        service.recordFailure("alice", IP);
        assertThat(service.retryAfterSeconds("alice", IP)).isEmpty();
        service.recordFailure("alice", IP);

        OptionalLong retryAfter = service.retryAfterSeconds("alice", IP);
        assertThat(retryAfter).isPresent();
        assertThat(retryAfter.getAsLong()).isBetween(1L, 600L);
        assertThat(service.retryAfterSeconds("Alice", IP)).isPresent();

        service.recordSuccess("alice", IP);
        assertThat(service.retryAfterSeconds("alice", IP)).isEmpty();
        // The IP-wide counter is not cleared by a successful login.
        service.recordFailure("alice", IP);
        service.recordFailure("bob", IP);
        service.recordFailure("carol", IP);
        assertThat(service.retryAfterSeconds("dave", IP)).isPresent();
        assertThat(service.retryAfterSeconds("alice", "203.0.113.20")).isEmpty();
    }

    @Test
    void windowExpiryUnblocksAndClockGoingBackwardsDoesNotLockForever() {
        MutableClock clock = new MutableClock();
        LoginAttemptService service = new LoginAttemptService(properties(1, 5), clock);
        service.recordFailure("alice", IP);
        assertThat(service.retryAfterSeconds("alice", IP)).isPresent();

        clock.advance(Duration.ofMinutes(10).plusSeconds(1));
        assertThat(service.retryAfterSeconds("alice", IP)).isEmpty();

        service.recordFailure("alice", IP);
        clock.advance(Duration.ofMinutes(-5));
        assertThat(service.retryAfterSeconds("alice", IP)).isEmpty();
    }

    @Test
    void mapIsBoundedByMaxEntries() {
        MutableClock clock = new MutableClock();
        LoginAttemptService service = new LoginAttemptService(
                new LoginThrottleProperties(2, 5, Duration.ofMinutes(10), 5), clock);

        for (int index = 0; index < 50; index++) {
            service.recordFailure("user-" + index, IP);
        }

        assertThat(service.trackedEntries()).isLessThanOrEqualTo(5);
    }

    @Test
    void concurrentFailuresAreCountedAtomically() throws Exception {
        LoginAttemptService service = new LoginAttemptService(properties(5, 100), new MutableClock());
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < threads; index++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    service.recordFailure("race-user", IP);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(service.retryAfterSeconds("race-user", IP)).isPresent();
    }

    @Test
    void disabledDimensionsAllowEverything() {
        LoginAttemptService service = new LoginAttemptService(
                new LoginThrottleProperties(0, 0, Duration.ofMinutes(10), 100), new MutableClock());
        for (int index = 0; index < 20; index++) {
            service.recordFailure("alice", IP);
        }
        assertThat(service.retryAfterSeconds("alice", IP)).isEmpty();
        assertThat(service.trackedEntries()).isZero();
    }

    private static LoginThrottleProperties properties(int maxPerUserIp, int maxPerIp) {
        return new LoginThrottleProperties(maxPerUserIp, maxPerIp, Duration.ofMinutes(10), 100);
    }

    private static final class MutableClock extends Clock {

        private Instant instant = Instant.parse("2026-12-31T12:00:00Z");

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
