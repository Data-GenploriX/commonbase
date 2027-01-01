package io.github.datagenplorix.commonbase.governance.quality;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * JDBC access to {@code gov_quality_check_run} and inserts of
 * {@code gov_quality_result} rows. Run ids are scheduler run UUIDs; the
 * trigger endpoint inserts QUEUED and the handler marks RUNNING and finishes
 * with SUCCEEDED/FAILED/CANCELLED. Results are append-only: every run writes
 * new result rows and never overwrites earlier history.
 */
@Repository
public class QualityCheckRunRepository {

    private static final String RUN_COLUMNS = "run_id, task_code, asset_id, rule_ids, status,"
            + " rule_count, passed_count, failed_count, error_count, message, started_at,"
            + " finished_at, created_at, created_by";

    private static final RowMapper<QualityCheckRunView> RUN_MAPPER = (rs, rowNum) -> new QualityCheckRunView(
            uuid(rs, "run_id"),
            rs.getString("task_code"),
            uuid(rs, "asset_id"),
            rs.getInt("rule_count"),
            rs.getInt("passed_count"),
            rs.getInt("failed_count"),
            rs.getInt("error_count"),
            rs.getString("status"),
            rs.getString("message"),
            instant(rs, "started_at"),
            instant(rs, "finished_at"),
            instant(rs, "created_at"),
            rs.getString("created_by"));

    private final JdbcTemplate jdbcTemplate;

    public QualityCheckRunRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    void ensureQueued(
            UUID runId,
            String taskCode,
            UUID assetId,
            String ruleIdsJson,
            String status,
            Instant startedAt,
            Instant finishedAt,
            String actor) {
        jdbcTemplate.update(
                "INSERT INTO gov_quality_check_run (run_id, task_code, asset_id, rule_ids, status,"
                        + " rule_count, passed_count, failed_count, error_count, started_at, finished_at,"
                        + " created_at, created_by)"
                        + " VALUES (?, ?, ?, ?, ?, 0, 0, 0, 0, ?, ?, CURRENT_TIMESTAMP, ?)"
                        + " ON CONFLICT (run_id) DO UPDATE SET"
                        + " created_by = COALESCE(gov_quality_check_run.created_by, EXCLUDED.created_by),"
                        + " task_code = COALESCE(gov_quality_check_run.task_code, EXCLUDED.task_code),"
                        + " asset_id = COALESCE(gov_quality_check_run.asset_id, EXCLUDED.asset_id),"
                        + " rule_ids = COALESCE(gov_quality_check_run.rule_ids, EXCLUDED.rule_ids)",
                runId,
                taskCode,
                assetId,
                ruleIdsJson,
                status,
                offset(startedAt),
                offset(finishedAt),
                actor);
    }

    void markRunning(
            UUID runId, String taskCode, UUID assetId, String ruleIdsJson, Instant startedAt) {
        jdbcTemplate.update(
                "INSERT INTO gov_quality_check_run (run_id, task_code, asset_id, rule_ids, status,"
                        + " rule_count, passed_count, failed_count, error_count, started_at, created_at)"
                        + " VALUES (?, ?, ?, ?, 'RUNNING', 0, 0, 0, 0, ?, CURRENT_TIMESTAMP)"
                        + " ON CONFLICT (run_id) DO UPDATE SET"
                        + " status = CASE WHEN gov_quality_check_run.status IN ('SUCCEEDED', 'FAILED', 'CANCELLED')"
                        + " THEN gov_quality_check_run.status ELSE 'RUNNING' END,"
                        + " task_code = COALESCE(gov_quality_check_run.task_code, EXCLUDED.task_code),"
                        + " asset_id = EXCLUDED.asset_id,"
                        + " rule_ids = EXCLUDED.rule_ids,"
                        + " started_at = COALESCE(gov_quality_check_run.started_at, EXCLUDED.started_at)",
                runId,
                taskCode,
                assetId,
                ruleIdsJson,
                offset(startedAt));
    }

    void finish(
            UUID runId,
            String taskCode,
            UUID assetId,
            String ruleIdsJson,
            String status,
            int ruleCount,
            int passedCount,
            int failedCount,
            int errorCount,
            String message,
            Instant startedAt,
            Instant finishedAt) {
        jdbcTemplate.update(
                "INSERT INTO gov_quality_check_run (run_id, task_code, asset_id, rule_ids, status,"
                        + " rule_count, passed_count, failed_count, error_count, message, started_at,"
                        + " finished_at, created_at, created_by)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, NULL)"
                        + " ON CONFLICT (run_id) DO UPDATE SET"
                        + " task_code = COALESCE(gov_quality_check_run.task_code, EXCLUDED.task_code),"
                        + " asset_id = EXCLUDED.asset_id,"
                        + " rule_ids = EXCLUDED.rule_ids,"
                        + " status = EXCLUDED.status,"
                        + " rule_count = EXCLUDED.rule_count,"
                        + " passed_count = EXCLUDED.passed_count,"
                        + " failed_count = EXCLUDED.failed_count,"
                        + " error_count = EXCLUDED.error_count,"
                        + " message = EXCLUDED.message,"
                        + " started_at = COALESCE(gov_quality_check_run.started_at, EXCLUDED.started_at),"
                        + " finished_at = EXCLUDED.finished_at",
                runId,
                taskCode,
                assetId,
                ruleIdsJson,
                status,
                ruleCount,
                passedCount,
                failedCount,
                errorCount,
                message,
                offset(startedAt),
                offset(finishedAt));
    }

    Optional<QualityCheckRunView> find(UUID runId) {
        return jdbcTemplate.query(
                        "SELECT " + RUN_COLUMNS + " FROM gov_quality_check_run WHERE run_id = ?",
                        RUN_MAPPER,
                        runId)
                .stream()
                .findFirst();
    }

    long count() {
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_quality_check_run", Long.class);
        return total == null ? 0L : total;
    }

    List<QualityCheckRunView> findPage(int size, long offset) {
        return jdbcTemplate.query(
                "SELECT " + RUN_COLUMNS + " FROM gov_quality_check_run"
                        + " ORDER BY created_at DESC, run_id DESC LIMIT ? OFFSET ?",
                RUN_MAPPER,
                size,
                offset);
    }

    /**
     * Startup recovery: batches left QUEUED/RUNNING by a previous process are
     * marked FAILED with an interruption message. Rows created at/after
     * {@code createdBefore} belong to the current process and are untouched.
     */
    int failInterrupted(Instant createdBefore, String message) {
        return jdbcTemplate.update(
                "UPDATE gov_quality_check_run SET status = 'FAILED', message = ?,"
                        + " finished_at = COALESCE(finished_at, CURRENT_TIMESTAMP)"
                        + " WHERE status IN ('QUEUED', 'RUNNING') AND created_at < ?",
                message,
                offset(createdBefore));
    }

    void insertResult(
            long ruleId,
            UUID runId,
            String status,
            boolean passed,
            String metricsJson,
            String message,
            Instant checkedAt) {
        jdbcTemplate.update(
                "INSERT INTO gov_quality_result (rule_id, run_id, status, passed, metrics, message,"
                        + " checked_at, created_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)",
                ruleId,
                runId,
                status,
                passed,
                metricsJson,
                message,
                offset(checkedAt));
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime offset(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
