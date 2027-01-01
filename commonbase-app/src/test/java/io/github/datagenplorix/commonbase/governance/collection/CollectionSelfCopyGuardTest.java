package io.github.datagenplorix.commonbase.governance.collection;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.governance.source.DataSourceUnavailableException;

/**
 * Unit coverage for the collection self-copy policy: same physical relation
 * detection (same data source row or identically configured row), identifier
 * case rules, the MySQL conservative same-source view rule and the
 * conservative behaviour when the PostgreSQL view dependency probe cannot run.
 * The PostgreSQL catalog probe itself is exercised against a real database in
 * {@link CollectionSelfCopyIntegrationTest}.
 */
class CollectionSelfCopyGuardTest {

    private static final String PG_URL = "jdbc:postgresql://db.example:5432/commonbase";
    private static final String PG_OTHER_URL = "jdbc:postgresql://db.example:5432/other";
    private static final String MYSQL_URL = "jdbc:mysql://db.example:3306/commonbase";

    /** Guard whose probe must never be reached by the cases using it. */
    private static final CollectionSelfCopyGuard NO_PROBE = new CollectionSelfCopyGuard(dataSourceId -> {
        throw new AssertionError("dependency probe must not run for data source " + dataSourceId);
    });

    @Test
    void physicalTableSelfCopyIsRejectedBySameDataSourceOrIdenticalJdbcUrl() {
        CollectionRepository.AssetRef table =
                asset("PHYSICAL_TABLE", "public", "orders");
        CollectionRepository.DataSourceRef source = source(1L, "POSTGRESQL", PG_URL);

        assertThat(NO_PROBE.selfCopyViolation(table, source, source, " public ", " orders "))
                .contains("same relation")
                .contains("public.orders")
                .contains("onto itself");

        // Two gov_data_source rows (different ids) may point at the same database,
        // e.g. separate read/write credentials. Identical type + URL is treated as
        // the same physical database; whitespace around the URL is ignored.
        CollectionRepository.DataSourceRef sameDatabase = source(2L, "POSTGRESQL", " " + PG_URL + " ");
        assertThat(NO_PROBE.selfCopyViolation(table, source, sameDatabase, "public", "orders"))
                .contains("same relation")
                .contains("public.orders");

        // A different database, schema or table is not a self-copy.
        assertThat(NO_PROBE.selfCopyViolation(
                table, source, source(3L, "POSTGRESQL", PG_OTHER_URL), "public", "orders")).isNull();
        assertThat(NO_PROBE.selfCopyViolation(table, source, source, "other_schema", "orders")).isNull();
        assertThat(NO_PROBE.selfCopyViolation(table, source, source, "public", "orders_copy")).isNull();
        // A URL that happens to be equal does not make different source types the
        // same physical database.
        assertThat(NO_PROBE.selfCopyViolation(
                table, source, source(4L, "MYSQL", PG_URL), "public", "orders")).isNull();
    }

    @Test
    void postgresIdentifiersAreExactWhileMysqlIsCaseInsensitive() {
        CollectionRepository.DataSourceRef postgres = source(1L, "POSTGRESQL", PG_URL);
        CollectionRepository.AssetRef postgresTable =
                asset("PHYSICAL_TABLE", "public", "orders");
        // Quoted PostgreSQL identifiers are case-sensitive: ORDERS is another table.
        assertThat(NO_PROBE.selfCopyViolation(postgresTable, postgres, postgres, "public", "ORDERS"))
                .isNull();

        CollectionRepository.DataSourceRef mysql = source(5L, "MYSQL", MYSQL_URL);
        CollectionRepository.AssetRef mysqlTable =
                asset("PHYSICAL_TABLE", "shop", "Orders");
        // MySQL name case sensitivity depends on lower_case_table_names, so the
        // guard refuses case-only variants conservatively.
        assertThat(NO_PROBE.selfCopyViolation(mysqlTable, mysql, mysql, "SHOP", "orders"))
                .contains("same relation")
                .contains("shop.Orders");
    }

    @Test
    void sameSourceMysqlViewToTableIsRejectedConservatively() {
        CollectionRepository.DataSourceRef mysql = source(5L, "MYSQL", MYSQL_URL);
        CollectionRepository.AssetRef view = asset("PHYSICAL_VIEW", "shop", "v_orders");

        assertThat(NO_PROBE.selfCopyViolation(view, mysql, mysql, "shop", "orders_copy"))
                .contains("view dependencies cannot be verified")
                .contains("shop.v_orders")
                .contains("shop.orders_copy");
        // An identically configured second data source row is still the same
        // physical database, so the conservative rule applies there too.
        assertThat(NO_PROBE.selfCopyViolation(
                view, mysql, source(6L, "MYSQL", MYSQL_URL), "shop", "orders_copy"))
                .contains("view dependencies cannot be verified");
        // A view copied to a table on a different MySQL data source is unchanged.
        assertThat(NO_PROBE.selfCopyViolation(
                view, mysql, source(7L, "MYSQL", "jdbc:mysql://other:3306/shop"), "shop", "orders_copy"))
                .isNull();
    }

    @Test
    void postgresViewProbeFailureIsRejectedConservatively() {
        CollectionRepository.DataSourceRef postgres = source(1L, "POSTGRESQL", PG_URL);
        CollectionRepository.AssetRef view = asset("PHYSICAL_VIEW", "public", "v_orders");
        CollectionSelfCopyGuard unavailable = new CollectionSelfCopyGuard(dataSourceId -> {
            throw new DataSourceUnavailableException("data source is unavailable");
        });

        assertThat(unavailable.selfCopyViolation(view, postgres, postgres, "public", "orders_copy"))
                .contains("unable to verify")
                .contains("source data source is unavailable")
                .contains("refusing the collection");
        // A view copied to a table on a different physical database needs no probe.
        assertThat(unavailable.selfCopyViolation(
                view, postgres, source(2L, "POSTGRESQL", PG_OTHER_URL), "public", "orders_copy")).isNull();
        // A view whose target is itself is caught as a same-relation self-copy
        // before any probe runs.
        assertThat(unavailable.selfCopyViolation(view, postgres, postgres, "public", "v_orders"))
                .contains("same relation");
    }

    private static CollectionRepository.AssetRef asset(String assetType, String schema, String physicalName) {
        return new CollectionRepository.AssetRef(
                UUID.randomUUID(), assetType, "code", "name", true, true, 1L, schema, physicalName);
    }

    private static CollectionRepository.DataSourceRef source(long id, String sourceType, String jdbcUrl) {
        return new CollectionRepository.DataSourceRef(id, "code-" + id, "name", sourceType, true, jdbcUrl);
    }
}
