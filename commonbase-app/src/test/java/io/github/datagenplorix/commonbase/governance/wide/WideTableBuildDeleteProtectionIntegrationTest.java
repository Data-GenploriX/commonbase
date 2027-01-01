package io.github.datagenplorix.commonbase.governance.wide;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.delete;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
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
 * H5 against real PostgreSQL: a model/wide table must not be deleted while a
 * {@code gov_wide_table_build} row is QUEUED/RUNNING, and an in-flight build
 * must not switch the target table after its wide table has been deleted.
 *
 * <ul>
 *   <li>{@link #deleteIsRejectedWith409ForQueuedOrRunningBuildsAndAllowedWhenTerminal()}
 *       covers the REST guard for QUEUED and RUNNING rows (409) and that
 *       FAILED/CANCELLED rows do not block deletion (204, cascade).</li>
 *   <li>{@link #deleteIsRejectedWhileARealBuildIsRunningAndTheBuildStillCompletes()}
 *       blocks a real build on the source table, deletes through the API while
 *       the build row is RUNNING (409, build unaffected) and lets the build
 *       finish afterwards.</li>
 *   <li>{@link #inFlightBuildRefusesToSwitchTheTargetAfterTheModelIsDeletedOutOfBand()}
 *       simulates a deletion that bypasses the REST guard (direct DB delete
 *       while the build is blocked before the switch). The switch-time
 *       re-validation must fail the build, keep the old target rows/comment
 *       and clean the temporary table.</li>
 * </ul>
 */
@GovernanceIntegrationTest
class WideTableBuildDeleteProtectionIntegrationTest {

    private static final String SOURCE_SQL = "select c.id, c.name, c.email, c.phone, count(o.id) as order_count"
            + " from wide_src.customers_src c left join wide_src.orders_src o on o.customer_id = c.id"
            + " group by c.id, c.name, c.email, c.phone";
    private static final String TABLE_COMMENT = "客户宽表 - 宽表构建删除保护测试";

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordCipher passwordCipher;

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
    private String wideCode;
    private final List<UUID> modelIds = new ArrayList<>();
    private final List<Long> dataSourceIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        WideTableTestSupport.createSourceSchema(jdbcTemplate);
        WideTableTestSupport.createTargetSchema(jdbcTemplate);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        sourceId = WideTableTestSupport.insertPostgresSource(
                jdbcTemplate, passwordCipher, testJdbcUrl, testDbUsername, testDbPassword, unique("wide-guard-src"));
        dataSourceIds.add(sourceId);
        targetTable = "wide_guard_" + suffix;
        wideCode = "wide_guard_" + suffix;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", wideCode);
        body.put("name", "客户宽表");
        body.put("assetType", "WIDE_TABLE");
        body.put("description", "宽表构建删除保护测试");
        body.put("enabled", true);
        body.put("definitionSql", SOURCE_SQL);
        body.put("targetSourceId", sourceId);
        body.put("targetSchemaName", WideTableTestSupport.TGT_SCHEMA);
        body.put("targetTableName", targetTable);
        body.put("fields", List.of(
                WideTableTestSupport.field("id", "BIGINT", "客户主键"),
                WideTableTestSupport.field("name", "VARCHAR(64)", "客户名称"),
                WideTableTestSupport.field("email", "VARCHAR(128)", "客户邮箱"),
                WideTableTestSupport.field("phone", "VARCHAR(32)", "客户手机号"),
                WideTableTestSupport.field("order_count", "BIGINT", "订单数量")));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(created.getStatusCode()).as("create wide table: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        wideId = UUID.fromString((String) created.getBody().get("id"));
        modelIds.add(wideId);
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
    void deleteIsRejectedWith409ForQueuedOrRunningBuildsAndAllowedWhenTerminal() {
        UUID queuedRun = UUID.randomUUID();
        UUID runningRun = UUID.randomUUID();
        UUID failedRun = UUID.randomUUID();
        UUID cancelledRun = UUID.randomUUID();
        insertBuildRow(queuedRun, "QUEUED");
        insertBuildRow(runningRun, "RUNNING");
        insertBuildRow(failedRun, "FAILED");
        insertBuildRow(cancelledRun, "CANCELLED");

        // QUEUED/RUNNING rows protect the model; terminal history does not.
        assertDeleteConflict(queuedRun);
        assertDeleteConflict(runningRun);

        // A cancelled queued build no longer blocks, but the RUNNING row still does.
        jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET status = 'CANCELLED', finished_at = CURRENT_TIMESTAMP"
                        + " WHERE run_id = ?",
                queuedRun);
        assertDeleteConflict(runningRun);

        // Once the last active row becomes terminal the delete succeeds and the
        // build history is removed with the model (FK cascade).
        jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET status = 'FAILED', finished_at = CURRENT_TIMESTAMP"
                        + " WHERE run_id = ?",
                runningRun);
        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/governance/models/" + wideId, adminToken);
        assertThat(deleted.getStatusCode()).as("delete after terminal builds: %s", deleted.getBody())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(modelExists()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM gov_wide_table_build WHERE asset_id = ?", wideId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM gov_column WHERE asset_id = ?", wideId)).isZero();
    }

    @Test
    void deleteIsRejectedWhileARealBuildIsRunningAndTheBuildStillCompletes() throws Exception {
        UUID firstRun = triggerBuild();
        Map<String, Object> firstBuild = awaitTerminal(wideId, firstRun);
        assertThat(firstBuild).containsEntry("status", "SUCCEEDED");
        assertThat(targetRowCount()).isEqualTo(3L);

        // A new source row makes the second build's result distinguishable.
        jdbcTemplate.update("insert into wide_src.customers_src (id, name, email, phone)"
                + " values (4, 'Dave', 'dave@example.com', '13600136000')");
        jdbcTemplate.update("insert into wide_src.orders_src (id, customer_id, amount)"
                + " values (105, 4, 5.00)");

        UUID secondRun;
        // Hold an ACCESS EXCLUSIVE lock on the source table so the second build
        // blocks inside CREATE TABLE ... AS SELECT, with its build row RUNNING,
        // before it can touch the target.
        try (Connection lockConnection = DriverManager.getConnection(
                testJdbcUrl, testDbUsername, testDbPassword)) {
            lockConnection.setAutoCommit(false);
            try (Statement lock = lockConnection.createStatement()) {
                lock.execute("LOCK TABLE wide_src.customers_src IN ACCESS EXCLUSIVE MODE");
            }
            secondRun = triggerBuild();
            awaitBuildWaitingOnSource();
            assertThat(buildStatus(secondRun)).isEqualTo("RUNNING");

            // Real in-flight build: the REST delete must return 409 and leave the
            // build, the model and the old target untouched.
            ResponseEntity<String> blocked = delete(
                    restTemplate, "/api/v1/governance/models/" + wideId, adminToken);
            assertThat(blocked.getStatusCode()).as("delete during RUNNING build: %s", blocked.getBody())
                    .isEqualTo(HttpStatus.CONFLICT);
            assertThat(blocked.getBody())
                    .contains("conflict")
                    .contains("QUEUED/RUNNING")
                    .contains("cannot be deleted")
                    .contains(wideCode);
            assertThat(modelExists()).isTrue();
            assertThat(buildStatus(secondRun)).isEqualTo("RUNNING");
            assertThat(targetRowCount()).isEqualTo(3L);

            lockConnection.rollback();
        }

        // The build was not harmed by the rejected delete: it completes and
        // switches the new data into the target.
        Map<String, Object> secondBuild = awaitTerminal(wideId, secondRun);
        assertThat(secondBuild).containsEntry("status", "SUCCEEDED");
        assertThat(targetRowCount()).isEqualTo(4L);
        assertThat(jdbcTemplate.queryForObject(
                "select name from wide_tgt." + targetTable + " where id = 4", String.class))
                .isEqualTo("Dave");

        // Only after the build is terminal can the wide table be deleted.
        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/governance/models/" + wideId, adminToken);
        assertThat(deleted.getStatusCode()).as("delete after SUCCEEDED build: %s", deleted.getBody())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(modelExists()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM gov_wide_table_build WHERE asset_id = ?", wideId)).isZero();
    }

    @Test
    void inFlightBuildRefusesToSwitchTheTargetAfterTheModelIsDeletedOutOfBand() throws Exception {
        UUID firstRun = triggerBuild();
        assertThat(awaitTerminal(wideId, firstRun)).containsEntry("status", "SUCCEEDED");
        assertThat(targetRowCount()).isEqualTo(3L);
        assertThat(tableComment()).isEqualTo(TABLE_COMMENT);

        // The second build would write a fourth row; it must never reach the
        // target once the wide table is gone.
        jdbcTemplate.update("insert into wide_src.customers_src (id, name, email, phone)"
                + " values (4, 'Dave', 'dave@example.com', '13600136000')");
        jdbcTemplate.update("insert into wide_src.orders_src (id, customer_id, amount)"
                + " values (105, 4, 5.00)");

        UUID secondRun;
        try (Connection lockConnection = DriverManager.getConnection(
                testJdbcUrl, testDbUsername, testDbPassword)) {
            lockConnection.setAutoCommit(false);
            try (Statement lock = lockConnection.createStatement()) {
                lock.execute("LOCK TABLE wide_src.customers_src IN ACCESS EXCLUSIVE MODE");
            }
            secondRun = triggerBuild();
            awaitBuildWaitingOnSource();
            assertThat(buildStatus(secondRun)).isEqualTo("RUNNING");

            // Simulate a deletion that raced past the REST guard: the model row
            // (and, by FK cascade, its build rows) disappear while the handler
            // is already running with its in-memory snapshot.
            jdbcTemplate.update("DELETE FROM gov_wide_table_build WHERE asset_id = ?", wideId);
            jdbcTemplate.update("DELETE FROM gov_asset WHERE id = ?", wideId);
            assertThat(modelExists()).isFalse();
            assertThat(count("SELECT COUNT(*) FROM gov_wide_table_build WHERE asset_id = ?", wideId)).isZero();

            lockConnection.rollback();
        }

        // The handler notices the missing model at the pre-switch ownership
        // re-check and fails; the target keeps its old rows, comment and no temp.
        Map<String, Object> schedulerRun = awaitSchedulerTerminal(secondRun);
        assertThat(schedulerRun).containsEntry("status", "FAILED");
        assertThat(String.valueOf(schedulerRun.get("error_message")))
                .contains("wide table was deleted")
                .contains(wideId.toString())
                .doesNotContain(testDbPassword);
        assertThat(targetRowCount()).isEqualTo(3L);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from wide_tgt." + targetTable + " where id = 4", Long.class)).isZero();
        assertThat(tableComment()).isEqualTo(TABLE_COMMENT);
        assertThat(tempTableCount()).isZero();
        assertThat(count("SELECT COUNT(*) FROM gov_wide_table_build WHERE asset_id = ?", wideId)).isZero();
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private void assertDeleteConflict(UUID activeBuildRun) {
        ResponseEntity<String> blocked = delete(
                restTemplate, "/api/v1/governance/models/" + wideId, adminToken);
        assertThat(blocked.getStatusCode()).as("delete with active build %s: %s", activeBuildRun, blocked.getBody())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody())
                .contains("conflict")
                .contains("QUEUED/RUNNING")
                .contains("cannot be deleted")
                .contains(wideCode);
        assertThat(modelExists()).isTrue();
        assertThat(count("SELECT COUNT(*) FROM gov_wide_table_build WHERE asset_id = ?", wideId))
                .isGreaterThanOrEqualTo(1L);
    }

    private UUID triggerBuild() {
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/models/" + wideId + "/build", null, adminToken);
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

    private Map<String, Object> awaitSchedulerTerminal(UUID runId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        Map<String, Object> last = null;
        while (System.nanoTime() < deadline) {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "select status, error_message from sched_task_run where run_id = ?", runId);
            if (!rows.isEmpty()) {
                last = rows.get(0);
                String status = String.valueOf(last.get("status"));
                if (!"QUEUED".equals(status) && !"RUNNING".equals(status)) {
                    return last;
                }
            }
            Thread.sleep(200L);
        }
        throw new AssertionError("scheduler run " + runId + " did not finish; last=" + last);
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

    /**
     * Waits until the handler's {@code CREATE TABLE ... AS SELECT} is waiting
     * for the source table lock held by the test: an ungranted ACCESS SHARE
     * lock on the locked source table proves the build is RUNNING and has
     * passed its initial ownership check but has not reached the target switch.
     */
    private void awaitBuildWaitingOnSource() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            Long waiting = jdbcTemplate.queryForObject(
                    "select count(*) from pg_locks l"
                            + " join pg_class c on c.oid = l.relation"
                            + " join pg_namespace n on n.oid = c.relnamespace"
                            + " where n.nspname = ? and c.relname = 'customers_src'"
                            + " and l.mode = 'AccessShareLock' and not l.granted",
                    Long.class,
                    WideTableTestSupport.SRC_SCHEMA);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(100L);
        }
        throw new AssertionError("wide-table build did not block on wide_src.customers_src");
    }

    private void insertBuildRow(UUID runId, String status) {
        jdbcTemplate.update(
                "insert into gov_wide_table_build (run_id, asset_id, task_code, status, target_source_id,"
                        + " target_schema_name, target_table_name, rows_written, started_at, created_at,"
                        + " created_by) values (?, ?, ?, ?, ?, ?, ?, 0, ?, CURRENT_TIMESTAMP, 'wide-guard-test')",
                runId,
                wideId,
                "gov.wide-table." + wideId,
                status,
                sourceId,
                WideTableTestSupport.TGT_SCHEMA,
                targetTable,
                "RUNNING".equals(status) ? Timestamp.from(Instant.now()) : null);
    }

    private String buildStatus(UUID runId) {
        return jdbcTemplate.queryForObject(
                "select status from gov_wide_table_build where run_id = ?", String.class, runId);
    }

    private boolean modelExists() {
        return count("SELECT COUNT(*) FROM gov_asset WHERE id = ?", wideId) > 0;
    }

    private long targetRowCount() {
        return count("select count(*) from wide_tgt." + targetTable);
    }

    private String tableComment() {
        return jdbcTemplate.queryForObject(
                "select obj_description(c.oid) from pg_class c"
                        + " join pg_namespace n on n.oid = c.relnamespace"
                        + " where n.nspname = ? and c.relname = ?",
                String.class,
                WideTableTestSupport.TGT_SCHEMA,
                targetTable);
    }

    private long tempTableCount() {
        return count(
                "select count(*) from information_schema.tables where table_schema = ?"
                        + " and (starts_with(table_name, '__cbwt_') or starts_with(table_name, '__cbol_'))",
                WideTableTestSupport.TGT_SCHEMA);
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }
}
