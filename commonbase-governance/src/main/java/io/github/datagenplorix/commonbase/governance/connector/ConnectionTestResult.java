package io.github.datagenplorix.commonbase.governance.connector;

/**
 * Outcome of a data source connectivity probe. Always returned to the API as
 * HTTP 200; {@code message} is sanitized and never contains credentials.
 */
public record ConnectionTestResult(boolean success, String message, long latencyMs) {
}
