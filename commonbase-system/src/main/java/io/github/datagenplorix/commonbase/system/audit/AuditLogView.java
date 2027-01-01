package io.github.datagenplorix.commonbase.system.audit;

import java.time.Instant;

public record AuditLogView(
        long id,
        String actor,
        String action,
        String resourceType,
        String resourceId,
        String result,
        String requestId,
        String ip,
        String detail,
        Instant createdAt) {
}
