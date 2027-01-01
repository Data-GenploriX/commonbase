package io.github.datagenplorix.commonbase.analytics.query;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Whitelisted filter operators for controlled analytics queries. The SQL
 * shown here is the only SQL ever generated for an operator; filter values are
 * always bound as JDBC parameters and never concatenated.
 */
public enum FilterOperator {

    EQ,
    NE,
    GT,
    GTE,
    LT,
    LTE,
    LIKE,
    IN,
    IS_NULL,
    IS_NOT_NULL;

    public static FilterOperator parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException("filter operator is required");
        }
        try {
            return FilterOperator.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("unsupported filter operator: " + raw
                    + " (allowed: EQ, NE, GT, GTE, LT, LTE, LIKE, IN, IS_NULL, IS_NOT_NULL)");
        }
    }

    public boolean requiresValue() {
        return this != IS_NULL && this != IS_NOT_NULL;
    }

    /**
     * @param quotedColumn dialect-quoted column reference
     * @return SQL fragment for the operator; {@code IN} is expanded by
     *         {@link FilterSqlBuilder} and must not be passed here
     */
    public String sql(String quotedColumn) {
        return switch (this) {
            case EQ -> quotedColumn + " = ?";
            case NE -> quotedColumn + " <> ?";
            case GT -> quotedColumn + " > ?";
            case GTE -> quotedColumn + " >= ?";
            case LT -> quotedColumn + " < ?";
            case LTE -> quotedColumn + " <= ?";
            case LIKE -> quotedColumn + " LIKE ?";
            case IN -> throw new IllegalStateException("IN placeholders are expanded by FilterSqlBuilder");
            case IS_NULL -> quotedColumn + " IS NULL";
            case IS_NOT_NULL -> quotedColumn + " IS NOT NULL";
        };
    }
}
