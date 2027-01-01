package io.github.datagenplorix.commonbase.system.audit;

/**
 * Audit logging contract owned by the system module. Business modules depend on
 * this interface only and never on a storage implementation.
 */
public interface AuditService {

    void record(AuditEvent event);

    /**
     * Records an audit event in its own transaction, independent of any
     * surrounding business transaction. Used for denied/failed attempts that
     * must survive a business rollback (for example HTTP 403 denials).
     */
    default void recordIndependent(AuditEvent event) {
        record(event);
    }
}
