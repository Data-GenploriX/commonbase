package io.github.datagenplorix.commonbase.analytics.query;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Converts JSON filter values to JDBC-friendly Java values according to the
 * governance column data type, so a prepared statement compares like types on
 * PostgreSQL/MySQL/Hive (for example a JSON number against a {@code bigint}
 * column or an ISO date string against a {@code date} column).
 *
 * <p>Filter values are always bound through {@code PreparedStatement}; this
 * class only chooses the Java representation. Collections and maps are
 * rejected for scalar operators.</p>
 */
final class FilterValueCoercer {

    private static final Pattern INTEGRAL_TYPE = Pattern.compile(
            "^(tinyint|smallint|mediumint|int|integer|bigint|int2|int4|int8|serial|bigserial|smallserial|year)(\\b|\\s|$)");
    private static final Pattern DECIMAL_TYPE = Pattern.compile(
            "^(numeric|decimal|dec|real|double|float|float4|float8|money)(\\b|\\s|$)");
    private static final Pattern BOOLEAN_TYPE = Pattern.compile("^(bool|boolean|bit)(\\b|\\s|$)");
    private static final Pattern TEXT_TYPE = Pattern.compile(
            "^(char|varchar|character|text|citext|clob|nvarchar|nchar|longtext|mediumtext|tinytext|bpchar|string)(\\b|\\s|$)");

    private FilterValueCoercer() {
    }

    static Object coerce(Object value, String dataType, String fieldLabel) {
        if (value == null) {
            throw new BadRequestException("value is required for field: " + fieldLabel);
        }
        if (!(value instanceof String) && !(value instanceof Number) && !(value instanceof Boolean)) {
            throw new BadRequestException("value of field " + fieldLabel + " must be a scalar");
        }
        String type = normalize(dataType);
        if (type.contains("timestamp") || type.contains("datetime")) {
            return type.contains("with time zone") || type.contains("timestamptz")
                    ? toOffsetDateTime(value, fieldLabel)
                    : toLocalDateTime(value, fieldLabel);
        }
        if (type.equals("date")) {
            return toLocalDate(value, fieldLabel);
        }
        if (type.equals("time") || type.startsWith("time ") || type.startsWith("time(")) {
            return toLocalTime(value, fieldLabel);
        }
        if (BOOLEAN_TYPE.matcher(type).find()) {
            return toBoolean(value, fieldLabel);
        }
        if (INTEGRAL_TYPE.matcher(type).find()) {
            return toIntegral(value, fieldLabel);
        }
        if (DECIMAL_TYPE.matcher(type).find()) {
            return toDecimal(value, fieldLabel);
        }
        if (TEXT_TYPE.matcher(type).find()) {
            return String.valueOf(value);
        }
        // Unknown/vendor types (uuid, json, enum, ...) are passed as supplied;
        // the driver and the database still validate the value.
        return value;
    }

    static String coerceLike(Object value, String fieldLabel) {
        if (value == null) {
            throw new BadRequestException("value is required for field: " + fieldLabel);
        }
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        throw new BadRequestException("LIKE value of field " + fieldLabel + " must be a string");
    }

    private static String normalize(String dataType) {
        if (dataType == null) {
            return "";
        }
        String normalized = dataType.toLowerCase(Locale.ROOT).trim();
        int paren = normalized.indexOf('(');
        if (paren > 0 && !normalized.startsWith("timestamp") && !normalized.startsWith("time(")) {
            normalized = normalized.substring(0, paren).trim();
        }
        return normalized;
    }

    private static Object toIntegral(Object value, String fieldLabel) {
        if (value instanceof Boolean) {
            throw invalid(fieldLabel, "an integer");
        }
        if (value instanceof BigDecimal decimal) {
            try {
                return decimal.longValueExact();
            } catch (ArithmeticException exception) {
                throw invalid(fieldLabel, "an integer");
            }
        }
        if (value instanceof BigInteger integer) {
            try {
                return integer.longValueExact();
            } catch (ArithmeticException exception) {
                throw invalid(fieldLabel, "an integer");
            }
        }
        if (value instanceof Double || value instanceof Float) {
            double number = ((Number) value).doubleValue();
            if (Double.isNaN(number) || Double.isInfinite(number) || number != Math.rint(number)) {
                throw invalid(fieldLabel, "an integer");
            }
            return (long) number;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        String text = String.valueOf(value).trim();
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException exception) {
            try {
                return new BigDecimal(text).longValueExact();
            } catch (ArithmeticException | NumberFormatException ignored) {
                throw invalid(fieldLabel, "an integer");
            }
        }
    }

    private static BigDecimal toDecimal(Object value, String fieldLabel) {
        if (value instanceof Boolean) {
            throw invalid(fieldLabel, "a number");
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof BigInteger integer) {
            return new BigDecimal(integer);
        }
        if (value instanceof Double || value instanceof Float) {
            double number = ((Number) value).doubleValue();
            if (Double.isNaN(number) || Double.isInfinite(number)) {
                throw invalid(fieldLabel, "a number");
            }
            return BigDecimal.valueOf(number);
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.longValue());
        }
        try {
            return new BigDecimal(String.valueOf(value).trim());
        } catch (NumberFormatException exception) {
            throw invalid(fieldLabel, "a number");
        }
    }

    private static Boolean toBoolean(Object value, String fieldLabel) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            long numeric = number.longValue();
            if (numeric == 0L) {
                return Boolean.FALSE;
            }
            if (numeric == 1L) {
                return Boolean.TRUE;
            }
            throw invalid(fieldLabel, "a boolean");
        }
        String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        if ("true".equals(text) || "t".equals(text) || "1".equals(text)) {
            return Boolean.TRUE;
        }
        if ("false".equals(text) || "f".equals(text) || "0".equals(text)) {
            return Boolean.FALSE;
        }
        throw invalid(fieldLabel, "a boolean");
    }

    private static LocalDate toLocalDate(Object value, String fieldLabel) {
        if (!(value instanceof String text)) {
            throw invalid(fieldLabel, "an ISO date (yyyy-MM-dd)");
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException exception) {
            throw invalid(fieldLabel, "an ISO date (yyyy-MM-dd)");
        }
    }

    private static LocalDateTime toLocalDateTime(Object value, String fieldLabel) {
        if (!(value instanceof String text)) {
            throw invalid(fieldLabel, "an ISO timestamp");
        }
        String normalized = text.trim();
        int space = normalized.indexOf(' ');
        if (space > 0 && normalized.indexOf('T') < 0) {
            normalized = normalized.substring(0, space) + 'T' + normalized.substring(space + 1);
        }
        try {
            return LocalDateTime.parse(normalized);
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(normalized).toLocalDateTime();
            } catch (DateTimeParseException exception) {
                try {
                    return LocalDate.parse(normalized).atStartOfDay();
                } catch (DateTimeParseException ignoredAgain) {
                    throw invalid(fieldLabel, "an ISO timestamp");
                }
            }
        }
    }

    private static Object toOffsetDateTime(Object value, String fieldLabel) {
        if (!(value instanceof String text)) {
            throw invalid(fieldLabel, "an ISO timestamp with offset");
        }
        String normalized = text.trim();
        int space = normalized.indexOf(' ');
        if (space > 0 && normalized.indexOf('T') < 0) {
            normalized = normalized.substring(0, space) + 'T' + normalized.substring(space + 1);
        }
        try {
            return OffsetDateTime.parse(normalized);
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDateTime.parse(normalized);
            } catch (DateTimeParseException exception) {
                throw invalid(fieldLabel, "an ISO timestamp");
            }
        }
    }

    private static LocalTime toLocalTime(Object value, String fieldLabel) {
        if (!(value instanceof String text)) {
            throw invalid(fieldLabel, "an ISO time");
        }
        try {
            return LocalTime.parse(text.trim());
        } catch (DateTimeParseException exception) {
            throw invalid(fieldLabel, "an ISO time");
        }
    }

    private static BadRequestException invalid(String fieldLabel, String expected) {
        return new BadRequestException("value of field " + fieldLabel + " must be " + expected);
    }

    /**
     * Exposed for filter validation: only scalar JSON values and (for the IN
     * operator) arrays of scalars are accepted.
     */
    static boolean isCollection(Object value) {
        return value instanceof Collection<?> || value instanceof Map<?, ?> || value instanceof Object[];
    }
}
