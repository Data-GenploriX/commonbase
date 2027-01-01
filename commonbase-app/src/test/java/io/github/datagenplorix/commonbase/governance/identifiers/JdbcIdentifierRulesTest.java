package io.github.datagenplorix.commonbase.governance.identifiers;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Unit coverage for the dialect-aware identifier rules (M10b): PostgreSQL
 * quoted identifiers are exact; MySQL column names are always case-insensitive
 * and table/schema names follow {@code lower_case_table_names}.
 */
class JdbcIdentifierRulesTest {

    @Test
    void postgresIdentifiersAreExact() {
        assertThat(JdbcIdentifierRules.columnEquals("POSTGRESQL", "ID", "id")).isFalse();
        assertThat(JdbcIdentifierRules.columnEquals("POSTGRESQL", "id", "id")).isTrue();
        assertThat(JdbcIdentifierRules.tableOrSchemaEquals("POSTGRESQL", 0, "Orders", "orders")).isFalse();
        assertThat(JdbcIdentifierRules.relationEquals(
                "POSTGRESQL", 0, "public", "Orders", "public", "orders")).isFalse();
        assertThat(JdbcIdentifierRules.relationEquals(
                "POSTGRESQL", 0, "public", "Orders", "public", "Orders")).isTrue();
    }

    @Test
    void mysqlColumnsAreCaseInsensitiveRegardlessOfTableMode() {
        assertThat(JdbcIdentifierRules.columnEquals("MYSQL", "ID", "id")).isTrue();
        assertThat(JdbcIdentifierRules.columnEquals("MYSQL", "Name", "NAME")).isTrue();
        assertThat(JdbcIdentifierRules.columnEquals("MYSQL", "a", "b")).isFalse();
    }

    @Test
    void mysqlTableNamesFollowLowerCaseTableNames() {
        // lower_case_table_names=0 (Linux default): table/database names are exact.
        assertThat(JdbcIdentifierRules.tableOrSchemaEquals("MYSQL", 0, "Orders", "orders")).isFalse();
        // lower_case_table_names=1/2: names compare case-insensitively.
        assertThat(JdbcIdentifierRules.tableOrSchemaEquals("MYSQL", 1, "Orders", "orders")).isTrue();
        assertThat(JdbcIdentifierRules.tableOrSchemaEquals("MYSQL", 2, "Orders", "orders")).isTrue();
        assertThat(JdbcIdentifierRules.relationEquals(
                "MYSQL", 1, "Shop", "Orders", "shop", "orders")).isTrue();
        assertThat(JdbcIdentifierRules.relationEquals(
                "MYSQL", 0, "Shop", "Orders", "shop", "orders")).isFalse();
        assertThat(JdbcIdentifierRules.mysqlCaseInsensitiveTableNames(0)).isFalse();
        assertThat(JdbcIdentifierRules.mysqlCaseInsensitiveTableNames(1)).isTrue();
        assertThat(JdbcIdentifierRules.mysqlCaseInsensitiveTableNames(2)).isTrue();
    }

    @Test
    void nullIdentifiersNeverMatch() {
        assertThat(JdbcIdentifierRules.columnEquals("POSTGRESQL", null, "id")).isFalse();
        assertThat(JdbcIdentifierRules.columnEquals("MYSQL", "id", null)).isFalse();
        assertThat(JdbcIdentifierRules.tableOrSchemaEquals("POSTGRESQL", 0, null, "id")).isFalse();
        assertThat(JdbcIdentifierRules.relationEquals("MYSQL", 1, null, "t", "s", "t")).isFalse();
    }
}
