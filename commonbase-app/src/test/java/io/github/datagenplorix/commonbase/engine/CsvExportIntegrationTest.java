package io.github.datagenplorix.commonbase.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/**
 * CSV export coverage: UTF-8 output with header, RFC 4180 escaping, empty
 * results, masking, streaming to a caller-owned stream and audit summaries that
 * never contain SQL text, bound parameters or result values.
 */
@EngineIntegrationTest
class CsvExportIntegrationTest extends EngineIntegrationTestBase {

    @Test
    void exportsUtf8CsvWithHeaderEscapingAndAuditSummary() throws Exception {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, name, phone, email, balance, note from engine_sample.customers order by id")
                .build();
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        queryService.exportCsv(request, security(QueryAction.EXPORT), auditContext(), output);

        String expected = "id,name,phone,email,balance,note\r\n"
                + "1,Alice,13800138000,alice@example.com,12345.67,plain\r\n"
                + "2,Bob,ab,,12.34,\r\n"
                + "3,\"C, \"\"quoted\"\"\",x,中文@example.com,1.00,\"line1\nline2\"\r\n"
                + "4,D,,d@example.com,0.00,x\r\n"
                + "5,Eve,,eve@example.com,100.00,\r\n";
        assertThat(output.toString(StandardCharsets.UTF_8)).isEqualTo(expected);

        EngineTestSupport.AuditRow export = singleAudit("EXPORT");
        assertThat(export.result()).isEqualTo("success");
        assertThat(export.resourceType()).isEqualTo("data_source");
        assertThat(export.resourceId()).isEqualTo(String.valueOf(sourceId));
        assertThat(export.detail())
                .contains("sourceType=POSTGRESQL")
                .contains("columns=6")
                .contains("maskedColumns=0")
                .contains("rows=5")
                .doesNotContain("select")
                .doesNotContain("Alice")
                .doesNotContain("alice@example.com");
    }

    @Test
    void emptyResultExportsHeaderOnlyAndAuditsZeroRows() throws Exception {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, name from engine_sample.customers where 1 = 0")
                .build();
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        queryService.exportCsv(request, security(QueryAction.EXPORT), auditContext(), output);

        assertThat(output.toString(StandardCharsets.UTF_8)).isEqualTo("id,name\r\n");
        EngineTestSupport.AuditRow export = singleAudit("EXPORT");
        assertThat(export.result()).isEqualTo("success");
        assertThat(export.detail())
                .contains("columns=2")
                .contains("rows=0")
                .contains("maskedColumns=0")
                .contains("truncated=false");
    }

    @Test
    void maxRowsExportIsFlaggedAsTruncatedInAudit() throws Exception {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, name from engine_sample.customers order by id")
                .maxRows(2)
                .build();
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        queryService.exportCsv(request, security(QueryAction.EXPORT), auditContext(), output);

        assertThat(output.toString(StandardCharsets.UTF_8))
                .isEqualTo("id,name\r\n1,Alice\r\n2,Bob\r\n");
        EngineTestSupport.AuditRow export = singleAudit("EXPORT");
        assertThat(export.result()).isEqualTo("success");
        assertThat(export.detail()).contains("rows=2").contains("truncated=true");
    }

    @Test
    void formulaValuesAndHeadersAreNeutralizedInCsv() throws Exception {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select '=1+1' as formula, '+cmd' as plus_value, '-5' as minus_value, "
                        + "'@evil' as at_value, 'safe' as ok, 1 as \"=header\"")
                .build();
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        queryService.exportCsv(request, security(QueryAction.EXPORT), auditContext(), output);

        assertThat(output.toString(StandardCharsets.UTF_8)).isEqualTo(
                "formula,plus_value,minus_value,at_value,ok,'=header\r\n"
                        + "'=1+1,'+cmd,'-5,'@evil,safe,1\r\n");
    }

    @Test
    void exportAppliesPartialMaskToCsv() throws Exception {
        savePolicy("USER", String.valueOf(userId), COL_PHONE, "EXPORT", "MASK", "PARTIAL");
        savePolicy("USER", String.valueOf(userId), COL_EMAIL, "EXPORT", "MASK", "PARTIAL");
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, phone, email from engine_sample.customers order by id")
                .columnBinding(binding(COL_PHONE, "phone"))
                .columnBinding(binding(COL_EMAIL, "email"))
                .build();
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        queryService.exportCsv(request, security(QueryAction.EXPORT), auditContext(), output);

        String expected = "id,phone,email\r\n"
                + "1,1*********0," + "a" + "*".repeat(15) + "m\r\n"
                + "2,**," + "\r\n"
                + "3,*," + "中" + "*".repeat(12) + "m\r\n"
                + "4,," + "d" + "*".repeat(11) + "m\r\n"
                + "5,," + "e" + "*".repeat(13) + "m\r\n";
        assertThat(output.toString(StandardCharsets.UTF_8)).isEqualTo(expected);

        EngineTestSupport.AuditRow mask = singleAudit("POLICY_MASK");
        assertThat(mask.result()).isEqualTo("success");
        assertThat(mask.detail())
                .contains("action=EXPORT")
                .contains("maskedBindings=2")
                .contains("maskTypes=PARTIAL");
        EngineTestSupport.AuditRow export = singleAudit("EXPORT");
        assertThat(export.result()).isEqualTo("success");
        assertThat(export.detail()).contains("columns=3").contains("maskedColumns=2").contains("rows=5");
    }

    @Test
    void exportAuditNeverContainsBoundParametersOrResultValues() throws Exception {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, name from engine_sample.customers where name = ?")
                .parameter("Alice")
                .build();
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        queryService.exportCsv(request, security(QueryAction.EXPORT), auditContext(), output);

        assertThat(output.toString(StandardCharsets.UTF_8))
                .isEqualTo("id,name\r\n1,Alice\r\n");
        EngineTestSupport.AuditRow export = singleAudit("EXPORT");
        assertThat(export.result()).isEqualTo("success");
        assertThat(export.detail())
                .contains("columns=2")
                .contains("rows=1")
                .doesNotContain("Alice")
                .doesNotContain("select")
                .doesNotContain(testDbPassword);
    }

    @Test
    void exportFailureDueToBrokenStreamIsMappedAndAudited() throws Exception {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("select id, name from engine_sample.customers order by id")
                .build();
        OutputStream failing = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw new IOException("simulated disk full");
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                throw new IOException("simulated disk full");
            }
        };

        try {
            queryService.exportCsv(request, security(QueryAction.EXPORT), auditContext(), failing);
            fail("expected the export to fail");
        } catch (QueryException exception) {
            assertThat(exception.code()).isEqualTo(QueryError.EXPORT_FAILED);
        }

        EngineTestSupport.AuditRow export = singleAudit("EXPORT");
        assertThat(export.result()).isEqualTo("failed");
        assertThat(export.detail()).contains("error=EXPORT_FAILED").contains("rows=5");
    }

    @Test
    void invalidSqlExportFailsBeforeWritingAnything() throws Exception {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(sourceId)
                .sql("delete from engine_sample.customers")
                .build();
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        try {
            queryService.exportCsv(request, security(QueryAction.EXPORT), auditContext(), output);
            fail("expected the export to be rejected");
        } catch (QueryException exception) {
            assertThat(exception.code()).isEqualTo(QueryError.INVALID_SQL);
        }

        assertThat(output.size()).isZero();
        EngineTestSupport.AuditRow export = singleAudit("EXPORT");
        assertThat(export.result()).isEqualTo("failed");
        assertThat(export.detail()).contains("error=INVALID_SQL");
        // The DML statement must not have touched the data.
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from engine_sample.customers", Integer.class)).isEqualTo(5);
    }

    private EngineTestSupport.AuditRow singleAudit(String action) {
        var rows = audits().stream().filter(row -> action.equals(row.action())).toList();
        assertThat(rows).as("audit rows for %s", action).hasSize(1);
        return rows.get(0);
    }
}
