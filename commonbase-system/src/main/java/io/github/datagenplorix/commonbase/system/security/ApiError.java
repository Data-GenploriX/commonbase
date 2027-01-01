package io.github.datagenplorix.commonbase.system.security;

/**
 * Minimal error body returned by authentication endpoints and security handlers.
 */
public record ApiError(String error, String message) {
}
