package io.github.datagenplorix.commonbase.governance.collection;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskLogger;

/**
 * Real PostgreSQL fixtures for Phase 7 collection tests: a commented source
 * schema, a commented empty target schema, data sources created through the
 * governance API (encrypted passwords) with metadata synced for the source,
 * async run polling and cleanup of only the rows created by the tests.
 */
public final class CollectionTestSupport {

    public static final String SOURCE_SCHEMA = "gov_c_source";
    public static final String TARGET_SCHEMA = "gov_c_target";
    public static final String SOURCE_PASSWORD = "commonbase_dev";

    private CollectionTestSupport() {
    }

    public static void recreateSchemas(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + SOURCE_SCHEMA + " CASCADE");
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + TARGET_SCHEMA + " CASCADE");
        jdbcTemplate.execute("CREATE SCHEMA " + SOURCE_SCHEMA);
        jdbcTemplate.execute("COMMENT ON SCHEMA " + SOURCE_SCHEMA
                + " IS 'Phase 7 collection test source schema'");
        jdbcTemplate.execute("CREATE TABLE " + SOURCE_SCHEMA + ".orders ("
                + "id BIGINT NOT NULL, "
                + "order_no VARCHAR(64) NOT NULL, "
                + "amount NUMERIC(12,2) NOT NULL, "
                + "note TEXT)");
        jdbcTemplate.execute("COMMENT ON TABLE " + SOURCE_SCHEMA + ".orders IS '订单来源表'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".orders.id IS '订单主键'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".orders.order_no IS '订单号'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".orders.amount IS '订单金额'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".orders.note IS '备注'");
        jdbcTemplate.update("INSERT INTO " + SOURCE_SCHEMA + ".orders (id, order_no, amount, note)"
                + " VALUES (1, 'A-1', 10.50, 'first'), (2, 'A-2', 20.00, NULL), (3, 'B-3', 30.25, 'third')");
        jdbcTemplate.execute("CREATE SCHEMA " + TARGET_SCHEMA);
        jdbcTemplate.execute("COMMENT ON SCHEMA " + TARGET_SCHEMA
                + " IS 'Phase 7 collection test target schema'");
    }

    public static void dropSchemas(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + SOURCE_SCHEMA + " CASCADE");
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + TARGET_SCHEMA + " CASCADE");
    }

    public static long createJdbcSource(
            TestRestTemplate rest,
            String token,
            String code,
            String jdbcUrl,
            String username,
            String password) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        payload.put("name", "Collection " + code);
        payload.put("sourceType", "POSTGRESQL");
        payload.put("jdbcUrl", jdbcUrl);
        payload.put("username", username);
        payload.put("password", password);
        payload.put("description", "Phase 7 collection test data source");
        payload.put("enabled", true);
        ResponseEntity<Map<String, Object>> response =
                post(rest, "/api/v1/governance/data-sources", payload, token);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return idOf(response);
    }

    public static void syncSource(
            TestRestTemplate rest, String token, long sourceId, String schema) {
        ResponseEntity<Map<String, Object>> response = post(
                rest,
                "/api/v1/governance/data-sources/" + sourceId + "/sync",
                Map.of("schemas", List.of(schema)),
                token);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).containsEntry("status", "SUCCEEDED");
    }

    public static UUID findPhysicalAssetId(
            JdbcTemplate jdbcTemplate, long sourceId, String schema, String table) {
        UUID id = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_asset WHERE source_id = ? AND schema_name = ?"
                        + " AND physical_name = ? AND asset_type = 'PHYSICAL_TABLE'",
                UUID.class,
                sourceId,
                schema,
                table);
        assertThat(id).isNotNull();
        return id;
    }

    public static String dataSourceName(JdbcTemplate jdbcTemplate, long sourceId) {
        return jdbcTemplate.queryForObject(
                "SELECT name FROM gov_data_source WHERE id = ?", String.class, sourceId);
    }

    public static Map<String, Object> awaitCollectionRun(
            TestRestTemplate rest, String token, UUID collectionId, UUID runId) {
        long deadline = System.currentTimeMillis() + 30_000L;
        Map<String, Object> last = null;
        while (System.currentTimeMillis() < deadline) {
            ResponseEntity<Map<String, Object>> response = get(
                    rest,
                    "/api/v1/governance/collections/" + collectionId + "/runs?page=1&size=50",
                    token);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            for (Object item : (List<?>) response.getBody().get("items")) {
                @SuppressWarnings("unchecked")
                Map<String, Object> run = (Map<String, Object>) item;
                if (runId.toString().equals(run.get("runId"))) {
                    last = run;
                    String status = String.valueOf(run.get("status"));
                    if ("SUCCEEDED".equals(status) || "FAILED".equals(status)
                            || "CANCELLED".equals(status)) {
                        return run;
                    }
                }
            }
            sleep();
        }
        throw new AssertionError("collection run did not finish: " + runId + "; last=" + last);
    }

    public static Map<String, Object> awaitCheckRun(
            TestRestTemplate rest, String token, UUID runId) {
        long deadline = System.currentTimeMillis() + 30_000L;
        Map<String, Object> last = null;
        while (System.currentTimeMillis() < deadline) {
            ResponseEntity<Map<String, Object>> response = get(
                    rest, "/api/v1/governance/quality/check-runs?page=1&size=200", token);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            for (Object item : (List<?>) response.getBody().get("items")) {
                @SuppressWarnings("unchecked")
                Map<String, Object> run = (Map<String, Object>) item;
                if (runId.toString().equals(run.get("runId"))) {
                    last = run;
                    String status = String.valueOf(run.get("status"));
                    if ("SUCCEEDED".equals(status) || "FAILED".equals(status)
                            || "CANCELLED".equals(status)) {
                        return run;
                    }
                }
            }
            sleep();
        }
        throw new AssertionError("quality check run did not finish: " + runId + "; last=" + last);
    }

    private static void sleep() {
        try {
            Thread.sleep(100L);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for a run", exception);
        }
    }

    /**
     * Removes a collection definition, its runs (cascade), its manual scheduler
     * task and all audit rows created for it. Only rows keyed by the given
     * collection UUID/task code are touched.
     */
    public static void cleanupCollection(JdbcTemplate jdbcTemplate, UUID collectionId) {
        String taskCode = CollectionRunService.taskCode(collectionId);
        jdbcTemplate.update(
                "DELETE FROM audit_log WHERE resource_type = 'collection' AND resource_id = ?",
                collectionId.toString());
        jdbcTemplate.update(
                "DELETE FROM audit_log WHERE resource_type = 'collection_run'"
                        + " AND resource_id IN (SELECT run_id::text FROM gov_collection_run"
                        + " WHERE collection_id = ?)",
                collectionId);
        jdbcTemplate.update("DELETE FROM audit_log WHERE actor = ?", truncate("scheduler:" + taskCode, 128));
        jdbcTemplate.update(
                "DELETE FROM audit_log WHERE resource_type = 'scheduler_task' AND resource_id = ?",
                taskCode);
        jdbcTemplate.update(
                "DELETE FROM sched_task_run_log WHERE run_id IN"
                        + " (SELECT run_id FROM sched_task_run WHERE task_code = ?)",
                taskCode);
        jdbcTemplate.update("DELETE FROM sched_task_run WHERE task_code = ?", taskCode);
        jdbcTemplate.update("DELETE FROM sched_task_definition WHERE code = ?", taskCode);
        jdbcTemplate.update("DELETE FROM gov_collection WHERE id = ?", collectionId);
        jdbcTemplate.update("DELETE FROM gov_collection_run WHERE collection_id = ?", collectionId);
    }

    public static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /**
     * Minimal in-memory {@link TaskContext} for invoking a handler directly
     * (without the scheduler) to test cancellation/timeout handling.
     */
    public static final class RecordingTaskContext implements TaskContext {

        private final UUID runId;
        private final String taskCode;
        private final Map<String, Object> params;
        private final List<String> logs = new ArrayList<>();
        private final boolean cancelled;
        private final boolean timedOut;
        private final Integer timeoutSeconds;
        private final TaskLogger logger = new TaskLogger() {
            @Override
            public void debug(String message) {
                logs.add("DEBUG " + message);
            }

            @Override
            public void info(String message) {
                logs.add("INFO " + message);
            }

            @Override
            public void warn(String message) {
                logs.add("WARN " + message);
            }

            @Override
            public void error(String message) {
                logs.add("ERROR " + message);
            }
        };

        public RecordingTaskContext(
                UUID runId,
                String taskCode,
                Map<String, Object> params,
                boolean cancelled,
                boolean timedOut) {
            this(runId, taskCode, params, cancelled, timedOut, null);
        }

        public RecordingTaskContext(
                UUID runId,
                String taskCode,
                Map<String, Object> params,
                boolean cancelled,
                boolean timedOut,
                Integer timeoutSeconds) {
            this.runId = runId;
            this.taskCode = taskCode;
            this.params = params;
            this.cancelled = cancelled;
            this.timedOut = timedOut;
            this.timeoutSeconds = timeoutSeconds;
        }

        public List<String> logs() {
            return logs;
        }

        @Override
        public UUID runId() {
            return runId;
        }

        @Override
        public String taskCode() {
            return taskCode;
        }

        @Override
        public int attempt() {
            return 1;
        }

        @Override
        public String idempotencyKey() {
            return runId.toString();
        }

        @Override
        public Map<String, Object> params() {
            return params;
        }

        @Override
        public TaskLogger logger() {
            return logger;
        }

        @Override
        public Integer timeoutSeconds() {
            return timeoutSeconds;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public boolean isTimedOut() {
            return timedOut;
        }
    }

    public static Map<String, Object> collectionBody(
            String code,
            String name,
            String description,
            UUID sourceAssetId,
            long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            String writeMode,
            boolean createTarget,
            boolean enabled) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (code != null) {
            body.put("code", code);
        }
        body.put("name", name);
        body.put("description", description);
        body.put("sourceAssetId", sourceAssetId.toString());
        body.put("targetSourceId", targetSourceId);
        body.put("targetSchemaName", targetSchemaName);
        body.put("targetTableName", targetTableName);
        body.put("writeMode", writeMode);
        body.put("createTarget", createTarget);
        body.put("enabled", enabled);
        return body;
    }

    public static Instant now() {
        return Instant.now();
    }
}
