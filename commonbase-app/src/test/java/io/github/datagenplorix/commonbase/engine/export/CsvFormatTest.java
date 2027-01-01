package io.github.datagenplorix.commonbase.engine.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Unit coverage of CSV formatting: RFC 4180 quoting, null handling, plain
 * decimal notation, Base64 for binary values and the CRLF record separator.
 */
class CsvFormatTest {

    @Test
    void escapesOnlyWhenNeededAndDoublesQuotes() {
        assertThat(CsvFormat.escape("plain")).isEqualTo("plain");
        assertThat(CsvFormat.escape("")).isEqualTo("");
        assertThat(CsvFormat.escape(null)).isEqualTo("");
        assertThat(CsvFormat.escape("a,b")).isEqualTo("\"a,b\"");
        assertThat(CsvFormat.escape("a\"b")).isEqualTo("\"a\"\"b\"");
        assertThat(CsvFormat.escape("line1\nline2")).isEqualTo("\"line1\nline2\"");
        assertThat(CsvFormat.escape("line1\rline2")).isEqualTo("\"line1\rline2\"");
        assertThat(CsvFormat.escape(" leading")).isEqualTo("\" leading\"");
        assertThat(CsvFormat.escape("trailing ")).isEqualTo("\"trailing \"");
        assertThat(CsvFormat.escape("中文")).isEqualTo("中文");
    }

    @Test
    void formatsValuesAsPlainText() {
        assertThat(CsvFormat.format(null)).isEqualTo("");
        assertThat(CsvFormat.format("text")).isEqualTo("text");
        assertThat(CsvFormat.format(new BigDecimal("12345.67"))).isEqualTo("12345.67");
        assertThat(CsvFormat.format(new BigDecimal("1.00"))).isEqualTo("1.00");
        assertThat(CsvFormat.format(12)).isEqualTo("12");
        assertThat(CsvFormat.format(true)).isEqualTo("true");
        byte[] bytes = "bin".getBytes(StandardCharsets.UTF_8);
        assertThat(CsvFormat.format(bytes)).isEqualTo(Base64.getEncoder().encodeToString(bytes));
    }

    @Test
    void writesHeaderAndRowsWithCrlf() throws Exception {
        StringWriter writer = new StringWriter();
        CsvFormat.writeHeader(writer, List.of("id", "name,full"));
        CsvFormat.writeRow(writer, new Object[] {1, "a,b", null, "x\"y", " lead"});
        CsvFormat.writeRow(writer, new Object[] {2, "plain", 12, true, ""});

        assertThat(writer.toString()).isEqualTo(
                "id,\"name,full\"\r\n"
                        + "1,\"a,b\",,\"x\"\"y\",\" lead\"\r\n"
                        + "2,plain,12,true,\r\n");
    }

    @Test
    void neutralizesSpreadsheetFormulaInjectionInHeadersAndValues() throws Exception {
        StringWriter writer = new StringWriter();
        CsvFormat.writeHeader(writer, List.of("=header", "name", "@h"));
        CsvFormat.writeRow(writer, new Object[] {
                "=SUM(A1:A2)", "+cmd|'/C calc'!A0", "-5", "@evil", "safe", "'already"});
        CsvFormat.writeRow(writer, new Object[] {"=1,2", null, 12, true, "", "line\nbreak"});

        assertThat(writer.toString()).isEqualTo(
                "'=header,name,'@h\r\n"
                        + "'=SUM(A1:A2),'+cmd|'/C calc'!A0,'-5,'@evil,safe,'already\r\n"
                        + "\"'=1,2\",,12,true,,\"line\nbreak\"\r\n");
        assertThat(CsvFormat.neutralize("plain")).isEqualTo("plain");
        assertThat(CsvFormat.neutralize("")).isEqualTo("");
        assertThat(CsvFormat.neutralize(null)).isEqualTo("");
        assertThat(CsvFormat.neutralize("\t=1+1")).isEqualTo("'\t=1+1");
        assertThat(CsvFormat.neutralize("\r\n+SUM(A1)")).isEqualTo("'\r\n+SUM(A1)");
        assertThat(CsvFormat.neutralize(" =1")).isEqualTo("' =1");
        assertThat(CsvFormat.neutralize("\u0000@evil")).isEqualTo("'\u0000@evil");
        assertThat(CsvFormat.neutralize("\tplain")).isEqualTo("\tplain");
        assertThat(CsvFormat.neutralize("   ")).isEqualTo("   ");
    }

    @Test
    void neutralizesFormulasAfterLeadingWhitespaceOrControlCharactersWhenWriting() throws Exception {
        StringWriter writer = new StringWriter();
        CsvFormat.writeRow(writer, new Object[] {"\t=1+1", "\r\n+SUM(A1)", " =cmd", "\u0000@evil"});

        assertThat(writer.toString()).isEqualTo(
                "'\t=1+1,\"'\r\n+SUM(A1)\",' =cmd,'\u0000@evil\r\n");
    }
}
