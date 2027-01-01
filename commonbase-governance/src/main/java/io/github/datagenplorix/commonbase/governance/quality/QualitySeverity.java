package io.github.datagenplorix.commonbase.governance.quality;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Severity of a quality rule: ERROR, WARN or INFO.
 */
public enum QualitySeverity {
    ERROR,
    WARN,
    INFO;

    public static QualitySeverity parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException("severity must be ERROR, WARN or INFO");
        }
        try {
            return QualitySeverity.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("severity must be ERROR, WARN or INFO");
        }
    }
}
