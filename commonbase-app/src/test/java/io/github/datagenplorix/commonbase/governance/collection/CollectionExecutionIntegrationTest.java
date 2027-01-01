package io.github.datagenplorix.commonbase.governance.collection;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.SOURCE_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.TARGET_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.collectionBody;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.Statement;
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

import javax.sql.DataSource;

import io.github.datagenplorix.commonbase.governance.model.GovernanceIntegrationTest;
import io.github.datagenplorix.commonbase.scheduler.api.TaskCancelledException;
import io.github.datagenplorix.commonbase.scheduler.api.TaskTimeoutException;

/**
 * Real PostgreSQL collection execution: FULL_OVERWRITE/APPEND, auto-created
 * target tables with table/column comments, existing target column/type
 * validation, transactional rollback of a failed FULL_OVERWRITE, sanitized
 * error messages, metadata refresh workflow, active-run conflict and
 * cancellation/timeout handling. MySQL DDL/type shapes are unit-tested in
 * {@link CollectionSqlSupportTest} because the isolated compose environment
 * only provides PostgreSQL.
 *
 * <p>Existing target ownership口径: collections intentionally allow an
 * existing compatible target table (no 409); {@code FULL_OVERWRITE} replaces
 * its rows after column/type validation. Unknown-target protection belongs to
 * wide-table materialization, not to collection runs.</p>
 */
@GovernanceIntegrationTest
class CollectionExecutionIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CollectionTaskHandler taskHandler;

    @Autowired
    private DataSource dataSource;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private long sourceId;
    private long targetSourceId;
    private UUID assetId;
    private final List<UUID> createdCollections = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        CollectionTestSupport.recreateSchemas(jdbcTemplate);
        sourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("col-src"), testJdbcUrl, testDbUsername, testDbPassword);
        targetSourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("col-tgt"), testJdbcUrl, testDbUsername, testDbPassword);
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        assetId = CollectionTestSupport.findPhysicalAssetId(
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
    void fullOverwriteAutoCreatesCommentedTargetReplacesDataAndRefreshesMetadata() {
        UUID collectionId = createCollection(
                "订单全量采集", "采集订单表", "orders_full", "FULL_OVERWRITE", true);
        Map<String, Object> run = runAndAwait(collectionId);
        assertThat(run)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("collectionId", collectionId.toString())
                .containsEntry("taskCode", "gov.collection." + collectionId)
                .containsEntry("rowsRead", 3)
                .containsEntry("rowsWritten", 3)
                .containsEntry("createdBy", "test-admin");
        assertThat(run.get("errorMessage")).isNull();
        assertThat(run.get("startedAt")).isNotNull();
        assertThat(run.get("finishedAt")).isNotNull();
        UUID runId = UUID.fromString((String) run.get("runId"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT timeout_seconds FROM sched_task_definition WHERE code = ?",
                Integer.class,
                "gov.collection." + collectionId)).isEqualTo(3600);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, order_no FROM " + TARGET_SCHEMA + ".orders_full ORDER BY id");
        assertThat(rows).extracting(row -> ((Number) row.get("id")).longValue())
                .containsExactly(1L, 2L, 3L);
        assertThat(tableComment("orders_full")).isEqualTo("采集订单表");
        assertThat(columnComments("orders_full"))
                .containsEntry("id", "订单主键")
                .containsEntry("order_no", "订单号")
                .containsEntry("amount", "订单金额")
                .containsEntry("note", "备注");

        // Scheduler run/definition are real, manual-only and successful.
        Map<String, Object> schedulerRun = jdbcTemplate.queryForMap(
                "SELECT r.status AS run_status, r.error_message AS run_error,"
                        + " d.handler_type AS handler_type, d.cron_expression AS cron_expression"
                        + " FROM sched_task_run r JOIN sched_task_definition d ON d.id = r.task_id"
                        + " WHERE r.run_id = ?",
                runId);
        assertThat(schedulerRun).containsEntry("run_status", "SUCCEEDED")
                .containsEntry("handler_type", "governance.collection-run");
        assertThat(schedulerRun.get("cron_expression")).isNull();
        assertThat(schedulerRun.get("run_error")).isNull();

        // Documented metadata refresh step: sync the target data source schema.
        ResponseEntity<Map<String, Object>> sync = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + targetSourceId + "/sync",
                Map.of("schemas", List.of(TARGET_SCHEMA)),
                adminToken);
        assertThat(sync.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(sync.getBody()).containsEntry("status", "SUCCEEDED");
        ResponseEntity<Map<String, Object>> targetAssets = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + targetSourceId
                        + "&assetType=PHYSICAL_TABLE&keyword=orders_full",
                adminToken);
        assertThat(targetAssets.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(targetAssets.getBody()).containsEntry("total", 1);
        @SuppressWarnings("unchecked")
        Map<String, Object> targetAsset =
                (Map<String, Object>) ((List<?>) targetAssets.getBody().get("items")).get(0);
        assertThat(targetAsset)
                .containsEntry("physicalName", "orders_full")
                .containsEntry("schemaName", TARGET_SCHEMA)
                .containsEntry("columnCount", 4)
                .containsEntry("sourceComment", "采集订单表");

        // A second FULL_OVERWRITE replaces the previous rows (no accumulation).
        jdbcTemplate.update("INSERT INTO " + SOURCE_SCHEMA + ".orders (id, order_no, amount, note)"
                + " VALUES (4, 'D-4', 40.00, 'fourth')");
        Map<String, Object> second = runAndAwait(collectionId);
        assertThat(second)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 4)
                .containsEntry("rowsWritten", 4);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_full", Long.class))
                .isEqualTo(4L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_full WHERE order_no = 'A-1'",
                Long.class)).isEqualTo(1L);

        // Audit: trigger and completion summaries exist without sensitive data.
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE resource_type = 'collection'"
                + " AND resource_id = ? AND action = 'GOV_COLLECTION_RUN'",
                collectionId.toString())).isEqualTo(2L);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE resource_type = 'collection_run'"
                + " AND resource_id = ? AND action = 'GOV_COLLECTION_RUN'",
                runId.toString())).isEqualTo(1L);
        List<String> auditDetails = jdbcTemplate.queryForList(
                "SELECT COALESCE(detail, '') FROM audit_log WHERE action = 'GOV_COLLECTION_RUN'"
                        + " AND (resource_id = ? OR resource_id = ?)",
                String.class,
                collectionId.toString(),
                runId.toString());
        assertThat(auditDetails).isNotEmpty();
        for (String detail : auditDetails) {
            assertThat(detail).doesNotContain(testDbPassword);
            assertThat(detail).doesNotContain("A-1");
        }
    }

    @Test
    void appendAccumulatesRowsAndRepeatedRunsAreAtLeastOnce() {
        UUID collectionId = createCollection(
                "订单追加采集", null, "orders_append", "APPEND", true);
        Map<String, Object> first = runAndAwait(collectionId);
        assertThat(first)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 3)
                .containsEntry("rowsWritten", 3);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_append", Long.class))
                .isEqualTo(3L);

        jdbcTemplate.update("INSERT INTO " + SOURCE_SCHEMA + ".orders (id, order_no, amount, note)"
                + " VALUES (4, 'D-4', 40.00, 'fourth')");
        Map<String, Object> second = runAndAwait(collectionId);
        assertThat(second)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 4)
                .containsEntry("rowsWritten", 4);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_append", Long.class))
                .isEqualTo(7L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_append WHERE id = 1", Long.class))
                .isEqualTo(2L);
        // Auto-created table carries the fallback table comment (collection name)
        // and inherits column comments.
        assertThat(tableComment("orders_append")).isEqualTo("订单追加采集");
        assertThat(columnComments("orders_append")).containsEntry("amount", "订单金额");
    }

    @Test
    void existingCompatibleTargetIsAllowedAndReplacedByFullOverwriteInsteadOf409() {
        // 口径：既有兼容目标表允许存在（不返回 409），FULL_OVERWRITE 校验列/类型后替换其数据。
        jdbcTemplate.execute("CREATE TABLE " + TARGET_SCHEMA + ".orders_existing ("
                + "id BIGINT NOT NULL, order_no VARCHAR(64) NOT NULL,"
                + " amount NUMERIC(12,2) NOT NULL, note TEXT, remark VARCHAR(32))");
        commentTarget("orders_existing", "已有目标表", Map.of(
                "id", "订单主键", "order_no", "订单号", "amount", "订单金额",
                "note", "备注", "remark", "备注2"));
        jdbcTemplate.update("INSERT INTO " + TARGET_SCHEMA
                + ".orders_existing (id, order_no, amount, note, remark)"
                + " VALUES (99, 'OLD', 1.00, 'old', 'r')");
        UUID compatible = createCollection(
                "已有兼容目标", null, "orders_existing", "FULL_OVERWRITE", true);
        // runAndAwait asserts the run endpoint returns 201 (not 409) and the
        // existing target table is kept (not re-created) while its rows are replaced.
        Map<String, Object> compatibleRun = runAndAwait(compatible);
        assertThat(compatibleRun).containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsWritten", 3);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_existing WHERE order_no = 'OLD'",
                Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_existing", Long.class))
                .isEqualTo(3L);
        // Existing table keeps its own table comment (not re-created).
        assertThat(tableComment("orders_existing")).isEqualTo("已有目标表");
    }

    @Test
    void existingTargetValidationRejectsMissingAndIncompatibleColumns() {
        // Missing source column on target: rejected, old rows intact.
        jdbcTemplate.execute("CREATE TABLE " + TARGET_SCHEMA + ".orders_missing ("
                + "id BIGINT NOT NULL, order_no VARCHAR(64) NOT NULL)");
        commentTarget("orders_missing", "缺少列的目标表", Map.of("id", "订单主键", "order_no", "订单号"));
        jdbcTemplate.update("INSERT INTO " + TARGET_SCHEMA
                + ".orders_missing (id, order_no) VALUES (1, 'KEEP')");
        UUID missing = createCollection(
                "缺少目标列", null, "orders_missing", "FULL_OVERWRITE", true);
        Map<String, Object> missingRun = runAndAwait(missing);
        assertThat(missingRun).containsEntry("status", "FAILED");
        assertThat(String.valueOf(missingRun.get("errorMessage")))
                .contains("target table is missing column: amount");
        assertThat(missingRun.get("rowsWritten")).isEqualTo(0);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_missing", Long.class))
                .isEqualTo(1L);

        // Incompatible target column type: rejected, old rows intact.
        jdbcTemplate.execute("CREATE TABLE " + TARGET_SCHEMA + ".orders_badtype ("
                + "id BIGINT NOT NULL, order_no VARCHAR(64) NOT NULL,"
                + " amount VARCHAR(64), note TEXT)");
        commentTarget("orders_badtype", "类型不兼容的目标表", Map.of(
                "id", "订单主键", "order_no", "订单号", "amount", "订单金额", "note", "备注"));
        jdbcTemplate.update("INSERT INTO " + TARGET_SCHEMA
                + ".orders_badtype (id, order_no, amount, note) VALUES (1, 'KEEP', 'x', NULL)");
        UUID badType = createCollection(
                "目标类型不兼容", null, "orders_badtype", "FULL_OVERWRITE", true);
        Map<String, Object> badTypeRun = runAndAwait(badType);
        assertThat(badTypeRun).containsEntry("status", "FAILED");
        assertThat(String.valueOf(badTypeRun.get("errorMessage")))
                .contains("target column amount has incompatible type")
                .contains("expected NUMERIC(12,2)");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_badtype", Long.class))
                .isEqualTo(1L);

        // createTarget=false and target absent: clear failure, no table created.
        UUID absent = createCollection(
                "目标不存在不建表", null, "orders_absent", "FULL_OVERWRITE", false);
        Map<String, Object> absentRun = runAndAwait(absent);
        assertThat(absentRun).containsEntry("status", "FAILED");
        assertThat(String.valueOf(absentRun.get("errorMessage")))
                .contains("target table does not exist and createTarget is false");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT to_regclass('" + TARGET_SCHEMA + ".orders_absent') IS NULL", Boolean.class))
                .isTrue();
        UUID absentRunId = UUID.fromString((String) absentRun.get("runId"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM sched_task_run WHERE run_id = ?", String.class, absentRunId))
                .isEqualTo("FAILED");

        // Target relation is a view: rejected.
        jdbcTemplate.execute("CREATE VIEW " + TARGET_SCHEMA + ".orders_view AS"
                + " SELECT 1::BIGINT AS id, 'X'::VARCHAR(64) AS order_no,"
                + " 0::NUMERIC(12,2) AS amount, NULL::TEXT AS note");
        jdbcTemplate.execute("COMMENT ON VIEW " + TARGET_SCHEMA + ".orders_view IS '订单视图'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + TARGET_SCHEMA + ".orders_view.id IS '订单主键'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + TARGET_SCHEMA + ".orders_view.order_no IS '订单号'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + TARGET_SCHEMA + ".orders_view.amount IS '订单金额'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + TARGET_SCHEMA + ".orders_view.note IS '备注'");
        UUID viewTarget = createCollection(
                "目标是视图", null, "orders_view", "FULL_OVERWRITE", true);
        Map<String, Object> viewRun = runAndAwait(viewTarget);
        assertThat(viewRun).containsEntry("status", "FAILED");
        assertThat(String.valueOf(viewRun.get("errorMessage")))
                .contains("target relation is a view");

        // Source asset disabled after the definition was created: run re-validates.
        UUID disabledSource = createCollection(
                "来源停用", null, "orders_disabled_source", "FULL_OVERWRITE", true);
        jdbcTemplate.update("UPDATE gov_asset SET enabled = FALSE WHERE id = ?", assetId);
        try {
            Map<String, Object> disabledRun = runAndAwait(disabledSource);
            assertThat(disabledRun).containsEntry("status", "FAILED");
            assertThat(String.valueOf(disabledRun.get("errorMessage")))
                    .contains("source asset is disabled");
        } finally {
            jdbcTemplate.update("UPDATE gov_asset SET enabled = TRUE WHERE id = ?", assetId);
        }
    }

    @Test
    void failedFullOverwriteRollsBackAndErrorMessagesDoNotLeakValuesOrPasswords() {
        jdbcTemplate.execute("CREATE TABLE " + TARGET_SCHEMA + ".orders_atomic ("
                + "id BIGINT NOT NULL, order_no VARCHAR(64) NOT NULL,"
                + " amount NUMERIC(12,2) NOT NULL, note TEXT,"
                + " CONSTRAINT uk_orders_atomic_no UNIQUE (order_no))");
        commentTarget("orders_atomic", "原子替换目标表", Map.of(
                "id", "订单主键", "order_no", "订单号", "amount", "订单金额", "note", "备注"));
        jdbcTemplate.update("INSERT INTO " + TARGET_SCHEMA
                + ".orders_atomic (id, order_no, amount, note) VALUES (999, 'OLD-1', 1.00, 'old')");
        // Duplicate order_no in the source makes the batch insert violate the
        // target unique constraint after the delete inside the transaction.
        jdbcTemplate.update("INSERT INTO " + SOURCE_SCHEMA + ".orders (id, order_no, amount, note)"
                + " VALUES (99, 'A-1', 9.99, 'secret-source-value')");
        UUID collectionId = createCollection(
                "失败回滚采集", null, "orders_atomic", "FULL_OVERWRITE", true);
        Map<String, Object> run = runAndAwait(collectionId);
        assertThat(run).containsEntry("status", "FAILED");
        String errorMessage = String.valueOf(run.get("errorMessage"));
        assertThat(errorMessage).startsWith("database operation failed");
        assertThat(errorMessage).doesNotContain("A-1")
                .doesNotContain("OLD-1")
                .doesNotContain("secret-source-value")
                .doesNotContain(testDbPassword);
        assertThat(run.get("rowsWritten")).isEqualTo(0);
        assertThat(((Number) run.get("rowsRead")).longValue()).isPositive();
        // Rollback restored the original row and left no half-written data.
        List<Map<String, Object>> targetRows = jdbcTemplate.queryForList(
                "SELECT id, order_no FROM " + TARGET_SCHEMA + ".orders_atomic");
        assertThat(targetRows).hasSize(1);
        assertThat(targetRows.get(0)).containsEntry("order_no", "OLD-1");
        UUID runId = UUID.fromString((String) run.get("runId"));
        // The collection row is finalized just before the handler rethrows; the
        // scheduler records its own FAILED state asynchronously after that.
        Map<String, Object> schedulerRun = null;
        long schedulerDeadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < schedulerDeadline) {
            schedulerRun = jdbcTemplate.queryForMap(
                    "SELECT status, error_message FROM sched_task_run WHERE run_id = ?", runId);
            String schedulerStatus = String.valueOf(schedulerRun.get("status"));
            if ("SUCCEEDED".equals(schedulerStatus) || "FAILED".equals(schedulerStatus)
                    || "CANCELED".equals(schedulerStatus)) {
                break;
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        assertThat(schedulerRun).containsEntry("status", "FAILED");
        assertThat(String.valueOf(schedulerRun.get("error_message")))
                .doesNotContain("A-1")
                .doesNotContain(testDbPassword);
    }

    @Test
    void activeRunConflictDisabledCollectionAndHandlerCancellation() {
        UUID collectionId = createCollection(
                "并发保护采集", null, "orders_conflict", "FULL_OVERWRITE", true);
        String taskCode = "gov.collection." + collectionId;
        UUID activeSchedulerRun = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO sched_task_run (run_id, task_id, task_code, trigger_type, status,"
                        + " attempt, idempotency_key, created_at, updated_at)"
                        + " VALUES (?, NULL, ?, 'MANUAL', 'QUEUED', 1, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                activeSchedulerRun,
                taskCode,
                "test-" + activeSchedulerRun);
        ResponseEntity<Map<String, Object>> conflict = post(
                restTemplate,
                "/api/v1/governance/collections/" + collectionId + "/run",
                Map.of(),
                adminToken);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_collection_run WHERE collection_id = ?",
                Long.class,
                collectionId)).isZero();
        jdbcTemplate.update("DELETE FROM sched_task_run WHERE run_id = ?", activeSchedulerRun);

        // Repeated trigger after the active run is gone works and reuses the definition.
        Map<String, Object> succeeded = runAndAwait(collectionId);
        assertThat(succeeded).containsEntry("status", "SUCCEEDED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sched_task_definition WHERE code = ? AND cron_expression IS NULL",
                Long.class,
                taskCode)).isEqualTo(1L);

        // Disabled collection cannot be triggered.
        UUID disabled = createCollection(
                "停用采集", null, "orders_disabled", "FULL_OVERWRITE", true);
        jdbcTemplate.update("UPDATE gov_collection SET enabled = FALSE WHERE id = ?", disabled);
        ResponseEntity<Map<String, Object>> disabledResponse = post(
                restTemplate,
                "/api/v1/governance/collections/" + disabled + "/run",
                Map.of(),
                adminToken);
        assertThat(disabledResponse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(String.valueOf(disabledResponse.getBody().get("message")))
                .contains("collection is disabled");

        // Handler respects cancellation and timeout before copying anything.
        UUID cancelledCollection = createCollection(
                "取消采集", null, "orders_cancel", "FULL_OVERWRITE", true);
        UUID cancelledRunId = UUID.randomUUID();
        CollectionTestSupport.RecordingTaskContext cancelledContext =
                new CollectionTestSupport.RecordingTaskContext(
                        cancelledRunId,
                        "gov.collection." + cancelledCollection,
                        Map.of("collectionId", cancelledCollection.toString()),
                        true,
                        false);
        assertThatThrownBy(() -> taskHandler.execute(cancelledContext))
                .isInstanceOf(TaskCancelledException.class);
        Map<String, Object> cancelledRow = jdbcTemplate.queryForMap(
                "SELECT status, rows_read, rows_written, error_message FROM gov_collection_run"
                        + " WHERE run_id = ?",
                cancelledRunId);
        assertThat(cancelledRow).containsEntry("status", "CANCELLED")
                .containsEntry("rows_read", 0L)
                .containsEntry("rows_written", 0L)
                .containsEntry("error_message", "collection run cancelled");

        UUID timedOutRunId = UUID.randomUUID();
        CollectionTestSupport.RecordingTaskContext timedOutContext =
                new CollectionTestSupport.RecordingTaskContext(
                        timedOutRunId,
                        "gov.collection." + cancelledCollection,
                        Map.of("collectionId", cancelledCollection.toString()),
                        false,
                        true);
        assertThatThrownBy(() -> taskHandler.execute(timedOutContext))
                .isInstanceOf(TaskTimeoutException.class);
        Map<String, Object> timedOutRow = jdbcTemplate.queryForMap(
                "SELECT status, error_message FROM gov_collection_run WHERE run_id = ?",
                timedOutRunId);
        assertThat(timedOutRow).containsEntry("status", "CANCELLED")
                .containsEntry("error_message", "collection run timed out");
        assertThat(cancelledContext.logs()).noneMatch(log -> log.contains(testDbPassword));
        assertThat(timedOutContext.logs()).noneMatch(log -> log.contains(testDbPassword));

        // Invalid/missing handler params fail clearly without writing a run row.
        assertThatThrownBy(() -> taskHandler.execute(
                new CollectionTestSupport.RecordingTaskContext(
                        UUID.randomUUID(),
                        "gov.collection.invalid",
                        Map.of(),
                        false,
                        false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("params.collectionId");
        assertThatThrownBy(() -> taskHandler.execute(
                new CollectionTestSupport.RecordingTaskContext(
                        UUID.randomUUID(),
                        "gov.collection.invalid",
                        Map.of("collectionId", UUID.randomUUID().toString()),
                        false,
                        false)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("collection not found");
    }

    @Test
    void physicalViewCanBeCollected() {
        jdbcTemplate.execute("CREATE VIEW " + SOURCE_SCHEMA + ".v_orders AS"
                + " SELECT id, order_no, amount FROM " + SOURCE_SCHEMA + ".orders"
                + " WHERE amount > 10");
        jdbcTemplate.execute("COMMENT ON VIEW " + SOURCE_SCHEMA + ".v_orders IS '订单视图'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".v_orders.id IS '订单主键'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".v_orders.order_no IS '订单号'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".v_orders.amount IS '订单金额'");
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        UUID viewAssetId = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_asset WHERE source_id = ? AND schema_name = ?"
                        + " AND physical_name = 'v_orders' AND asset_type = 'PHYSICAL_VIEW'",
                UUID.class,
                sourceId,
                SOURCE_SCHEMA);
        UUID collectionId = createCollection(
                viewAssetId, "视图采集", null, "v_orders_copy", "FULL_OVERWRITE", true);
        Map<String, Object> run = runAndAwait(collectionId);
        assertThat(run).containsEntry("status", "SUCCEEDED").containsEntry("rowsRead", 3)
                .containsEntry("rowsWritten", 3);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".v_orders_copy", Long.class))
                .isEqualTo(3L);
        assertThat(columnComments("v_orders_copy"))
                .containsEntry("id", "订单主键")
                .containsEntry("order_no", "订单号")
                .containsEntry("amount", "订单金额");
    }

    @Test
    void sourceSelectUsesStatementQueryTimeoutFromTaskTimeout() {
        jdbcTemplate.execute("CREATE VIEW " + SOURCE_SCHEMA + ".v_slow AS"
                + " SELECT o.id, o.order_no, o.amount, o.note FROM " + SOURCE_SCHEMA + ".orders o"
                + " WHERE (SELECT 1 FROM pg_sleep(5)) = 1");
        jdbcTemplate.execute("COMMENT ON VIEW " + SOURCE_SCHEMA + ".v_slow IS '慢查询视图'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".v_slow.id IS '订单主键'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".v_slow.order_no IS '订单号'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".v_slow.amount IS '订单金额'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".v_slow.note IS '备注'");
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        UUID viewAssetId = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_asset WHERE source_id = ? AND schema_name = ?"
                        + " AND physical_name = 'v_slow' AND asset_type = 'PHYSICAL_VIEW'",
                UUID.class,
                sourceId,
                SOURCE_SCHEMA);
        UUID collectionId = createCollection(
                viewAssetId, "超时采集", null, "slow_copy", "FULL_OVERWRITE", true);
        UUID runId = UUID.randomUUID();
        String taskCode = "gov.collection." + collectionId;
        // A 1-second task timeout caps the source SELECT query timeout to 1s
        // (default is 300s); the slow view would otherwise sleep ~5s per row.
        CollectionTestSupport.RecordingTaskContext context =
                new CollectionTestSupport.RecordingTaskContext(
                        runId,
                        taskCode,
                        Map.of("collectionId", collectionId.toString()),
                        false,
                        false,
                        1);
        long startNanos = System.nanoTime();
        assertThatThrownBy(() -> taskHandler.execute(context))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("database operation failed");
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        assertThat(elapsedMillis).as("query timeout should fire quickly").isLessThan(10_000L);
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, rows_read, rows_written, error_message FROM gov_collection_run"
                        + " WHERE run_id = ?",
                runId);
        assertThat(row)
                .containsEntry("status", "FAILED")
                .containsEntry("rows_read", 0L)
                .containsEntry("rows_written", 0L);
        assertThat(String.valueOf(row.get("error_message")))
                .startsWith("database operation failed");
        assertThat(context.logs()).noneMatch(log -> log.contains(testDbPassword));
        // The target table auto-created before the timed-out SELECT was rolled back/dropped.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT to_regclass('" + TARGET_SCHEMA + ".slow_copy') IS NULL", Boolean.class))
                .isTrue();
    }

    @Test
    void targetDmlUsesQueryTimeoutFromTaskTimeout() throws Exception {
        jdbcTemplate.execute("CREATE TABLE " + TARGET_SCHEMA + ".orders_locked ("
                + "id BIGINT NOT NULL, order_no VARCHAR(64) NOT NULL,"
                + " amount NUMERIC(12,2) NOT NULL, note TEXT)");
        commentTarget("orders_locked", "锁定目标表", Map.of(
                "id", "订单主键", "order_no", "订单号", "amount", "订单金额", "note", "备注"));
        jdbcTemplate.update("INSERT INTO " + TARGET_SCHEMA
                + ".orders_locked (id, order_no, amount, note) VALUES (999, 'OLD-1', 1.00, 'old')");
        UUID collectionId = createCollection(
                "目标锁等待采集", null, "orders_locked", "FULL_OVERWRITE", true);
        UUID runId = UUID.randomUUID();
        String taskCode = "gov.collection." + collectionId;
        CollectionTestSupport.RecordingTaskContext context =
                new CollectionTestSupport.RecordingTaskContext(
                        runId,
                        taskCode,
                        Map.of("collectionId", collectionId.toString()),
                        false,
                        false,
                        1);
        try (Connection lockConnection = dataSource.getConnection()) {
            lockConnection.setAutoCommit(false);
            try (Statement lock = lockConnection.createStatement()) {
                lock.execute("LOCK TABLE " + TARGET_SCHEMA
                        + ".orders_locked IN ACCESS EXCLUSIVE MODE");
            }
            // Failsafe: release after 8s so a broken timeout cannot hang the suite.
            Thread release = new Thread(() -> {
                try {
                    Thread.sleep(8_000L);
                    lockConnection.rollback();
                } catch (Exception ignored) {
                    // connection already released/closed by the test
                }
            }, "collection-lock-release");
            release.setDaemon(true);
            release.start();
            try {
                long startNanos = System.nanoTime();
                assertThatThrownBy(() -> taskHandler.execute(context))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("database operation failed");
                long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
                assertThat(elapsedMillis)
                        .as("target DELETE query timeout should fire quickly")
                        .isLessThan(10_000L);
            } finally {
                lockConnection.rollback();
            }
        }
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, rows_read, rows_written, error_message FROM gov_collection_run"
                        + " WHERE run_id = ?",
                runId);
        assertThat(row)
                .containsEntry("status", "FAILED")
                .containsEntry("rows_read", 0L)
                .containsEntry("rows_written", 0L);
        assertThat(String.valueOf(row.get("error_message")))
                .startsWith("database operation failed");
        // The blocked DELETE was cancelled/rolled back: the old row is intact.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_locked WHERE order_no = 'OLD-1'",
                Long.class)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TARGET_SCHEMA + ".orders_locked", Long.class))
                .isEqualTo(1L);
        assertThat(context.logs()).noneMatch(log -> log.contains(testDbPassword));
    }

    @Test
    void inactiveSourceColumnsAreSkipped() {
        jdbcTemplate.execute("ALTER TABLE " + SOURCE_SCHEMA + ".orders DROP COLUMN note");
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT active FROM gov_column WHERE asset_id = ? AND name = 'note'",
                Boolean.class,
                assetId)).isFalse();
        UUID collectionId = createCollection(
                "活跃列采集", null, "orders_active_cols", "FULL_OVERWRITE", true);
        Map<String, Object> run = runAndAwait(collectionId);
        assertThat(run).containsEntry("status", "SUCCEEDED").containsEntry("rowsRead", 3)
                .containsEntry("rowsWritten", 3);
        List<String> targetColumns = jdbcTemplate.queryForList(
                "SELECT column_name FROM information_schema.columns"
                        + " WHERE table_schema = ? AND table_name = 'orders_active_cols'"
                        + " ORDER BY ordinal_position",
                String.class,
                TARGET_SCHEMA);
        assertThat(targetColumns).containsExactly("id", "order_no", "amount");
        assertThat(columnComments("orders_active_cols"))
                .containsEntry("id", "订单主键")
                .containsEntry("order_no", "订单号")
                .containsEntry("amount", "订单金额")
                .doesNotContainKey("note");
    }

    private UUID createCollection(
            String name, String description, String targetTable, String mode, boolean createTarget) {
        return createCollection(assetId, name, description, targetTable, mode, createTarget);
    }

    private UUID createCollection(
            UUID sourceAssetId,
            String name,
            String description,
            String targetTable,
            String mode,
            boolean createTarget) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/collections",
                collectionBody(
                        unique("col"), name, description, sourceAssetId, targetSourceId,
                        TARGET_SCHEMA, targetTable, mode, createTarget, true),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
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
        assertThat(triggered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID runId = UUID.fromString((String) triggered.getBody().get("runId"));
        return CollectionTestSupport.awaitCollectionRun(
                restTemplate, adminToken, collectionId, runId);
    }

    private String tableComment(String table) {
        return jdbcTemplate.queryForObject(
                "SELECT obj_description(c.oid, 'pg_class') FROM pg_class c"
                        + " JOIN pg_namespace n ON n.oid = c.relnamespace"
                        + " WHERE n.nspname = ? AND c.relname = ?",
                String.class,
                TARGET_SCHEMA,
                table);
    }

    private Map<String, String> columnComments(String table) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT a.attname AS column_name, col_description(c.oid, a.attnum) AS comment"
                        + " FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
                        + " JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0"
                        + " AND NOT a.attisdropped"
                        + " WHERE n.nspname = ? AND c.relname = ? ORDER BY a.attnum",
                TARGET_SCHEMA,
                table);
        Map<String, String> comments = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            comments.put((String) row.get("column_name"), (String) row.get("comment"));
        }
        return comments;
    }

    private void commentTarget(String table, String tableComment, Map<String, String> columnComments) {
        jdbcTemplate.execute("COMMENT ON TABLE " + TARGET_SCHEMA + "." + table + " IS '"
                + tableComment.replace("'", "''") + "'");
        for (Map.Entry<String, String> entry : columnComments.entrySet()) {
            jdbcTemplate.execute("COMMENT ON COLUMN " + TARGET_SCHEMA + "." + table + "."
                    + entry.getKey() + " IS '" + entry.getValue().replace("'", "''") + "'");
        }
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }
}
