package io.github.datagenplorix.commonbase.governance.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import io.github.datagenplorix.commonbase.governance.source.GovernanceApiTestBase;
import io.github.datagenplorix.commonbase.governance.source.GovernanceIntegrationTest;

/**
 * Verifies the repository database rule: every governance table/column
 * created by V5__governance.sql has a comment, the seeded classification
 * levels and governance resources exist, and the test sample schema also
 * carries table/column comments.
 */
@GovernanceIntegrationTest
class GovernanceSchemaCommentTest extends GovernanceApiTestBase {

    @AfterEach
    void dropSampleSchema() {
        SampleMetadataSchema.drop(jdbcTemplate);
    }

    @Test
    void everyGovernanceTableAndColumnHasComment() {
        List<Map<String, Object>> tables = jdbcTemplate.queryForList(
                "select c.relname as table_name, obj_description(c.oid, 'pg_class') as table_comment "
                        + "from pg_class c join pg_namespace n on n.oid = c.relnamespace "
                        + "where n.nspname = current_schema() and c.relkind = 'r' "
                        + "and lower(c.relname) like 'gov\\_%' order by c.relname");
        assertThat(tables).extracting(row -> row.get("table_name")).containsExactlyInAnyOrder(
                "gov_asset",
                "gov_asset_index",
                "gov_classification",
                "gov_classification_assignment",
                "gov_collection",
                "gov_collection_run",
                "gov_column",
                "gov_data_source",
                "gov_lineage_edge",
                "gov_metadata_sync_run",
                "gov_quality_check_run",
                "gov_quality_result",
                "gov_quality_rule",
                "gov_wide_table_build");
        for (Map<String, Object> table : tables) {
            assertThat(table.get("table_comment"))
                    .as("table comment for %s", table.get("table_name"))
                    .isInstanceOf(String.class);
            assertThat(((String) table.get("table_comment")).isBlank())
                    .as("table comment for %s", table.get("table_name"))
                    .isFalse();
        }
        List<Map<String, Object>> columns = jdbcTemplate.queryForList(
                "select c.relname as table_name, a.attname as column_name, "
                        + "col_description(c.oid, a.attnum) as column_comment "
                        + "from pg_class c join pg_namespace n on n.oid = c.relnamespace "
                        + "join pg_attribute a on a.attrelid = c.oid "
                        + "and a.attnum > 0 and not a.attisdropped "
                        + "where n.nspname = current_schema() and c.relkind = 'r' "
                        + "and lower(c.relname) like 'gov\\_%' order by c.relname, a.attnum");
        assertThat(columns).isNotEmpty();
        for (Map<String, Object> column : columns) {
            assertThat(column.get("column_comment"))
                    .as("column comment for %s.%s", column.get("table_name"), column.get("column_name"))
                    .isInstanceOf(String.class);
            assertThat(((String) column.get("column_comment")).isBlank())
                    .as("column comment for %s.%s", column.get("table_name"), column.get("column_name"))
                    .isFalse();
        }
    }

    @Test
    void seedLevelsResourcesAndSampleSchemaCommentsExist() {
        List<Map<String, Object>> levels = jdbcTemplate.queryForList(
                "select code, name, kind, rank from gov_classification "
                        + "where kind = 'LEVEL' and code in ('L1', 'L2', 'L3', 'L4') order by rank");
        assertThat(levels).hasSize(4);
        assertThat(levels).extracting(row -> row.get("code")).containsExactly("L1", "L2", "L3", "L4");
        assertThat(levels).extracting(row -> row.get("name")).containsExactly("公开", "内部", "敏感", "机密");

        List<String> governanceApiCodes = jdbcTemplate.queryForList(
                "select code from sys_resource where code like 'governance:%'", String.class);
        assertThat(governanceApiCodes).contains(
                "governance:source:read", "governance:source:create", "governance:source:update",
                "governance:source:delete", "governance:source:test", "governance:source:sync",
                "governance:asset:read", "governance:asset:update",
                "governance:classification:read", "governance:classification:manage",
                "governance:model:read", "governance:model:create", "governance:model:update",
                "governance:model:delete", "governance:lineage:read", "governance:lineage:manage",
                "governance:quality:read", "governance:quality:manage", "governance:quality:run",
                "governance:collection:read", "governance:collection:create",
                "governance:collection:update", "governance:collection:delete",
                "governance:collection:run", "governance:wide-table:read",
                "governance:wide-table:build");
        Long menuCount = jdbcTemplate.queryForObject(
                "select count(*) from sys_resource where code in ("
                        + "'menu:governance', 'menu:governance:sources', 'menu:governance:catalog', "
                        + "'menu:governance:models', 'menu:governance:lineage', 'menu:governance:quality', "
                        + "'menu:governance:collections')",
                Long.class);
        assertThat(menuCount).isEqualTo(7L);

        SampleMetadataSchema.create(jdbcTemplate);
        String schemaComment = jdbcTemplate.queryForObject(
                "select obj_description(n.oid, 'pg_namespace') from pg_namespace n where n.nspname = ?",
                String.class,
                SampleMetadataSchema.SCHEMA);
        assertThat(schemaComment).isNotBlank();
        List<Map<String, Object>> sampleTables = jdbcTemplate.queryForList(
                "select c.relname as table_name, obj_description(c.oid, 'pg_class') as table_comment "
                        + "from pg_class c join pg_namespace n on n.oid = c.relnamespace "
                        + "where n.nspname = ? and c.relkind in ('r', 'v', 'm', 'p')",
                SampleMetadataSchema.SCHEMA);
        assertThat(sampleTables).extracting(row -> row.get("table_name"))
                .contains("orders", "customers", "events", "mv_order_stats", "v_order_summary");
        for (Map<String, Object> table : sampleTables) {
            assertThat(table.get("table_comment"))
                    .as("sample table comment for %s", table.get("table_name"))
                    .isInstanceOf(String.class);
            assertThat(((String) table.get("table_comment")).isBlank()).isFalse();
        }
        List<Map<String, Object>> sampleColumns = jdbcTemplate.queryForList(
                "select c.relname as table_name, a.attname as column_name, "
                        + "col_description(c.oid, a.attnum) as column_comment "
                        + "from pg_class c join pg_namespace n on n.oid = c.relnamespace "
                        + "join pg_attribute a on a.attrelid = c.oid "
                        + "and a.attnum > 0 and not a.attisdropped "
                        + "where n.nspname = ? and c.relkind in ('r', 'v', 'm', 'p')",
                SampleMetadataSchema.SCHEMA);
        assertThat(sampleColumns).isNotEmpty();
        for (Map<String, Object> column : sampleColumns) {
            assertThat(column.get("column_comment"))
                    .as("sample column comment for %s.%s", column.get("table_name"), column.get("column_name"))
                    .isInstanceOf(String.class);
            assertThat(((String) column.get("column_comment")).isBlank()).isFalse();
        }
    }
}
