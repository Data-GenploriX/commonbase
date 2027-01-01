package io.github.datagenplorix.commonbase.engine.export;

import java.io.IOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.util.Base64;
import java.util.List;

/**
 * RFC 4180 style CSV formatting used by the streaming export: UTF-8 text,
 * comma separator, CRLF record separator, fields quoted only when they contain
 * a comma, quote, line break or surrounding whitespace. {@code null} becomes an
 * empty field.
 *
 * <p>Spreadsheet formula injection is neutralized: header labels and values
 * whose first significant character (after leading spaces, tabs, line breaks
 * or other control characters) is {@code =}, {@code +}, {@code -} or
 * {@code @} are prefixed with a single quote (for example {@code =SUM(A1)}
 * becomes {@code '=SUM(A1)} and {@code "\t=1+1"} becomes
 * {@code "'\t=1+1"}) before RFC 4180 quoting is applied. The result is still
 * a valid CSV field; the prefix keeps spreadsheet applications from evaluating
 * the cell as a formula even when they ignore leading whitespace or control
 * characters.</p>
 */
public final class CsvFormat {

    public static final String RECORD_SEPARATOR = "\r\n";

    private CsvFormat() {
    }

    /**
     * Writes the header record (column labels).
     */
    public static void writeHeader(Writer writer, List<String> columnNames) throws IOException {
        writeRecord(writer, columnNames.toArray());
    }

    /**
     * Writes one data record.
     */
    public static void writeRow(Writer writer, Object[] values) throws IOException {
        writeRecord(writer, values);
    }

    private static void writeRecord(Writer writer, Object[] values) throws IOException {
        for (int index = 0; index < values.length; index++) {
            if (index > 0) {
                writer.write(',');
            }
            writer.write(escape(neutralize(format(values[index]))));
        }
        writer.write(RECORD_SEPARATOR);
    }

    /**
     * Converts a raw result value to its CSV text. {@code null} is an empty
     * field; decimals keep their plain notation; binary values are Base64.
     */
    public static String format(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        if (value instanceof byte[] bytes) {
            return Base64.getEncoder().encodeToString(bytes);
        }
        return String.valueOf(value);
    }

    /**
     * Quotes a field when required and doubles embedded quotes.
     */
    public static String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        boolean needsQuotes = value.indexOf(',') >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0
                || Character.isWhitespace(value.charAt(0))
                || Character.isWhitespace(value.charAt(value.length() - 1));
        if (!needsQuotes) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    /**
     * Neutralizes spreadsheet formula injection by prefixing a single quote to
     * values whose first significant character (ignoring leading whitespace
     * and ISO control characters) is {@code =}, {@code +}, {@code -} or
     * {@code @}. Empty and {@code null} values are returned unchanged.
     */
    public static String neutralize(String value) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        int significant = 0;
        while (significant < value.length()) {
            char current = value.charAt(significant);
            if (!Character.isWhitespace(current) && !Character.isISOControl(current)) {
                break;
            }
            significant++;
        }
        if (significant >= value.length()) {
            return value;
        }
        char first = value.charAt(significant);
        if (first == '=' || first == '+' || first == '-' || first == '@') {
            return "'" + value;
        }
        return value;
    }
}
