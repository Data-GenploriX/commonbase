package io.github.datagenplorix.commonbase.governance.wide;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * Pure decision tests for the startup-recovery target verification (M9): a
 * PENDING switch is adopted only when the physical table matches the table the
 * build would have produced (comment, column set and column comments). Foreign
 * or modified tables must never be claimed.
 */
class WideTableTargetInspectorTest {

    @Test
    void matchingTableRequiresExactCommentsAndColumnSetPostgres() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("id", "客户主键");
        expected.put("Name", "客户名称");
        WideTableTargetInspector.TargetState state = state("客户宽表 - 说明", expected, false, false);

        assertThat(WideTableTargetInspector.matchesMaterializedTable(
                state, "POSTGRESQL", "客户宽表 - 说明", expected)).isTrue();
        // PostgreSQL identifiers are exact: a case-only column difference does not match.
        assertThat(WideTableTargetInspector.matchesMaterializedTable(
                state, "POSTGRESQL", "客户宽表 - 说明", Map.of("id", "客户主键", "name", "客户名称")))
                .isFalse();
        // A different table comment means a foreign table.
        assertThat(WideTableTargetInspector.matchesMaterializedTable(
                state, "POSTGRESQL", "别的表", expected)).isFalse();
        // A changed column comment also fails verification.
        assertThat(WideTableTargetInspector.matchesMaterializedTable(
                state, "POSTGRESQL", "客户宽表 - 说明", Map.of("id", "客户主键", "Name", "changed")))
                .isFalse();
        // Extra/missing columns do not match.
        assertThat(WideTableTargetInspector.matchesMaterializedTable(
                state, "POSTGRESQL", "客户宽表 - 说明", Map.of("id", "客户主键"))).isFalse();
        assertThat(WideTableTargetInspector.matchesMaterializedTable(
                state, "POSTGRESQL", "客户宽表 - 说明",
                Map.of("id", "客户主键", "Name", "客户名称", "extra", "x"))).isFalse();
        // Missing table never matches.
        assertThat(WideTableTargetInspector.matchesMaterializedTable(
                new WideTableTargetInspector.TargetState(
                        false, "wide_tgt", "t", null, Map.of(), false, false),
                "POSTGRESQL", "客户宽表 - 说明", expected)).isFalse();
    }

    @Test
    void mysqlColumnNamesMatchCaseInsensitivelyButTableCommentMustMatch() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("id", "客户主键");
        expected.put("Name", "客户名称");
        WideTableTargetInspector.TargetState actual = state(
                "客户宽表 - 说明", Map.of("ID", "客户主键", "NAME", "客户名称"), false, false);

        assertThat(WideTableTargetInspector.matchesMaterializedTable(
                actual, "MYSQL", "客户宽表 - 说明", expected)).isTrue();
        assertThat(WideTableTargetInspector.matchesMaterializedTable(
                actual, "MYSQL", "other comment", expected)).isFalse();
    }

    @Test
    void expectedColumnCommentsUseFieldDescriptionOrNameFallback() {
        List<WideTableBuildRepository.FieldRow> fields = List.of(
                new WideTableBuildRepository.FieldRow(UUID.randomUUID(), "id", "客户主键", true),
                new WideTableBuildRepository.FieldRow(UUID.randomUUID(), "name", "  ", true),
                new WideTableBuildRepository.FieldRow(UUID.randomUUID(), "removed", "deleted", false));
        Map<String, String> expected = WideTableTargetInspector.expectedColumnComments(fields);
        assertThat(expected).containsOnlyKeys("id", "name");
        assertThat(expected).containsEntry("id", "客户主键");
        // Blank description falls back to the field name, matching the materializer.
        assertThat(expected).containsEntry("name", "name");
    }

    private static WideTableTargetInspector.TargetState state(
            String tableComment,
            Map<String, String> columns,
            boolean temp,
            boolean swap) {
        return new WideTableTargetInspector.TargetState(
                true, "wide_tgt", "wide_target", tableComment, columns, temp, swap);
    }
}
