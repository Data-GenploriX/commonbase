package io.github.datagenplorix.commonbase.system.security;

/**
 * Raised when the in-memory login throttle rejects an attempt. The API layer
 * maps this to HTTP 429 with a {@code Retry-After} header.
 */
public class TooManyRequestsException extends RuntimeException {

    private final long retryAfterSeconds;

    public TooManyRequestsException(long retryAfterSeconds) {
        super("Too many failed login attempts; try again later");
        this.retryAfterSeconds = Math.max(1L, retryAfterSeconds);
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
