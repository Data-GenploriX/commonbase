package io.github.datagenplorix.commonbase.governance.collection;

import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.SOURCE_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.TARGET_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.collectionBody;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.model.GovernanceIntegrationTest;

/**
 * H4 against real PostgreSQL: a collection must never copy a relation onto
 * itself. Covered here:
 *
 * <ul>
 *   <li>physical table self-copy is rejected at definition time (same data
 *       source as well as a second {@code gov_data_source} row with an
 *       identical JDBC URL) and at update time, for both {@code FULL_OVERWRITE}
 *       and {@code APPEND};</li>
 *   <li>a definition that bypassed validation (legacy row) still fails before
 *       any target write for both write modes;</li>
 *   <li>a same-source view that reads the target table is rejected at
 *       definition time (directly and through a view-on-view chain), and a
 *       view that is replaced to read the target after validation fails before
 *       any target row is deleted or inserted;</li>
 *   <li>a same-source view that does <em>not</em> read the target table and a
 *       same-source table → different table copy remain legal, proving the
 *       guard does not blanket-reject unrelated collections.</li>
 * </ul>
 */
@GovernanceIntegrationTest
class CollectionSelfCopyIntegrationTest {

    private static final String FULL_OVERWRITE = "FULL_OVERWRITE";
    private static final String APPEND = "APPEND";
    private static final List<String> ORDER_COLUMNS = List.of("id", "order_no", "amount", "note");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private long sourceId;
    private long targetSourceId;
    private UUID ordersAssetId;
    private final List<UUID> createdCollections = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        CollectionTestSupport.recreateSchemas(jdbcTemplate);
        sourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("self-src"), testJdbcUrl, testDbUsername, testDbPassword);
        targetSourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("self-tgt"), testJdbcUrl, testDbUsername, testDbPassword);
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        ordersAssetId = CollectionTestSupport.findPhysicalAssetId(
                jdbcTemplate, sourceId, SOURCE_SCHEMA, "orders");
    }

    @AfterEach
    void tearDown() {
        for (UUID collectionId : createdCollections) {
            CollectionTestSupport.cleanupCollection(jdbcTemplate, collectionId);
        }
        cleanupSource(jdbcTemplate, sourceId);
        cleanupSource(jdbcTemplate, targetSourceId);
        CollectionTestSupport.dropSchemas(jdbcTemplate);
    }

    @Test
    void physicalTableSelfCopyIsRejectedAtDefinitionForBothWriteModesAndBeforeExecution() {
        for (String mode : List.of(FULL_OVERWRITE, APPEND)) {
            // Same data source as the source asset.
            assertRejected(post(
                    restTemplate,
                    "/api/v1/governance/collections",
                    collectionBody(
                            unique("self-same"), "自复制采集", null, ordersAssetId, sourceId,
                            SOURCE_SCHEMA, "orders", mode, true, true),
                    adminToken), "same relation", "gov_c_source.orders");
            // The other gov_data_source row has the same JDBC URL, so it reaches the
            // same physical table (e.g. separate read/write credentials).
            assertRejected(post(
                    restTemplate,
                    "/api/v1/governance/collections",
                    collectionBody(
                            unique("self-url"), "同库自复制采集", null, ordersAssetId, targetSourceId,
                            SOURCE_SCHEMA, "orders", mode, true, true),
                    adminToken), "same relation", "gov_c_source.orders");
        }
        assertThat(count(
                "SELECT COUNT(*) FROM gov_collection WHERE target_table_name = 'orders'"
                        + " AND target_source_id IN (?, ?)",
                sourceId, targetSourceId)).isZero();
        assertThat(orderCount()).isEqualTo(3L);

        // Update cannot turn an existing legal definition into a self-copy.
        UUID collectionId = createCollection(
                ordersAssetId, targetSourceId, TARGET_SCHEMA, "orders_updated_target", FULL_OVERWRITE);
        assertRejected(put(
                restTemplate,
                "/api/v1/governance/collections/" + collectionId,
                collectionBody(
                        null, "自复制更新", null, ordersAssetId, sourceId,
                        SOURCE_SCHEMA, "orders", APPEND, true, true),
                adminToken), "same relation");
        assertThat(get(restTemplate, "/api/v1/governance/collections/" + collectionId, adminToken).getBody())
                .containsEntry("targetSchemaName", TARGET_SCHEMA)
                .containsEntry("targetTableName", "orders_updated_target")
                .containsEntry("writeMode", FULL_OVERWRITE);

        // A row that bypassed definition validation (legacy data or a direct DB
        // write) is still refused by the execution pre-check before any target
        // DDL/DML, for both write modes.
        UUID legacy = insertLegacyCollection(sourceId, SOURCE_SCHEMA, "orders", FULL_OVERWRITE);
        Map<String, Object> fullRun = runAndAwait(legacy);
        assertThat(fullRun)
                .containsEntry("status", "FAILED")
                .containsEntry("rowsRead", 0)
                .containsEntry("rowsWritten", 0);
        assertThat(String.valueOf(fullRun.get("errorMessage")))
                .contains("same relation")
                .contains("gov_c_source.orders");
        assertThat(orderCount()).isEqualTo(3L);
        jdbcTemplate.update("UPDATE gov_collection SET write_mode = ? WHERE id = ?", APPEND, legacy);
        Map<String, Object> appendRun = runAndAwait(legacy);
        assertThat(appendRun)
                .containsEntry("status", "FAILED")
                .containsEntry("rowsRead", 0)
                .containsEntry("rowsWritten", 0);
        assertThat(String.valueOf(appendRun.get("errorMessage"))).contains("same relation");
        assertThat(orderCount()).isEqualTo(3L);

        // Same data source but a different target relation remains a legal copy.
        UUID legal = createCollection(
                ordersAssetId, sourceId, SOURCE_SCHEMA, "orders_same_source_copy", FULL_OVERWRITE);
        Map<String, Object> legalRun = runAndAwait(legal);
        assertThat(legalRun)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 3)
                .containsEntry("rowsWritten", 3);
        assertThat(count("SELECT COUNT(*) FROM " + SOURCE_SCHEMA + ".orders_same_source_copy"))
                .isEqualTo(3L);
    }

    @Test
    void sameSourceViewReadingTheTargetTableIsRejectedAtDefinition() {
        createOrdersLikeTarget("orders_view_target", "同源视图覆盖目标表");
        insertTargetRow("orders_view_target", 101L, "KEEP-1", "5.00", "below threshold");
        insertTargetRow("orders_view_target", 102L, "BIG-2", "50.00", "above threshold");

        // The view only returns rows above the threshold. Without the guard a
        // FULL_OVERWRITE would silently drop KEEP-1 and an APPEND would duplicate
        // BIG-2 (the source query reads the table that is being overwritten).
        jdbcTemplate.execute("CREATE VIEW " + SOURCE_SCHEMA + ".v_orders_over_target AS"
                + " SELECT id, order_no, amount, note FROM " + TARGET_SCHEMA
                + ".orders_view_target WHERE amount > 20");
        commentView("v_orders_over_target");
        // View-on-view chain: dependency detection must be transitive.
        jdbcTemplate.execute("CREATE VIEW " + SOURCE_SCHEMA + ".v_orders_over_target_wrap AS"
                + " SELECT id, order_no, amount, note FROM " + SOURCE_SCHEMA + ".v_orders_over_target");
        commentView("v_orders_over_target_wrap");
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        UUID viewAssetId = findViewAsset("v_orders_over_target");
        UUID wrapperAssetId = findViewAsset("v_orders_over_target_wrap");

        for (UUID viewAsset : List.of(viewAssetId, wrapperAssetId)) {
            for (String mode : List.of(FULL_OVERWRITE, APPEND)) {
                // Target on the same data source as the source view.
                assertRejected(post(
                        restTemplate,
                        "/api/v1/governance/collections",
                        collectionBody(
                                unique("view-self"), "同源视图采集", null, viewAsset, sourceId,
                                TARGET_SCHEMA, "orders_view_target", mode, true, true),
                        adminToken), "references target table", "orders_view_target");
                // Target reached through the other data source row on the same database.
                assertRejected(post(
                        restTemplate,
                        "/api/v1/governance/collections",
                        collectionBody(
                                unique("view-url"), "同库视图采集", null, viewAsset, targetSourceId,
                                TARGET_SCHEMA, "orders_view_target", mode, true, true),
                        adminToken), "references target table", "orders_view_target");
            }
        }
        assertThat(count(
                "SELECT COUNT(*) FROM gov_collection WHERE target_table_name = 'orders_view_target'"))
                .isZero();
        assertThat(targetRowCount("orders_view_target")).isEqualTo(2L);
        assertThat(targetOrderNumbers("orders_view_target")).containsExactly("KEEP-1", "BIG-2");
    }

    @Test
    void sameSourceViewThatDoesNotReadTheTargetIsStillAllowed() {
        jdbcTemplate.execute("CREATE VIEW " + SOURCE_SCHEMA + ".v_orders_safe AS"
                + " SELECT id, order_no, amount, note FROM " + SOURCE_SCHEMA + ".orders"
                + " WHERE amount > 10");
        commentView("v_orders_safe");
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        UUID viewAssetId = findViewAsset("v_orders_safe");

        UUID collectionId = createCollection(
                viewAssetId, sourceId, TARGET_SCHEMA, "v_orders_safe_copy", FULL_OVERWRITE);
        Map<String, Object> firstRun = runAndAwait(collectionId);
        assertThat(firstRun)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 3)
                .containsEntry("rowsWritten", 3);
        assertThat(count("SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".v_orders_safe_copy"))
                .isEqualTo(3L);

        // Second run: the target table now exists, but the view still only reads
        // the source table, so the dependency probe must allow the overwrite.
        jdbcTemplate.update("INSERT INTO " + TARGET_SCHEMA
                + ".v_orders_safe_copy (id, order_no, amount, note) VALUES (999, 'STALE', 99.00, 'stale')");
        Map<String, Object> secondRun = runAndAwait(collectionId);
        assertThat(secondRun)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 3)
                .containsEntry("rowsWritten", 3);
        assertThat(count("SELECT COUNT(*) FROM " + TARGET_SCHEMA
                + ".v_orders_safe_copy WHERE order_no = 'STALE'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".v_orders_safe_copy"))
                .isEqualTo(3L);
    }

    @Test
    void viewReplacedToReadTheTargetTableFailsBeforeAnyWrite() {
        createOrdersLikeTarget("orders_evolving_target", "运行前变化的目标表");
        insertTargetRow("orders_evolving_target", 201L, "KEEP-1", "5.00", "below threshold");
        insertTargetRow("orders_evolving_target", 202L, "BIG-2", "50.00", "above threshold");

        // Initially the view reads only the unrelated source table, so both
        // definitions are accepted.
        jdbcTemplate.execute("CREATE VIEW " + SOURCE_SCHEMA + ".v_orders_evolving AS"
                + " SELECT id, order_no, amount, note FROM " + SOURCE_SCHEMA + ".orders"
                + " WHERE amount > 20");
        commentView("v_orders_evolving");
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        UUID viewAssetId = findViewAsset("v_orders_evolving");
        UUID fullCollection = createCollection(
                viewAssetId, sourceId, TARGET_SCHEMA, "orders_evolving_target", FULL_OVERWRITE);
        UUID appendCollection = createCollection(
                viewAssetId, sourceId, TARGET_SCHEMA, "orders_evolving_target", APPEND);

        // The view is replaced after the definitions passed validation and now
        // reads the target table it writes to.
        jdbcTemplate.execute("CREATE OR REPLACE VIEW " + SOURCE_SCHEMA + ".v_orders_evolving AS"
                + " SELECT id, order_no, amount, note FROM " + TARGET_SCHEMA
                + ".orders_evolving_target WHERE amount > 20");

        Map<String, Object> fullRun = runAndAwait(fullCollection);
        assertThat(fullRun)
                .containsEntry("status", "FAILED")
                .containsEntry("rowsRead", 0)
                .containsEntry("rowsWritten", 0);
        assertThat(String.valueOf(fullRun.get("errorMessage")))
                .contains("references target table")
                .contains("orders_evolving_target")
                .doesNotContain(testDbPassword);
        assertThat(targetRowCount("orders_evolving_target")).isEqualTo(2L);
        assertThat(targetOrderNumbers("orders_evolving_target")).containsExactly("KEEP-1", "BIG-2");

        Map<String, Object> appendRun = runAndAwait(appendCollection);
        assertThat(appendRun)
                .containsEntry("status", "FAILED")
                .containsEntry("rowsRead", 0)
                .containsEntry("rowsWritten", 0);
        assertThat(String.valueOf(appendRun.get("errorMessage")))
                .contains("references target table")
                .contains("orders_evolving_target");
        // Neither the delete of FULL_OVERWRITE nor the duplicate insert of APPEND
        // happened: the target still has exactly the two original rows.
        assertThat(targetRowCount("orders_evolving_target")).isEqualTo(2L);
        assertThat(count("SELECT COUNT(*) FROM " + TARGET_SCHEMA
                + ".orders_evolving_target WHERE order_no = 'BIG-2'")).isEqualTo(1L);
        assertThat(targetOrderNumbers("orders_evolving_target")).containsExactly("KEEP-1", "BIG-2");
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private UUID createCollection(
            UUID sourceAssetId,
            long targetSource,
            String targetSchema,
            String targetTable,
            String writeMode) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/collections",
                collectionBody(
                        unique("col"), "自复制防护采集", null, sourceAssetId, targetSource,
                        targetSchema, targetTable, writeMode, true, true),
                adminToken);
        assertThat(created.getStatusCode()).as("create collection: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID id = UUID.fromString((String) created.getBody().get("id"));
        createdCollections.add(id);
        return id;
    }

    /** Inserts a definition row directly, bypassing the API validation guard. */
    private UUID insertLegacyCollection(
            long targetSource, String targetSchema, String targetTable, String writeMode) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO gov_collection (id, code, name, description, source_asset_id,"
                        + " target_source_id, target_schema_name, target_table_name, write_mode,"
                        + " create_target, enabled, created_by, updated_by, created_at, updated_at)"
                        + " VALUES (?, ?, ?, NULL, ?, ?, ?, ?, ?, TRUE, TRUE, 'self-copy-test',"
                        + " 'self-copy-test', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                id,
                unique("legacy-self"),
                "旁路校验的自复制采集",
                ordersAssetId,
                targetSource,
                targetSchema,
                targetTable,
                writeMode);
        createdCollections.add(id);
        return id;
    }

    private void assertRejected(ResponseEntity<Map<String, Object>> response, String... messageFragments) {
        assertThat(response.getStatusCode())
                .as("self-copy rejection body: %s", response.getBody())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).containsEntry("error", "bad_request");
        String message = String.valueOf(response.getBody().get("message"));
        assertThat(message).contains(messageFragments);
    }

    private Map<String, Object> runAndAwait(UUID collectionId) {
        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate,
                "/api/v1/governance/collections/" + collectionId + "/run",
                Map.of(),
                adminToken);
        assertThat(triggered.getStatusCode()).as("run trigger: %s", triggered.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID runId = UUID.fromString((String) triggered.getBody().get("runId"));
        return CollectionTestSupport.awaitCollectionRun(restTemplate, adminToken, collectionId, runId);
    }

    private void createOrdersLikeTarget(String table, String tableComment) {
        jdbcTemplate.execute("CREATE TABLE " + TARGET_SCHEMA + "." + table + " ("
                + "id BIGINT NOT NULL, order_no VARCHAR(64) NOT NULL,"
                + " amount NUMERIC(12,2) NOT NULL, note TEXT)");
        jdbcTemplate.execute("COMMENT ON TABLE " + TARGET_SCHEMA + "." + table + " IS '"
                + tableComment.replace("'", "''") + "'");
        for (String column : ORDER_COLUMNS) {
            jdbcTemplate.execute("COMMENT ON COLUMN " + TARGET_SCHEMA + "." + table + "." + column
                    + " IS '" + column + " column'");
        }
    }

    private void insertTargetRow(
            String table, long id, String orderNo, String amount, String note) {
        jdbcTemplate.update("INSERT INTO " + TARGET_SCHEMA + "." + table
                        + " (id, order_no, amount, note) VALUES (?, ?, ?, ?)",
                id, orderNo, new BigDecimal(amount), note);
    }

    private void commentView(String view) {
        jdbcTemplate.execute("COMMENT ON VIEW " + SOURCE_SCHEMA + "." + view + " IS '采集来源测试视图'");
        for (String column : ORDER_COLUMNS) {
            jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + "." + view + "." + column
                    + " IS '" + column + " column'");
        }
    }

    private UUID findViewAsset(String view) {
        UUID id = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_asset WHERE source_id = ? AND schema_name = ?"
                        + " AND physical_name = ? AND asset_type = 'PHYSICAL_VIEW'",
                UUID.class,
                sourceId,
                SOURCE_SCHEMA,
                view);
        assertThat(id).as("PHYSICAL_VIEW asset for %s", view).isNotNull();
        return id;
    }

    private long orderCount() {
        return count("SELECT COUNT(*) FROM " + SOURCE_SCHEMA + ".orders");
    }

    private long targetRowCount(String table) {
        return count("SELECT COUNT(*) FROM " + TARGET_SCHEMA + "." + table);
    }

    private List<String> targetOrderNumbers(String table) {
        return jdbcTemplate.queryForList(
                "SELECT order_no FROM " + TARGET_SCHEMA + "." + table + " ORDER BY id", String.class);
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }
}
