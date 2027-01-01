package io.github.datagenplorix.commonbase.governance.collection;

import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.SOURCE_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.TARGET_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.collectionBody;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * M10b/M10d against real PostgreSQL:
 *
 * <ul>
 *   <li>PostgreSQL quoted identifiers are matched exactly: a source column
 *       {@code "ID"} is written to the target's {@code "ID"} column and never
 *       silently remapped to a lower-case {@code "id"} column; a target without
 *       the exact column fails with "missing column".</li>
 *   <li>Refused collection triggers (disabled collection / active run) and
 *       startup-recovery transitions write audit events with stable reason
 *       codes.</li>
 * </ul>
 *
 * MySQL engine/case rules are unit-tested ({@link CollectionMySqlTargetRulesTest},
 * {@link io.github.datagenplorix.commonbase.governance.identifiers.JdbcIdentifierRulesTest})
 * because the isolated compose environment has no MySQL server.
 */
@GovernanceIntegrationTest
class CollectionCaseAndAuditIntegrationTest {

    private static final String FULL_OVERWRITE = "FULL_OVERWRITE";

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CollectionRunStartupRecovery collectionRunStartupRecovery;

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
    private final List<UUID> recoveryAuditRuns = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        CollectionTestSupport.recreateSchemas(jdbcTemplate);
        sourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("case-src"), testJdbcUrl, testDbUsername, testDbPassword);
        targetSourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("case-tgt"), testJdbcUrl, testDbUsername, testDbPassword);
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        ordersAssetId = CollectionTestSupport.findPhysicalAssetId(
                jdbcTemplate, sourceId, SOURCE_SCHEMA, "orders");
    }

    @AfterEach
    void tearDown() {
        for (UUID runId : recoveryAuditRuns) {
            jdbcTemplate.update(
                    "DELETE FROM audit_log WHERE actor = 'system:collection-recovery'"
                            + " AND resource_type = 'collection_run' AND resource_id = ?",
                    runId.toString());
        }
        for (UUID collectionId : createdCollections) {
            CollectionTestSupport.cleanupCollection(jdbcTemplate, collectionId);
        }
        cleanupSource(jdbcTemplate, sourceId);
        cleanupSource(jdbcTemplate, targetSourceId);
        CollectionTestSupport.dropSchemas(jdbcTemplate);
    }

    @Test
    void postgresIdentifiersAreMatchedExactly() {
        jdbcTemplate.execute("CREATE TABLE " + SOURCE_SCHEMA + ".case_src ("
                + "\"ID\" BIGINT NOT NULL, \"order_no\" VARCHAR(64) NOT NULL,"
                + " \"amount\" NUMERIC(12,2) NOT NULL, \"note\" TEXT)");
        jdbcTemplate.execute("COMMENT ON TABLE " + SOURCE_SCHEMA + ".case_src IS '大小写来源表'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".case_src.\"ID\" IS '订单主键'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".case_src.order_no IS '订单号'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".case_src.amount IS '订单金额'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".case_src.note IS '备注'");
        jdbcTemplate.update("INSERT INTO " + SOURCE_SCHEMA + ".case_src"
                + " (\"ID\", order_no, amount, note) VALUES (7, 'C-7', 7.70, 'case')");
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        UUID caseAssetId = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_asset WHERE source_id = ? AND schema_name = ?"
                        + " AND physical_name = 'case_src' AND asset_type = 'PHYSICAL_TABLE'",
                UUID.class,
                sourceId,
                SOURCE_SCHEMA);
        assertThat(caseAssetId).isNotNull();

        // Target has BOTH "ID" and "id": the source "ID" must land in "ID".
        jdbcTemplate.execute("CREATE TABLE " + TARGET_SCHEMA + ".case_exact ("
                + "\"ID\" BIGINT, \"id\" BIGINT, \"order_no\" VARCHAR(64),"
                + " \"amount\" NUMERIC(12,2), \"note\" TEXT)");
        commentTarget("case_exact", Map.of(
                "ID", "订单主键", "id", "小写备用列", "order_no", "订单号",
                "amount", "订单金额", "note", "备注"));
        UUID exactCollection = createCollection(caseAssetId, "case_exact");
        Map<String, Object> exactRun = runAndAwait(exactCollection);
        assertThat(exactRun)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 1)
                .containsEntry("rowsWritten", 1);
        Map<String, Object> exactRow = jdbcTemplate.queryForMap(
                "SELECT \"ID\" AS upper_id, \"id\" AS lower_id FROM " + TARGET_SCHEMA + ".case_exact");
        assertThat(((Number) exactRow.get("upper_id")).longValue()).isEqualTo(7L);
        assertThat(exactRow.get("lower_id")).isNull();

        // Target only has lower-case "id": exact PostgreSQL matching must fail
        // instead of silently remapping "ID" -> "id"; old rows stay intact.
        jdbcTemplate.execute("CREATE TABLE " + TARGET_SCHEMA + ".case_loose ("
                + "id BIGINT, order_no VARCHAR(64), amount NUMERIC(12,2), note TEXT)");
        commentTarget("case_loose", Map.of(
                "id", "订单主键", "order_no", "订单号", "amount", "订单金额", "note", "备注"));
        jdbcTemplate.update("INSERT INTO " + TARGET_SCHEMA
                + ".case_loose (id, order_no, amount, note) VALUES (1, 'KEEP', 1.00, 'keep')");
        UUID looseCollection = createCollection(caseAssetId, "case_loose");
        Map<String, Object> looseRun = runAndAwait(looseCollection);
        assertThat(looseRun).containsEntry("status", "FAILED").containsEntry("rowsWritten", 0);
        assertThat(String.valueOf(looseRun.get("errorMessage")))
                .contains("target table is missing column: ID");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".case_loose WHERE order_no = 'KEEP'",
                Long.class)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".case_loose", Long.class)).isEqualTo(1L);
    }

    @Test
    void refusedCollectionTriggersAreAuditedWithStableReasonCodes() {
        UUID collectionId = createCollection(ordersAssetId, "orders_audit");
        jdbcTemplate.update("UPDATE gov_collection SET enabled = FALSE WHERE id = ?", collectionId);
        ResponseEntity<Map<String, Object>> disabled = post(
                restTemplate,
                "/api/v1/governance/collections/" + collectionId + "/run",
                Map.of(),
                adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(triggerFailureAuditCount(collectionId, "collection_disabled")).isEqualTo(1L);

        jdbcTemplate.update("UPDATE gov_collection SET enabled = TRUE WHERE id = ?", collectionId);
        String taskCode = "gov.collection." + collectionId;
        UUID activeRun = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO sched_task_run (run_id, task_id, task_code, trigger_type, status,"
                        + " attempt, idempotency_key, created_at, updated_at)"
                        + " VALUES (?, NULL, ?, 'MANUAL', 'QUEUED', 1, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                activeRun,
                taskCode,
                "test-" + activeRun);
        try {
            ResponseEntity<Map<String, Object>> active = post(
                    restTemplate,
                    "/api/v1/governance/collections/" + collectionId + "/run",
                    Map.of(),
                    adminToken);
            assertThat(active.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(triggerFailureAuditCount(collectionId, "active_run")).isEqualTo(1L);
        } finally {
            jdbcTemplate.update("DELETE FROM sched_task_run WHERE run_id = ?", activeRun);
        }
        // Audit details carry only stable identifiers/reason codes.
        List<String> details = jdbcTemplate.queryForList(
                "SELECT COALESCE(detail, '') FROM audit_log WHERE action = 'GOV_COLLECTION_RUN'"
                        + " AND resource_type = 'collection' AND resource_id = ? AND result = 'failed'",
                String.class,
                collectionId.toString());
        assertThat(details).hasSize(2);
        assertThat(details).allSatisfy(detail -> assertThat(detail)
                .contains("stage=trigger")
                .doesNotContain(testDbPassword)
                .doesNotContain("task already has an active run"));
    }

    @Test
    void collectionStartupRecoveryWritesAuditEvents() {
        UUID collectionId = createCollection(ordersAssetId, "orders_recovery_audit");
        String taskCode = "gov.collection." + collectionId;
        UUID queued = UUID.randomUUID();
        UUID running = UUID.randomUUID();
        insertRecoveryRun(queued, collectionId, taskCode, "QUEUED");
        insertRecoveryRun(running, collectionId, taskCode, "RUNNING");
        recoveryAuditRuns.add(queued);
        recoveryAuditRuns.add(running);

        int recovered = collectionRunStartupRecovery.recover(Instant.now());
        assertThat(recovered).isGreaterThanOrEqualTo(2);
        for (UUID runId : List.of(queued, running)) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT status FROM gov_collection_run WHERE run_id = ?", String.class, runId))
                    .isEqualTo("FAILED");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_COLLECTION_RUN'"
                            + " AND resource_type = 'collection_run' AND resource_id = ?"
                            + " AND actor = 'system:collection-recovery' AND result = 'failed'"
                            + " AND detail LIKE '%stage=recovery%'"
                            + " AND detail LIKE '%reason=startup_interrupted%'",
                    Long.class,
                    runId.toString())).isEqualTo(1L);
        }
        // A run created after the cutoff is not touched and not audited.
        UUID fresh = UUID.randomUUID();
        insertRecoveryRun(fresh, collectionId, taskCode, "QUEUED");
        jdbcTemplate.update("UPDATE gov_collection_run SET created_at = CURRENT_TIMESTAMP WHERE run_id = ?", fresh);
        recoveryAuditRuns.add(fresh);
        int second = collectionRunStartupRecovery.recover(Instant.now().minusSeconds(60));
        assertThat(second).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM gov_collection_run WHERE run_id = ?", String.class, fresh))
                .isEqualTo("QUEUED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE resource_type = 'collection_run'"
                        + " AND resource_id = ? AND actor = 'system:collection-recovery'",
                Long.class,
                fresh.toString())).isZero();
    }

    @Test
    void completionAuditFailureIsPersistedAsAuditPendingAndLoggedAsError() {
        UUID collectionId = createCollection(ordersAssetId, "orders_audit_pending");
        String suffix = collectionId.toString().replace("-", "").substring(0, 8);
        String function = "t82_fail_collection_audit_" + suffix;
        String trigger = "t82_fail_collection_audit_trg_" + suffix;
        jdbcTemplate.execute("create or replace function " + function
                + "() returns trigger language plpgsql as $$ begin"
                + " if NEW.action = 'GOV_COLLECTION_RUN' and NEW.resource_type = 'collection_run'"
                + " and NEW.actor like 'scheduler:gov.collection.%' then"
                + " raise exception 'simulated collection audit failure'; end if;"
                + " return NEW; end $$");
        jdbcTemplate.execute("drop trigger if exists " + trigger + " on audit_log");
        jdbcTemplate.execute("create trigger " + trigger
                + " before insert on audit_log for each row execute function " + function + "()");
        Map<String, Object> run;
        try {
            run = runAndAwait(collectionId);
        } finally {
            jdbcTemplate.execute("drop trigger if exists " + trigger + " on audit_log");
            jdbcTemplate.execute("drop function if exists " + function + "()");
        }
        // The data operation itself genuinely succeeded; the run row is not
        // rewritten to FAILED, but it must visibly carry the audit-pending marker.
        assertThat(run)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 3)
                .containsEntry("rowsWritten", 3);
        assertThat(String.valueOf(run.get("errorMessage")))
                .contains("audit pending")
                .contains("completion audit could not be recorded");
        assertThat(count("SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_audit_pending"))
                .isEqualTo(3L);
        UUID runId = UUID.fromString((String) run.get("runId"));
        // Completion audit is absent, while the ERROR task log makes the gap
        // observable and persistent (sched_task_run_log).
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_COLLECTION_RUN'"
                + " AND resource_type = 'collection_run' AND resource_id = ?", runId.toString()))
                .isZero();
        List<String> logs = jdbcTemplate.queryForList(
                "SELECT message FROM sched_task_run_log WHERE run_id = ?", String.class, runId);
        assertThat(logs).anySatisfy(message -> assertThat(message)
                .contains("audit pending")
                .contains("collection run audit recording failed"));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private UUID createCollection(UUID sourceAssetId, String targetTable) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/collections",
                collectionBody(
                        unique("col"), "大小写与审计采集", null, sourceAssetId, targetSourceId,
                        TARGET_SCHEMA, targetTable, FULL_OVERWRITE, true, true),
                adminToken);
        assertThat(created.getStatusCode()).as("create collection: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID id = UUID.fromString((String) created.getBody().get("id"));
        createdCollections.add(id);
        return id;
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

    private void insertRecoveryRun(UUID runId, UUID collectionId, String taskCode, String status) {
        jdbcTemplate.update(
                "INSERT INTO gov_collection_run (run_id, collection_id, task_code, status,"
                        + " rows_read, rows_written, created_at)"
                        + " VALUES (?, ?, ?, ?, 0, 0, CURRENT_TIMESTAMP - INTERVAL '1 hour')",
                runId,
                collectionId,
                taskCode,
                status);
    }

    private void commentTarget(String table, Map<String, String> columnComments) {
        jdbcTemplate.execute("COMMENT ON TABLE " + TARGET_SCHEMA + "." + table + " IS '大小写目标表'");
        for (Map.Entry<String, String> entry : new LinkedHashMap<>(columnComments).entrySet()) {
            jdbcTemplate.execute("COMMENT ON COLUMN " + TARGET_SCHEMA + "." + table + "."
                    + "\"" + entry.getKey() + "\" IS '" + entry.getValue().replace("'", "''") + "'");
        }
    }

    private long triggerFailureAuditCount(UUID collectionId, String reason) {
        return count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_COLLECTION_RUN'"
                + " AND resource_type = 'collection' AND resource_id = ? AND result = 'failed'"
                + " AND detail LIKE '%stage=trigger%' AND detail LIKE ?",
                collectionId.toString(), "%reason=" + reason + "%");
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }
}
