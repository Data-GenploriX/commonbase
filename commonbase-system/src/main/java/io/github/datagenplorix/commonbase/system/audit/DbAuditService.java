package io.github.datagenplorix.commonbase.system.audit;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Default audit implementation: writes each event to the PostgreSQL
 * {@code audit_log} table. Callers keep depending on {@link AuditService} only.
 *
 * <p>When a caller already runs inside a transaction, the audit insert joins it
 * so the record commits or rolls back together with the business change. The
 * audit write is never silently dropped: a failure propagates to the caller.</p>
 */
@Service
public class DbAuditService implements AuditService {

    private static final int MAX_ACTOR = 128;
    private static final int MAX_ACTION = 64;
    private static final int MAX_RESOURCE_TYPE = 64;
    private static final int MAX_RESOURCE_ID = 256;
    private static final int MAX_RESULT = 16;
    private static final int MAX_REQUEST_ID = 64;
    private static final int MAX_IP = 64;
    private static final int MAX_DETAIL = 1024;

    private final AuditLogRepository repository;

    public DbAuditService(AuditLogRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional
    public void record(AuditEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("audit event must not be null");
        }
        String action = clean(event.action());
        if (action == null) {
            throw new IllegalArgumentException("audit event action must not be blank");
        }
        String result = event.result() == null ? AuditResult.FAILED.value() : clean(event.result().value());
        repository.save(new AuditLog(
                truncate(clean(event.actor()), MAX_ACTOR),
                truncate(action, MAX_ACTION),
                truncate(clean(event.resourceType()), MAX_RESOURCE_TYPE),
                truncate(clean(event.resourceId()), MAX_RESOURCE_ID),
                truncate(result == null ? AuditResult.FAILED.value() : result, MAX_RESULT),
                truncate(clean(event.requestId()), MAX_REQUEST_ID),
                truncate(clean(event.ip()), MAX_IP),
                truncate(clean(event.detail()), MAX_DETAIL),
                null));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordIndependent(AuditEvent event) {
        record(event);
    }

    private static String clean(String value) {
        if (value == null) {
            return null;
        }
        String cleaned = value.replaceAll("\\p{Cntrl}", "_").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
