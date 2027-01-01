package io.github.datagenplorix.commonbase.governance.quality;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Status of a quality check result: PASSED, FAILED or ERROR.
 */
public enum QualityResultStatus {
    PASSED,
    FAILED,
    ERROR;

    public static QualityResultStatus parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return QualityResultStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("status must be PASSED, FAILED or ERROR");
        }
    }
}
