package io.github.datagenplorix.commonbase.governance.wide;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.delete;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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
import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;

/**
 * M9/M6b/M10d against real PostgreSQL: durable switch-state recovery,
 * post-switch metadata association reconciliation, materialized wide-table
 * lineage and recovery/refusal audits.
 *
 * <ul>
 *   <li>{@link #buildWritesMaterializedLineageIdempotentlyAndReplacesItOnRetarget()}:
 *       wide-table field → materialized physical column edges are written,
 *       rebuild to the same target is idempotent, retargeting replaces the old
 *       edges and deleting the wide table cleans them up.</li>
 *   <li>{@link #startupRecoveryAdoptsVerifiedPendingSwitchThenReconcilesMetadataAndLineage()}:
 *       a PENDING row whose physical table matches the expected table (comments
 *       and columns) is recovered as SUCCEEDED with a recovery audit; startup
 *       metadata reconciliation then associates the physical asset without
 *       rebuilding and writes the lineage edges.</li>
 *   <li>{@link #startupRecoveryDoesNotClaimForeignOrAbsentPendingTargets()}:
 *       a foreign table (different comment/shape) or an absent table is never
 *       claimed; the row is aborted, the target is untouched and audited.</li>
 *   <li>{@link #metadataReconciliationReusesAnExistingPhysicalAssetWithoutSync()}:
 *       a SUCCEEDED build with a missing association but an existing physical
 *       asset is reconciled by lookup, without another metadata sync.</li>
 *   <li>{@link #triggerRefusalsAreAuditedWithStableReasonCodes()}: 409 target
 *       occupied / disabled build refusals write a stable reason code audit.</li>
 * </ul>
 */
@GovernanceIntegrationTest
class WideTableRecoveryAndLineageIntegrationTest {

    private static final String SOURCE_SQL = "select c.id, c.name, c.email, c.phone, count(o.id) as order_count"
            + " from wide_src.customers_src c left join wide_src.orders_src o on o.customer_id = c.id"
            + " group by c.id, c.name, c.email, c.phone";
    private static final String WIDE_NAME = "客户宽表";
    private static final String WIDE_DESCRIPTION = "宽表恢复与血缘测试";
    private static final String EXPECTED_TABLE_COMMENT = "客户宽表 - 宽表恢复与血缘测试";
    private static final List<String> FIELD_NAMES = List.of("id", "name", "email", "phone", "order_count");
    private static final List<String> FIELD_COMMENTS =
            List.of("客户主键", "客户名称", "客户邮箱", "客户手机号", "订单数量");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordCipher passwordCipher;

    @Autowired
    private WideTableBuildService wideTableBuildService;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private long sourceId;
    private UUID wideId;
    private String targetTable;
    private final Map<String, UUID> fieldIds = new LinkedHashMap<>();
    private final List<UUID> modelIds = new ArrayList<>();
    private final List<Long> dataSourceIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        WideTableTestSupport.createSourceSchema(jdbcTemplate);
        WideTableTestSupport.createTargetSchema(jdbcTemplate);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        sourceId = WideTableTestSupport.insertPostgresSource(
                jdbcTemplate, passwordCipher, testJdbcUrl, testDbUsername, testDbPassword,
                unique("wide-rec-src"));
        dataSourceIds.add(sourceId);
        WideTableTestSupport.PhysicalAsset customers = WideTableTestSupport.insertPhysicalAsset(
                jdbcTemplate, sourceId, unique("wide-rec-customers"),
                WideTableTestSupport.SRC_SCHEMA, "customers_src", "PHYSICAL_TABLE",
                List.of(
                        new String[] {"id", "BIGINT"},
                        new String[] {"name", "VARCHAR(64)"},
                        new String[] {"email", "VARCHAR(128)"},
                        new String[] {"phone", "VARCHAR(32)"}));
        WideTableTestSupport.PhysicalAsset orders = WideTableTestSupport.insertPhysicalAsset(
                jdbcTemplate, sourceId, unique("wide-rec-orders"),
                WideTableTestSupport.SRC_SCHEMA, "orders_src", "PHYSICAL_TABLE",
                List.of(
                        new String[] {"id", "BIGINT"},
                        new String[] {"customer_id", "BIGINT"},
                        new String[] {"amount", "NUMERIC(12,2)"}));
        targetTable = "wide_rec_" + suffix;
        String wideCode = "wide_rec_" + suffix;
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/models",
                wideTablePayload(
                        wideCode,
                        WIDE_NAME,
                        WIDE_DESCRIPTION,
                        sourceId,
                        WideTableTestSupport.TGT_SCHEMA,
                        targetTable,
                        List.of(
                                WideTableTestSupport.field(
                                        "id", "BIGINT", "客户主键", customers.columns().get("id")),
                                WideTableTestSupport.field(
                                        "name", "VARCHAR(64)", "客户名称", customers.columns().get("name")),
                                WideTableTestSupport.field(
                                        "email", "VARCHAR(128)", "客户邮箱", customers.columns().get("email")),
                                WideTableTestSupport.field(
                                        "phone", "VARCHAR(32)", "客户手机号", customers.columns().get("phone")),
                                WideTableTestSupport.field(
                                        "order_count", "BIGINT", "订单数量", orders.columns().get("id")))),
                adminToken);
        assertThat(created.getStatusCode()).as("create wide table: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        wideId = UUID.fromString((String) created.getBody().get("id"));
        modelIds.add(wideId);
        for (Object item : (List<?>) created.getBody().get("fields")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> field = (Map<String, Object>) item;
            fieldIds.put((String) field.get("name"), UUID.fromString((String) field.get("id")));
        }
    }

    @AfterEach
    void cleanup() {
        for (UUID modelId : modelIds) {
            WideTableTestSupport.cleanupScheduler(jdbcTemplate, "gov.wide-table." + modelId);
            WideTableTestSupport.cleanupModelAsset(jdbcTemplate, modelId);
        }
        modelIds.clear();
        for (Long dataSourceId : dataSourceIds) {
            WideTableTestSupport.cleanupSource(jdbcTemplate, dataSourceId);
        }
        dataSourceIds.clear();
        WideTableTestSupport.dropSchemas(jdbcTemplate);
    }

    @Test
    void buildWritesMaterializedLineageIdempotentlyAndReplacesItOnRetarget() throws Exception {
        UUID firstRun = triggerBuild(wideId);
        assertThat(awaitTerminal(wideId, firstRun)).containsEntry("status", "SUCCEEDED");
        UUID physicalFirst = materializedAssetId(wideId);
        assertThat(physicalFirst).isNotNull();

        List<Map<String, Object>> edges = outgoingEdges(wideId, physicalFirst);
        assertThat(edges).hasSize(FIELD_NAMES.size());
        assertThat(edges).extracting(row -> (String) row.get("field_name"))
                .containsExactlyInAnyOrderElementsOf(FIELD_NAMES);
        for (Map<String, Object> edge : edges) {
            assertThat(edge.get("physical_column")).isEqualTo(edge.get("field_name"));
            assertThat(edge.get("physical_name")).isEqualTo(edge.get("field_name"));
        }
        // Declared physical source → wide-table field edges are untouched.
        assertThat(declaredSourceEdgeCount()).isEqualTo(FIELD_NAMES.size());

        // Rebuild to the same target: same edges, no duplicates.
        UUID secondRun = triggerBuild(wideId);
        assertThat(awaitTerminal(wideId, secondRun)).containsEntry("status", "SUCCEEDED");
        assertThat(materializedAssetId(wideId)).isEqualTo(physicalFirst);
        List<Map<String, Object>> rebuiltEdges = outgoingEdges(wideId, physicalFirst);
        assertThat(rebuiltEdges).hasSize(FIELD_NAMES.size());
        assertThat(edgePairs(rebuiltEdges)).isEqualTo(edgePairs(edges));
        assertThat(declaredSourceEdgeCount()).isEqualTo(FIELD_NAMES.size());

        // Retarget: old materialized edges are replaced by edges to the new target.
        String newTarget = targetTable + "_v2";
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/governance/models/" + wideId,
                Map.of("targetTableName", newTarget),
                adminToken);
        assertThat(updated.getStatusCode()).as("retarget: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        UUID thirdRun = triggerBuild(wideId);
        assertThat(awaitTerminal(wideId, thirdRun)).containsEntry("status", "SUCCEEDED");
        UUID physicalSecond = materializedAssetId(wideId);
        assertThat(physicalSecond).isNotNull().isNotEqualTo(physicalFirst);
        assertThat(outgoingEdges(wideId, physicalFirst)).isEmpty();
        assertThat(outgoingEdges(wideId, physicalSecond)).hasSize(FIELD_NAMES.size());
        assertThat(declaredSourceEdgeCount()).isEqualTo(FIELD_NAMES.size());

        // Deleting the wide table cleans every edge touching its fields (incoming
        // declared sources and outgoing materialized-target edges).
        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/governance/models/" + wideId, adminToken);
        assertThat(deleted.getStatusCode()).as("delete wide table: %s", deleted.getBody())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(count("SELECT COUNT(*) FROM gov_lineage_edge WHERE"
                + " (source_type = 'COLUMN' AND source_id IN"
                + "   (SELECT id FROM gov_column WHERE asset_id = ?))"
                + " OR (target_type = 'COLUMN' AND target_id IN"
                + "   (SELECT id FROM gov_column WHERE asset_id = ?))", wideId, wideId)).isZero();
    }

    @Test
    void startupRecoveryAdoptsVerifiedPendingSwitchThenReconcilesMetadataAndLineage() {
        createTargetMatchingWideTable(targetTable);
        jdbcTemplate.update("insert into wide_tgt." + targetTable
                + " (id, name, email, phone, order_count) values (1, 'Alice', 'alice@example.com',"
                + " '13800138000', 2)");
        UUID runId = UUID.randomUUID();
        insertRecoveryRow(runId, wideId, "RUNNING", "PENDING", sourceId,
                WideTableTestSupport.TGT_SCHEMA, targetTable);

        int recovered = wideTableBuildService.recoverStaleBuilds(Instant.now());
        assertThat(recovered).isGreaterThanOrEqualTo(1);
        Map<String, Object> row = buildRow(runId);
        assertThat(row)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("switch_state", "COMMITTED");
        assertThat(row.get("switched_at")).isNotNull();
        assertThat(String.valueOf(row.get("error_message"))).contains("recovered on startup");
        assertThat(materializedAssetId(wideId)).isNull();
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_WIDE_TABLE_BUILD'"
                + " AND resource_type = 'model' AND resource_id = ? AND result = 'success'"
                + " AND actor = 'system:wide-table-recovery'"
                + " AND detail LIKE '%stage=recovery%' AND detail LIKE '%reason=verified_target_shape%'",
                wideId.toString())).isEqualTo(1L);
        // Recovery itself never modifies the target table.
        assertThat(count("SELECT COUNT(*) FROM wide_tgt." + targetTable)).isEqualTo(1L);

        int reconciled = wideTableBuildService.reconcileMaterializedAssociations();
        assertThat(reconciled).isGreaterThanOrEqualTo(1);
        UUID physical = materializedAssetId(wideId);
        assertThat(physical).isNotNull();
        assertThat(jdbcTemplate.queryForMap(
                "SELECT asset_type, source_id, schema_name, physical_name FROM gov_asset WHERE id = ?",
                physical))
                .containsEntry("asset_type", "PHYSICAL_TABLE")
                .containsEntry("source_id", sourceId)
                .containsEntry("schema_name", WideTableTestSupport.TGT_SCHEMA)
                .containsEntry("physical_name", targetTable);
        // The recovery warning is cleared once the association is restored.
        assertThat(buildRow(runId).get("error_message")).isNull();
        // Lineage is written after the recovered association as well.
        assertThat(outgoingEdges(wideId, physical)).hasSize(FIELD_NAMES.size());
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_WIDE_TABLE_BUILD'"
                + " AND resource_type = 'model' AND resource_id = ? AND result = 'success'"
                + " AND actor = 'system:wide-table-recovery'"
                + " AND detail LIKE '%stage=metadata-recovery%'"
                + " AND detail LIKE '%reason=physical_asset_associated%'"
                + " AND detail LIKE ?", wideId.toString(), "%physicalAssetId=" + physical + "%"))
                .isEqualTo(1L);
        // Target data was not rebuilt or modified by the metadata reconciliation.
        assertThat(count("SELECT COUNT(*) FROM wide_tgt." + targetTable)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "select name from wide_tgt." + targetTable + " where id = 1", String.class))
                .isEqualTo("Alice");
    }

    @Test
    void startupRecoveryDoesNotClaimForeignOrAbsentPendingTargets() {
        String foreign = targetTable + "_foreign";
        jdbcTemplate.execute("create table wide_tgt." + foreign + " (x bigint)");
        jdbcTemplate.execute("comment on table wide_tgt." + foreign + " is 'foreign table'");
        jdbcTemplate.execute("comment on column wide_tgt." + foreign + ".x is 'foreign column'");
        jdbcTemplate.update("insert into wide_tgt." + foreign + " (x) values (42)");
        UUID foreignRun = UUID.randomUUID();
        insertRecoveryRow(foreignRun, wideId, "RUNNING", "PENDING", sourceId,
                WideTableTestSupport.TGT_SCHEMA, foreign);

        wideTableBuildService.recoverStaleBuilds(Instant.now());
        Map<String, Object> foreignRow = buildRow(foreignRun);
        assertThat(foreignRow)
                .containsEntry("status", "FAILED")
                .containsEntry("switch_state", "ABORTED");
        assertThat(String.valueOf(foreignRow.get("error_message")))
                .contains("not owned or verified");
        assertThat(materializedAssetId(wideId)).isNull();
        assertThat(count("SELECT COUNT(*) FROM wide_tgt." + foreign)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "select x from wide_tgt." + foreign, Long.class)).isEqualTo(42L);
        assertThat(recoveryAuditCount("target_unverified")).isEqualTo(1L);

        String absent = targetTable + "_absent";
        UUID absentRun = UUID.randomUUID();
        insertRecoveryRow(absentRun, wideId, "RUNNING", "PENDING", sourceId,
                WideTableTestSupport.TGT_SCHEMA, absent);
        wideTableBuildService.recoverStaleBuilds(Instant.now());
        Map<String, Object> absentRow = buildRow(absentRun);
        assertThat(absentRow)
                .containsEntry("status", "FAILED")
                .containsEntry("switch_state", "ABORTED");
        assertThat(String.valueOf(absentRow.get("error_message")))
                .contains("target table was not created");
        assertThat(recoveryAuditCount("target_absent")).isEqualTo(1L);
        // No SUCCEEDED build exists, so metadata reconciliation cannot adopt anything.
        wideTableBuildService.reconcileMaterializedAssociations();
        assertThat(materializedAssetId(wideId)).isNull();
        assertThat(count("SELECT COUNT(*) FROM wide_tgt." + foreign)).isEqualTo(1L);
        assertThat(recoveryAuditCount("target_unverified")).isEqualTo(1L);
    }

    @Test
    void metadataReconciliationReusesAnExistingPhysicalAssetWithoutSync() throws Exception {
        UUID runId = triggerBuild(wideId);
        assertThat(awaitTerminal(wideId, runId)).containsEntry("status", "SUCCEEDED");
        UUID physical = materializedAssetId(wideId);
        assertThat(physical).isNotNull();
        long syncRuns = count("SELECT COUNT(*) FROM gov_metadata_sync_run WHERE source_id = ?", sourceId);
        assertThat(syncRuns).isEqualTo(1L);

        // Simulate a process that died after persisting the switch marker but
        // before writing the materialized-asset association (metadata already
        // synced, so the physical asset exists).
        jdbcTemplate.update(
                "UPDATE gov_asset SET materialized_asset_id = NULL, materialized_at = NULL WHERE id = ?",
                wideId);
        jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET error_message = ? WHERE run_id = ?",
                "target metadata refresh failed; retry the build to reconcile metadata",
                runId);

        int reconciled = wideTableBuildService.reconcileMaterializedAssociations();
        assertThat(reconciled).isGreaterThanOrEqualTo(1);
        assertThat(materializedAssetId(wideId)).isEqualTo(physical);
        assertThat(buildRow(runId).get("error_message")).isNull();
        // Lookup-first recovery must not trigger another metadata sync.
        assertThat(count("SELECT COUNT(*) FROM gov_metadata_sync_run WHERE source_id = ?", sourceId))
                .isEqualTo(syncRuns);
        assertThat(outgoingEdges(wideId, physical)).hasSize(FIELD_NAMES.size());
    }

    @Test
    void startupRecoveryFinalizesCommittedSwitchMarkerWithoutTouchingTarget() {
        createTargetMatchingWideTable(targetTable);
        UUID runId = UUID.randomUUID();
        insertRecoveryRow(runId, wideId, "RUNNING", "COMMITTED", sourceId,
                WideTableTestSupport.TGT_SCHEMA, targetTable);

        int recovered = wideTableBuildService.recoverStaleBuilds(Instant.now());
        assertThat(recovered).isGreaterThanOrEqualTo(1);
        Map<String, Object> row = buildRow(runId);
        assertThat(row)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("switch_state", "COMMITTED");
        assertThat(row.get("switched_at")).isNotNull();
        assertThat(String.valueOf(row.get("error_message"))).contains("recovered on startup");
        // The durable COMMITTED marker proves the switch; no target inspection or
        // metadata write is required to finalize the build row.
        assertThat(materializedAssetId(wideId)).isNull();
        assertThat(count("SELECT COUNT(*) FROM wide_tgt." + targetTable)).isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_WIDE_TABLE_BUILD'"
                + " AND resource_type = 'model' AND resource_id = ? AND result = 'success'"
                + " AND actor = 'system:wide-table-recovery' AND detail LIKE '%stage=recovery%'"
                + " AND detail LIKE '%reason=committed_marker%'", wideId.toString())).isEqualTo(1L);
    }

    @Test
    void triggerReconcilesFailedPendingSwitchBeforeOwnershipCheck() throws Exception {
        createTargetMatchingWideTable(targetTable);
        UUID failedRun = UUID.randomUUID();
        insertRecoveryRow(failedRun, wideId, "RUNNING", "PENDING", sourceId,
                WideTableTestSupport.TGT_SCHEMA, targetTable);
        jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET status = 'FAILED',"
                        + " error_message = 'switch outcome uncertain; startup recovery will reconcile it'"
                        + " WHERE run_id = ?",
                failedRun);
        assertThat(materializedAssetId(wideId)).isNull();

        // The trigger path reconciles the failed PENDING row first: the verified
        // target is adopted as SUCCEEDED, so the ownership check allows the retry.
        UUID newRun = triggerBuild(wideId);
        assertThat(awaitTerminal(wideId, newRun)).containsEntry("status", "SUCCEEDED");
        Map<String, Object> oldRow = buildRow(failedRun);
        assertThat(oldRow)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("switch_state", "COMMITTED");
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_WIDE_TABLE_BUILD'"
                + " AND resource_type = 'model' AND resource_id = ? AND result = 'success'"
                + " AND actor = 'system:wide-table-recovery' AND detail LIKE '%stage=recovery%'"
                + " AND detail LIKE '%reason=verified_target_shape%'", wideId.toString())).isEqualTo(1L);
        assertThat(materializedAssetId(wideId)).isNotNull();
        // The retried build actually rebuilt and switched the target (3 source rows).
        assertThat(count("SELECT COUNT(*) FROM wide_tgt." + targetTable)).isEqualTo(3L);
    }

    @Test
    void triggerRefusalsAreAuditedWithStableReasonCodes() {
        String occupied = "occupied_" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.execute("create table wide_tgt." + occupied + " (id bigint)");
        jdbcTemplate.execute("comment on table wide_tgt." + occupied + " is 'occupied target'");
        jdbcTemplate.execute("comment on column wide_tgt." + occupied + ".id is 'occupied id'");
        jdbcTemplate.update("insert into wide_tgt." + occupied + " (id) values (42)");
        UUID aux = createWideTable(
                "占用目标宽表",
                "select 1 as x",
                sourceId,
                WideTableTestSupport.TGT_SCHEMA,
                occupied,
                List.of(WideTableTestSupport.field("x", "BIGINT", "测试列")));

        ResponseEntity<Map<String, Object>> rejected = post(
                restTemplate, "/api/v1/governance/models/" + aux + "/build", null, adminToken);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(triggerAuditCount(aux, "target_occupied")).isEqualTo(1L);
        assertThat(triggerAuditCount(aux, "disabled")).isZero();
        assertThat(count("SELECT COUNT(*) FROM wide_tgt." + occupied)).isEqualTo(1L);
        // Audit detail carries only the stable reason code and identifiers.
        List<String> details = jdbcTemplate.queryForList(
                "SELECT COALESCE(detail, '') FROM audit_log WHERE action = 'GOV_WIDE_TABLE_BUILD'"
                        + " AND resource_type = 'model' AND resource_id = ? AND result = 'failed'",
                String.class,
                aux.toString());
        assertThat(details).hasSize(1);
        assertThat(details.get(0)).contains("stage=trigger", "reason=target_occupied")
                .doesNotContain(occupied);

        ResponseEntity<Map<String, Object>> disabled = put(
                restTemplate,
                "/api/v1/governance/models/" + aux,
                Map.of("enabled", false),
                adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> disabledRejected = post(
                restTemplate, "/api/v1/governance/models/" + aux + "/build", null, adminToken);
        assertThat(disabledRejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(triggerAuditCount(aux, "disabled")).isEqualTo(1L);
        assertThat(triggerAuditCount(aux, "target_occupied")).isEqualTo(1L);
    }

    @Test
    void buildAuditFailureIsPersistedAsAuditPendingAndLoggedAsError() throws Exception {
        String suffix = wideId.toString().replace("-", "").substring(0, 8);
        String function = "t82_fail_wide_audit_" + suffix;
        String trigger = "t82_fail_wide_audit_trg_" + suffix;
        jdbcTemplate.execute("create or replace function " + function
                + "() returns trigger language plpgsql as $$ begin"
                + " if NEW.action = 'GOV_WIDE_TABLE_BUILD' and NEW.resource_type = 'model'"
                + " and NEW.actor like 'scheduler:gov.wide-table.%' then"
                + " raise exception 'simulated wide build audit failure'; end if;"
                + " return NEW; end $$");
        jdbcTemplate.execute("drop trigger if exists " + trigger + " on audit_log");
        jdbcTemplate.execute("create trigger " + trigger
                + " before insert on audit_log for each row execute function " + function + "()");
        UUID runId;
        Map<String, Object> build;
        try {
            runId = triggerBuild(wideId);
            build = awaitTerminal(wideId, runId);
        } finally {
            jdbcTemplate.execute("drop trigger if exists " + trigger + " on audit_log");
            jdbcTemplate.execute("drop function if exists " + function + "()");
        }
        // The target switch and metadata association are real and SUCCEEDED; the
        // build row must show an observable audit-pending marker instead of
        // silently looking fully audited.
        assertThat(build)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsWritten", 3);
        assertThat(String.valueOf(build.get("errorMessage")))
                .contains("audit pending")
                .contains("wide-table build audit could not be recorded");
        assertThat(count("SELECT COUNT(*) FROM wide_tgt." + targetTable)).isEqualTo(3L);
        assertThat(materializedAssetId(wideId)).isNotNull();
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_WIDE_TABLE_BUILD'"
                + " AND resource_type = 'model' AND resource_id = ? AND detail LIKE ?"
                + " AND actor LIKE 'scheduler:%'", wideId.toString(), "%runId=" + runId + "%"))
                .isZero();
        List<String> logs = jdbcTemplate.queryForList(
                "SELECT message FROM sched_task_run_log WHERE run_id = ?", String.class, runId);
        assertThat(logs).anySatisfy(message -> assertThat(message)
                .contains("audit pending")
                .contains("governance.wide-table-build"));
    }

    // ------------------------------------------------------------------
    // Fixtures and helpers
    // ------------------------------------------------------------------

    private void createTargetMatchingWideTable(String table) {
        jdbcTemplate.execute("create table wide_tgt." + table + " ("
                + "id bigint, name varchar(64), email varchar(128), phone varchar(32), order_count bigint)");
        jdbcTemplate.execute("comment on table wide_tgt." + table + " is '"
                + EXPECTED_TABLE_COMMENT.replace("'", "''") + "'");
        for (int index = 0; index < FIELD_NAMES.size(); index++) {
            jdbcTemplate.execute("comment on column wide_tgt." + table + "." + FIELD_NAMES.get(index)
                    + " is '" + FIELD_COMMENTS.get(index).replace("'", "''") + "'");
        }
    }

    private void insertRecoveryRow(
            UUID runId,
            UUID assetId,
            String status,
            String switchState,
            long targetSourceId,
            String schema,
            String table) {
        Timestamp old = Timestamp.from(Instant.now().minusSeconds(3600));
        jdbcTemplate.update(
                "insert into gov_wide_table_build (run_id, asset_id, task_code, status,"
                        + " target_source_id, target_schema_name, target_table_name, rows_written,"
                        + " started_at, created_at, created_by, switch_state)"
                        + " values (?, ?, ?, ?, ?, ?, ?, 0, ?, ?, 'wide-recovery-test', ?)",
                runId,
                assetId,
                "gov.wide-table." + assetId,
                status,
                targetSourceId,
                schema,
                table,
                old,
                old,
                switchState);
    }

    private Map<String, Object> buildRow(UUID runId) {
        return jdbcTemplate.queryForMap(
                "select status, switch_state, switched_at, error_message from gov_wide_table_build"
                        + " where run_id = ?",
                runId);
    }

    private UUID createWideTable(
            String name,
            String definitionSql,
            Long targetSourceId,
            String targetSchema,
            String targetTable,
            List<Map<String, Object>> fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", unique("wide_rec_aux"));
        body.put("name", name);
        body.put("assetType", "WIDE_TABLE");
        body.put("description", "宽表恢复测试辅助");
        body.put("enabled", true);
        body.put("definitionSql", definitionSql);
        body.put("targetSourceId", targetSourceId);
        body.put("targetSchemaName", targetSchema);
        body.put("targetTableName", targetTable);
        body.put("fields", fields);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(created.getStatusCode()).as("create auxiliary wide table: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID id = UUID.fromString((String) created.getBody().get("id"));
        modelIds.add(id);
        return id;
    }

    private static Map<String, Object> wideTablePayload(
            String code,
            String name,
            String description,
            long targetSourceId,
            String targetSchema,
            String targetTable,
            List<Map<String, Object>> fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", name);
        body.put("assetType", "WIDE_TABLE");
        body.put("description", description);
        body.put("enabled", true);
        body.put("definitionSql", SOURCE_SQL);
        body.put("targetSourceId", targetSourceId);
        body.put("targetSchemaName", targetSchema);
        body.put("targetTableName", targetTable);
        body.put("fields", fields);
        return body;
    }

    private UUID triggerBuild(UUID assetId) {
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/models/" + assetId + "/build", null, adminToken);
        assertThat(response.getStatusCode()).as("build trigger: %s", response.getBody())
                .isEqualTo(HttpStatus.CREATED);
        return UUID.fromString((String) response.getBody().get("runId"));
    }

    private Map<String, Object> awaitTerminal(UUID assetId, UUID runId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        Map<String, Object> last = null;
        while (System.nanoTime() < deadline) {
            ResponseEntity<Map<String, Object>> history = get(
                    restTemplate,
                    "/api/v1/governance/models/" + assetId + "/builds?page=1&size=20",
                    adminToken);
            if (history.getStatusCode() == HttpStatus.OK) {
                for (Object item : (List<?>) history.getBody().get("items")) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> build = (Map<String, Object>) item;
                    if (runId.toString().equals(build.get("runId"))) {
                        last = build;
                    }
                }
                if (last != null) {
                    String status = String.valueOf(last.get("status"));
                    if (!"QUEUED".equals(status) && !"RUNNING".equals(status)
                            && schedulerRunTerminal(runId)) {
                        return last;
                    }
                }
            }
            Thread.sleep(200L);
        }
        throw new AssertionError("wide table build " + runId + " did not finish; last=" + last);
    }

    private boolean schedulerRunTerminal(UUID runId) {
        List<String> statuses = jdbcTemplate.queryForList(
                "select status from sched_task_run where run_id = ?", String.class, runId);
        if (statuses.isEmpty()) {
            return false;
        }
        String status = statuses.get(0);
        return !"QUEUED".equals(status) && !"RUNNING".equals(status);
    }

    private UUID materializedAssetId(UUID modelId) {
        return jdbcTemplate.queryForObject(
                "select materialized_asset_id from gov_asset where id = ?", UUID.class, modelId);
    }

    private List<Map<String, Object>> outgoingEdges(UUID assetId, UUID physicalAssetId) {
        return jdbcTemplate.queryForList(
                "select e.source_id, e.target_id, fc.name as field_name, pc.name as physical_name,"
                        + " pc.physical_name as physical_column"
                        + " from gov_lineage_edge e"
                        + " join gov_column fc on fc.id = e.source_id"
                        + " join gov_column pc on pc.id = e.target_id"
                        + " where e.origin = 'WIDE_TABLE' and e.source_type = 'COLUMN'"
                        + " and e.target_type = 'COLUMN' and fc.asset_id = ? and pc.asset_id = ?"
                        + " order by fc.name",
                assetId,
                physicalAssetId);
    }

    private static List<String> edgePairs(List<Map<String, Object>> rows) {
        return rows.stream()
                .map(row -> row.get("source_id") + "->" + row.get("target_id"))
                .sorted()
                .toList();
    }

    private long declaredSourceEdgeCount() {
        return count("SELECT COUNT(*) FROM gov_lineage_edge"
                + " WHERE origin = 'WIDE_TABLE' AND source_type = 'COLUMN' AND target_type = 'COLUMN'"
                + " AND target_id IN (SELECT id FROM gov_column WHERE asset_id = ?)"
                + " AND source_id NOT IN (SELECT id FROM gov_column WHERE asset_id = ?)",
                wideId, wideId);
    }

    private long recoveryAuditCount(String reason) {
        return count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_WIDE_TABLE_BUILD'"
                + " AND resource_type = 'model' AND resource_id = ? AND result = 'failed'"
                + " AND actor = 'system:wide-table-recovery' AND detail LIKE '%stage=recovery%'"
                + " AND detail LIKE ?", wideId.toString(), "%reason=" + reason + "%");
    }

    private long triggerAuditCount(UUID assetId, String reason) {
        return count("SELECT COUNT(*) FROM audit_log WHERE action = 'GOV_WIDE_TABLE_BUILD'"
                + " AND resource_type = 'model' AND resource_id = ? AND result = 'failed'"
                + " AND detail LIKE '%stage=trigger%' AND detail LIKE ?",
                assetId.toString(), "%reason=" + reason + "%");
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }
}
