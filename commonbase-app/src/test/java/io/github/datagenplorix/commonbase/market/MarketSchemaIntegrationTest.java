package io.github.datagenplorix.commonbase.market;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Verifies the V8 market migration on the real test database: the four market
 * tables exist, every table/column has a comment, the database itself is
 * commented, and the 20 seeded menu/API resources are present with the
 * expected hierarchy. Read-only; touches no test data.
 */
@MarketIntegrationTest
class MarketSchemaIntegrationTest {

    private static final List<String> MARKET_TABLES = List.of(
            "mkt_product", "mkt_product_version", "mkt_product_application", "mkt_product_grant");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void marketTablesAndColumnsAreCommented() {
        for (String table : MARKET_TABLES) {
            String qualified = "public." + table;
            Boolean exists = jdbcTemplate.queryForObject(
                    "select to_regclass(?) is not null", Boolean.class, qualified);
            assertThat(exists).as("table %s", table).isTrue();
            String tableComment = jdbcTemplate.queryForObject(
                    "select obj_description(?::regclass, 'pg_class')", String.class, qualified);
            assertThat(tableComment).as("table comment for %s", table).isNotBlank();
        }
        Long missingColumnComments = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.columns c"
                        + " where c.table_schema = 'public'"
                        + " and c.table_name in ('mkt_product', 'mkt_product_version',"
                        + " 'mkt_product_application', 'mkt_product_grant')"
                        + " and col_description(('public.' || c.table_name)::regclass, c.ordinal_position) is null",
                Long.class);
        assertThat(missingColumnComments).as("market columns without comment").isZero();
        Long columnCount = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.columns c"
                        + " where c.table_schema = 'public'"
                        + " and c.table_name in ('mkt_product', 'mkt_product_version',"
                        + " 'mkt_product_application', 'mkt_product_grant')",
                Long.class);
        // V9 adds mkt_product_version.field_bindings (frozen per-version field
        // binding snapshot) on top of the 53 V8 columns.
        assertThat(columnCount).as("market column count").isEqualTo(54L);
    }

    @Test
    void v9AddsNullableFieldBindingsSnapshotColumnWithComment() {
        Map<String, Object> column = jdbcTemplate.queryForMap(
                "select data_type, is_nullable, character_maximum_length"
                        + " from information_schema.columns"
                        + " where table_schema = 'public' and table_name = 'mkt_product_version'"
                        + " and column_name = 'field_bindings'");
        assertThat(column).containsEntry("data_type", "text").containsEntry("is_nullable", "YES");
        String comment = jdbcTemplate.queryForObject(
                "select col_description('public.mkt_product_version'::regclass,"
                        + " (select ordinal_position from information_schema.columns"
                        + " where table_schema = 'public' and table_name = 'mkt_product_version'"
                        + " and column_name = 'field_bindings'))",
                String.class);
        assertThat(comment).isNotBlank();
        assertThat(comment).contains("fieldId").contains("fieldName").contains("sourceColumnId");
        // Legacy rows (pre-V9) may be null; fail-closed handling is exercised by
        // ProductVersionBindingIntegrationTest.
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from information_schema.columns"
                        + " where table_schema = 'public' and table_name = 'mkt_product_version'"
                        + " and column_name = 'field_bindings' and is_nullable = 'YES'",
                Long.class)).isEqualTo(1L);
    }

    @Test
    void marketDatabaseHasComment() {
        String comment = jdbcTemplate.queryForObject(
                "select coalesce(shobj_description(oid, 'pg_database'), '')"
                        + " from pg_database where datname = current_database()",
                String.class);
        assertThat(comment).as("database comment on the market test database").isNotBlank();
    }

    @Test
    void v8SeedsTwentyMarketResourcesWithMenus() {
        List<Map<String, Object>> menus = jdbcTemplate.queryForList(
                "select id, code, type, path, parent_id, enabled from sys_resource"
                        + " where code like 'menu:market%' order by code");
        assertThat(menus).hasSize(5);
        assertThat(menus).extracting(row -> row.get("code")).containsExactlyInAnyOrder(
                "menu:market",
                "menu:market:catalog",
                "menu:market:products",
                "menu:market:applications",
                "menu:market:grants");
        Map<String, Object> root = menus.stream()
                .filter(row -> "menu:market".equals(row.get("code")))
                .findFirst()
                .orElseThrow();
        assertThat(root.get("path")).isEqualTo("/market");
        assertThat(root.get("parent_id")).isNull();
        long rootId = ((Number) root.get("id")).longValue();
        for (Map<String, Object> menu : menus) {
            assertThat(menu.get("type")).isEqualTo("MENU");
            assertThat(menu.get("enabled")).isEqualTo(true);
            if (!"menu:market".equals(menu.get("code"))) {
                assertThat(((Number) menu.get("parent_id")).longValue()).as("parent of %s", menu.get("code"))
                        .isEqualTo(rootId);
                assertThat((String) menu.get("path")).startsWith("/market/");
            }
        }

        List<Map<String, Object>> apis = jdbcTemplate.queryForList(
                "select code, type, parent_id, enabled from sys_resource"
                        + " where code like 'market:%' order by code");
        assertThat(apis).hasSize(15);
        assertThat(apis).extracting(row -> row.get("code")).containsExactlyInAnyOrder(
                "market:product:read",
                "market:product:create",
                "market:product:update",
                "market:product:submit",
                "market:product:review",
                "market:product:offline",
                "market:request:read",
                "market:request:create",
                "market:request:approve",
                "market:request:reject",
                "market:request:cancel",
                "market:grant:read",
                "market:grant:revoke",
                "market:delivery:query",
                "market:delivery:export");
        assertThat(apis).allSatisfy(row -> {
            assertThat(row.get("type")).isEqualTo("API");
            assertThat(row.get("parent_id")).isNull();
            assertThat(row.get("enabled")).isEqualTo(true);
        });
    }
}
