package io.github.datagenplorix.commonbase.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Verifies the V14 database hardening on the real test schema: product version
 * pointer foreign keys, the partial unique index for pending applications, and
 * the supporting indexes that close the V14 index gaps.
 */
@Phase2IntegrationTest
class DatabaseConstraintIntegrationTest {

    private static final List<String> V14_INDEXES = List.of(
            "uk_mkt_application_pending",
            "idx_mkt_product_pending_version",
            "idx_mkt_product_published_version",
            "idx_sys_user_role_role",
            "idx_sys_resource_parent",
            "idx_sys_role_resource_resource",
            "idx_gov_metadata_sync_run_source",
            "idx_gov_asset_target_source",
            "idx_gov_classification_assignment_class",
            "idx_gov_quality_rule_column",
            "idx_mkt_product_version_dataset",
            "idx_gov_quality_result_run");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void productVersionPointersAreValidatedForeignKeys() {
        List<String> definitions = jdbcTemplate.queryForList(
                "select pg_get_constraintdef(oid) from pg_constraint"
                        + " where conrelid = 'mkt_product'::regclass"
                        + " and conname in ('fk_mkt_product_pending_version',"
                        + " 'fk_mkt_product_published_version')"
                        + " and contype = 'f' and convalidated"
                        + " order by conname",
                String.class);
        assertThat(definitions).hasSize(2);
        assertThat(definitions.get(0))
                .contains("pending_version_id")
                .contains("mkt_product_version")
                .contains("ON DELETE SET NULL");
        assertThat(definitions.get(1))
                .contains("published_version_id")
                .contains("mkt_product_version")
                .contains("ON DELETE SET NULL");
    }

    @Test
    void pendingApplicationUniqueIndexIsPartialAndUnique() {
        String definition = jdbcTemplate.queryForObject(
                "select pg_get_indexdef(i.indexrelid) from pg_index i"
                        + " join pg_class c on c.oid = i.indexrelid"
                        + " where c.relname = 'uk_mkt_application_pending'",
                String.class);
        assertThat(definition)
                .contains("UNIQUE INDEX")
                .contains("(product_id, applicant)")
                .contains("WHERE")
                .contains("status")
                .contains("PENDING");
    }

    @Test
    void v14SupportingIndexesExist() {
        String placeholders = String.join(", ", Collections.nCopies(V14_INDEXES.size(), "?"));
        List<String> found = jdbcTemplate.queryForList(
                "select indexname from pg_indexes where schemaname = current_schema()"
                        + " and indexname in (" + placeholders + ")",
                String.class,
                V14_INDEXES.toArray());
        assertThat(found).containsExactlyInAnyOrderElementsOf(V14_INDEXES);
    }
}
