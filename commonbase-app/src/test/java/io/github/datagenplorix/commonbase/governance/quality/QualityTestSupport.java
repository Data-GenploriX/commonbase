package io.github.datagenplorix.commonbase.governance.quality;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static org.assertj.core.api.Assertions.assertThat;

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
 * Real PostgreSQL fixtures for Phase 7 quality execution tests. The sample
 * table is commented and holds: a duplicate code, a bad email, an amount above
 * 100, one null note and one null amount, so every rule type can PASS and FAIL
 * deterministically. Cleanup only touches rows keyed by test-created ids.
 */
public final class QualityTestSupport {

    public static final String SCHEMA = "gov_q_source";

    private QualityTestSupport() {
    }

    public static void recreateSchema(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        jdbcTemplate.execute("CREATE SCHEMA " + SCHEMA);
        jdbcTemplate.execute("COMMENT ON SCHEMA " + SCHEMA
                + " IS 'Phase 7 quality test source schema'");
        jdbcTemplate.execute("CREATE TABLE " + SCHEMA + ".customer_checks ("
                + "id BIGINT NOT NULL, "
                + "code VARCHAR(32) NOT NULL, "
                + "email VARCHAR(128), "
                + "amount NUMERIC(12,2), "
                + "note TEXT)");
        jdbcTemplate.execute("COMMENT ON TABLE " + SCHEMA + ".customer_checks IS '客户质量检查表'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SCHEMA + ".customer_checks.id IS '主键'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SCHEMA + ".customer_checks.code IS '客户编码'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SCHEMA + ".customer_checks.email IS '邮箱'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SCHEMA + ".customer_checks.amount IS '金额'");
        jdbcTemplate.execute("COMMENT ON COLUMN " + SCHEMA + ".customer_checks.note IS '备注'");
        jdbcTemplate.update("INSERT INTO " + SCHEMA + ".customer_checks"
                + " (id, code, email, amount, note) VALUES"
                + " (1, 'A1', 'a@example.com', 10.00, 'ok'),"
                + " (2, 'A1', 'bad-email', 150.00, NULL),"
                + " (3, 'B2', 'c@example.com', 50.00, 'x'),"
                + " (4, 'C3', 'd@example.com', NULL, 'y')");
    }

    public static void dropSchema(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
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
        payload.put("name", "Quality " + code);
        payload.put("sourceType", "POSTGRESQL");
        payload.put("jdbcUrl", jdbcUrl);
        payload.put("username", username);
        payload.put("password", password);
        payload.put("description", "Phase 7 quality test data source");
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

    public static Map<String, UUID> columnIds(JdbcTemplate jdbcTemplate, UUID assetId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT name, id FROM gov_column WHERE asset_id = ? AND active = TRUE", assetId);
        Map<String, UUID> columns = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            columns.put((String) row.get("name"), (UUID) row.get("id"));
        }
        return columns;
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

    public static void cleanupRule(JdbcTemplate jdbcTemplate, long ruleId) {
        jdbcTemplate.update("DELETE FROM gov_quality_rule WHERE id = ?", ruleId);
        jdbcTemplate.update(
                "DELETE FROM audit_log WHERE resource_type = 'quality_rule' AND resource_id = ?",
                String.valueOf(ruleId));
    }

    public static void cleanupCheckRun(JdbcTemplate jdbcTemplate, UUID runId) {
        jdbcTemplate.update(
                "DELETE FROM audit_log WHERE resource_type = 'quality_check_run' AND resource_id = ?",
                runId.toString());
        jdbcTemplate.update("DELETE FROM gov_quality_check_run WHERE run_id = ?", runId);
    }

    public static void cleanupTaskCode(JdbcTemplate jdbcTemplate, String taskCode) {
        jdbcTemplate.update(
                "DELETE FROM audit_log WHERE actor = ?", truncate("scheduler:" + taskCode, 128));
        jdbcTemplate.update(
                "DELETE FROM audit_log WHERE resource_type = 'scheduler_task' AND resource_id = ?",
                taskCode);
        jdbcTemplate.update(
                "DELETE FROM sched_task_run_log WHERE run_id IN"
                        + " (SELECT run_id FROM sched_task_run WHERE task_code = ?)",
                taskCode);
        jdbcTemplate.update("DELETE FROM sched_task_run WHERE task_code = ?", taskCode);
        jdbcTemplate.update("DELETE FROM sched_task_definition WHERE code = ?", taskCode);
    }

    public static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private static void sleep() {
        try {
            Thread.sleep(100L);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for a check run", exception);
        }
    }

    public static Map<String, Object> ruleBody(
            UUID assetId, UUID columnId, String name, String ruleType, Object params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assetId", assetId.toString());
        body.put("columnId", columnId == null ? null : columnId.toString());
        body.put("name", name);
        body.put("ruleType", ruleType);
        body.put("params", params);
        body.put("severity", "ERROR");
        body.put("enabled", true);
        body.put("description", "Phase 7 quality test rule");
        return body;
    }

    /**
     * Minimal in-memory TaskContext used to invoke the quality handler without
     * the scheduler (cancellation/timeout/error-path tests).
     */
    public static final class RecordingTaskContext implements TaskContext {

        private final UUID runId;
        private final String taskCode;
        private final Map<String, Object> params;
        private final List<String> logs = new ArrayList<>();
        private final boolean cancelled;
        private final boolean timedOut;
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
            this.runId = runId;
            this.taskCode = taskCode;
            this.params = params;
            this.cancelled = cancelled;
            this.timedOut = timedOut;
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
            return null;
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
}
