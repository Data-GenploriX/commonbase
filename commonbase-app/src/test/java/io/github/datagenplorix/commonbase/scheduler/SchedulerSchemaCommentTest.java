package io.github.datagenplorix.commonbase.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Verifies the global database rule from AGENTS.md / database-standards.md:
 * every Quartz and scheduler business table and column created by
 * V4__scheduler.sql carries a comment.
 */
@SchedulerIntegrationTest
class SchedulerSchemaCommentTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void everyQuartzAndSchedulerTableAndColumnHasComment() {
        List<Map<String, Object>> tables = jdbcTemplate.queryForList(
                "select c.relname as table_name, obj_description(c.oid, 'pg_class') as table_comment "
                        + "from pg_class c join pg_namespace n on n.oid = c.relnamespace "
                        + "where n.nspname = current_schema() and c.relkind = 'r' "
                        + "and (lower(c.relname) like 'qrtz\\_%' or lower(c.relname) like 'sched\\_%') "
                        + "order by c.relname");
        assertThat(tables).as("Quartz + scheduler tables").isNotEmpty();
        assertThat(tables).hasSizeGreaterThanOrEqualTo(14);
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
                        + "and (lower(c.relname) like 'qrtz\\_%' or lower(c.relname) like 'sched\\_%') "
                        + "order by c.relname, a.attnum");
        assertThat(columns).as("Quartz + scheduler columns").isNotEmpty();
        for (Map<String, Object> column : columns) {
            assertThat(column.get("column_comment"))
                    .as("column comment for %s.%s", column.get("table_name"), column.get("column_name"))
                    .isInstanceOf(String.class);
            assertThat(((String) column.get("column_comment")).isBlank())
                    .as("column comment for %s.%s", column.get("table_name"), column.get("column_name"))
                    .isFalse();
        }
    }
}
