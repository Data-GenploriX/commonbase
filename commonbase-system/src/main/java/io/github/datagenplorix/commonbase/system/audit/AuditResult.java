package io.github.datagenplorix.commonbase.system.audit;

/**
 * Outcome of an audited action.
 */
public enum AuditResult {

    SUCCESS("success"),
    DENIED("denied"),
    FAILED("failed");

    private final String value;

    AuditResult(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
