package io.github.datagenplorix.commonbase.governance.quality;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Supported data quality rule types. {@code ROW_COUNT} is a table-level rule;
 * all other types target a single column.
 */
public enum QualityRuleType {
    NOT_NULL,
    UNIQUE,
    REGEX,
    RANGE,
    ROW_COUNT;

    public static QualityRuleType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException(
                    "ruleType is required and must be NOT_NULL, UNIQUE, REGEX, RANGE or ROW_COUNT");
        }
        try {
            return QualityRuleType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException(
                    "ruleType must be NOT_NULL, UNIQUE, REGEX, RANGE or ROW_COUNT");
        }
    }
}
