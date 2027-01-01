package io.github.datagenplorix.commonbase.system.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Verifies the append-only V11 menu seed for the data policy UI (M4).
 *
 * <p>V11 only adds the {@code menu:system:data-policies} MENU resource under
 * {@code menu:system}; the four {@code system:policy:*} API resources already
 * come from V2. The resource is inserted without an explicit id so it cannot
 * collide with ids created by later menu seeds.</p>
 */
@PolicyIntegrationTest
class DataPolicyMenuMigrationIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void v11AddsDataPolicyMenuUnderSystem() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT r.id, r.parent_id, r.code, r.name, r.type, r.path, r.method,"
                        + " r.sort_order, r.enabled, p.code AS parent_code"
                        + " FROM sys_resource r"
                        + " LEFT JOIN sys_resource p ON p.id = r.parent_id"
                        + " WHERE r.code = ?",
                "menu:system:data-policies");

        assertThat(rows).hasSize(1);
        Map<String, Object> menu = rows.get(0);
        assertThat(menu.get("parent_code")).isEqualTo("menu:system");
        assertThat(menu.get("name")).isEqualTo("数据策略");
        assertThat(menu.get("type")).isEqualTo("MENU");
        assertThat(menu.get("path")).isEqualTo("/system/data-policies");
        assertThat(menu.get("method")).isNull();
        assertThat(((Number) menu.get("sort_order")).intValue()).isEqualTo(60);
        assertThat(menu.get("enabled")).isEqualTo(true);
        assertThat(((Number) menu.get("parent_id")).longValue()).isPositive();
    }

    @Test
    void existingDataPolicyApiResourcesRemainUnchanged() {
        List<Map<String, Object>> apiResources = jdbcTemplate.queryForList(
                "SELECT code, type, parent_id, enabled FROM sys_resource"
                        + " WHERE code LIKE 'system:policy:%' ORDER BY sort_order");

        assertThat(apiResources)
                .extracting(row -> row.get("code"))
                .containsExactly(
                        "system:policy:read",
                        "system:policy:create",
                        "system:policy:update",
                        "system:policy:delete");
        assertThat(apiResources).allSatisfy(row -> {
            assertThat(row.get("type")).isEqualTo("API");
            assertThat(row.get("parent_id")).isNull();
            assertThat(row.get("enabled")).isEqualTo(true);
        });
    }
}
