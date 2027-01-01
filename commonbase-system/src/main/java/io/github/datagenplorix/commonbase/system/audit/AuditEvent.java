package io.github.datagenplorix.commonbase.system.audit;

/**
 * One audit record. Callers must not put credentials, tokens or other sensitive
 * values into {@code detail}.
 */
public record AuditEvent(
        String actor,
        String action,
        String resourceType,
        String resourceId,
        AuditResult result,
        String requestId,
        String ip,
        String detail) {
}
