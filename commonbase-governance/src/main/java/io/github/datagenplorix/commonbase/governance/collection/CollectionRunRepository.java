package io.github.datagenplorix.commonbase.governance.collection;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * JDBC access to {@code gov_collection_run}. The run id is the scheduler run
 * UUID, so the trigger endpoint and the task handler upsert the same row:
 * trigger inserts QUEUED, the handler marks RUNNING and finishes with
 * SUCCEEDED/FAILED/CANCELLED. Later writes never overwrite a terminal status
 * with an older one.
 */
@Repository
public class CollectionRunRepository {

    private static final String RUN_COLUMNS = "run_id, collection_id, task_code, status, rows_read,"
            + " rows_written, error_message, started_at, finished_at, created_at, created_by";

    private static final RowMapper<CollectionRunView> RUN_MAPPER = (rs, rowNum) -> new CollectionRunView(
            uuid(rs, "run_id"),
            uuid(rs, "collection_id"),
            rs.getString("task_code"),
            rs.getString("status"),
            rs.getLong("rows_read"),
            rs.getLong("rows_written"),
            rs.getString("error_message"),
            instant(rs, "started_at"),
            instant(rs, "finished_at"),
            instant(rs, "created_at"),
            rs.getString("created_by"));

    private final JdbcTemplate jdbcTemplate;

    public CollectionRunRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Inserts the QUEUED run row created by the trigger endpoint, or fills in
     * the trigger actor when the handler already wrote the row. Status, counts
     * and timestamps written by the handler are never overwritten here.
     */
    void ensureQueued(
            UUID runId,
            UUID collectionId,
            String taskCode,
            String status,
            Instant startedAt,
            Instant finishedAt,
            String actor) {
        jdbcTemplate.update(
                "INSERT INTO gov_collection_run (run_id, collection_id, task_code, status,"
                        + " rows_read, rows_written, started_at, finished_at, created_at, created_by)"
                        + " VALUES (?, ?, ?, ?, 0, 0, ?, ?, CURRENT_TIMESTAMP, ?)"
                        + " ON CONFLICT (run_id) DO UPDATE SET"
                        + " created_by = COALESCE(gov_collection_run.created_by, EXCLUDED.created_by),"
                        + " task_code = COALESCE(gov_collection_run.task_code, EXCLUDED.task_code),"
                        + " collection_id = EXCLUDED.collection_id",
                runId,
                collectionId,
                taskCode,
                status,
                offset(startedAt),
                offset(finishedAt),
                actor);
    }

    /**
     * Marks the run as RUNNING before any data is read. An existing terminal
     * status is kept (a handler never downgrades a finished row).
     */
    void markRunning(UUID runId, UUID collectionId, String taskCode, Instant startedAt) {
        jdbcTemplate.update(
                "INSERT INTO gov_collection_run (run_id, collection_id, task_code, status,"
                        + " rows_read, rows_written, started_at, created_at)"
                        + " VALUES (?, ?, ?, 'RUNNING', 0, 0, ?, CURRENT_TIMESTAMP)"
                        + " ON CONFLICT (run_id) DO UPDATE SET"
                        + " status = CASE WHEN gov_collection_run.status IN ('SUCCEEDED', 'FAILED', 'CANCELLED')"
                        + " THEN gov_collection_run.status ELSE 'RUNNING' END,"
                        + " collection_id = EXCLUDED.collection_id,"
                        + " task_code = COALESCE(gov_collection_run.task_code, EXCLUDED.task_code),"
                        + " started_at = COALESCE(gov_collection_run.started_at, EXCLUDED.started_at)",
                runId,
                collectionId,
                taskCode,
                offset(startedAt));
    }

    void updateProgress(UUID runId, long rowsRead, long rowsWritten) {
        jdbcTemplate.update(
                "UPDATE gov_collection_run SET rows_read = ?, rows_written = ? WHERE run_id = ?",
                rowsRead,
                rowsWritten,
                runId);
    }

    void finish(
            UUID runId,
            UUID collectionId,
            String taskCode,
            String status,
            long rowsRead,
            long rowsWritten,
            String errorMessage,
            Instant startedAt,
            Instant finishedAt) {
        jdbcTemplate.update(
                "INSERT INTO gov_collection_run (run_id, collection_id, task_code, status,"
                        + " rows_read, rows_written, error_message, started_at, finished_at,"
                        + " created_at, created_by)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, NULL)"
                        + " ON CONFLICT (run_id) DO UPDATE SET"
                        + " status = EXCLUDED.status,"
                        + " rows_read = EXCLUDED.rows_read,"
                        + " rows_written = EXCLUDED.rows_written,"
                        + " error_message = EXCLUDED.error_message,"
                        + " collection_id = EXCLUDED.collection_id,"
                        + " task_code = COALESCE(gov_collection_run.task_code, EXCLUDED.task_code),"
                        + " started_at = COALESCE(gov_collection_run.started_at, EXCLUDED.started_at),"
                        + " finished_at = EXCLUDED.finished_at",
                runId,
                collectionId,
                taskCode,
                status,
                rowsRead,
                rowsWritten,
                errorMessage,
                offset(startedAt),
                offset(finishedAt));
    }

    Optional<CollectionRunView> find(UUID runId) {
        return jdbcTemplate.query(
                        "SELECT " + RUN_COLUMNS + " FROM gov_collection_run WHERE run_id = ?",
                        RUN_MAPPER,
                        runId)
                .stream()
                .findFirst();
    }

    long countByCollection(UUID collectionId) {
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_collection_run WHERE collection_id = ?",
                Long.class,
                collectionId);
        return total == null ? 0L : total;
    }

    List<CollectionRunView> findPageByCollection(UUID collectionId, int size, long offset) {
        return jdbcTemplate.query(
                "SELECT " + RUN_COLUMNS + " FROM gov_collection_run WHERE collection_id = ?"
                        + " ORDER BY created_at DESC, run_id DESC LIMIT ? OFFSET ?",
                RUN_MAPPER,
                collectionId,
                size,
                offset);
    }

    boolean hasActiveRun(UUID collectionId) {
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_collection_run"
                        + " WHERE collection_id = ? AND status IN ('QUEUED', 'RUNNING')",
                Long.class,
                collectionId);
        return total != null && total > 0;
    }

    /**
     * Startup recovery: run rows left QUEUED/RUNNING by a previous process
     * cannot continue, so they are marked FAILED with an interruption message.
     * Only rows created before {@code createdBefore} are touched, so runs
     * created by the current process are never mis-marked.
     */
    int failInterrupted(Instant createdBefore, String message) {
        return jdbcTemplate.update(
                "UPDATE gov_collection_run SET status = 'FAILED', error_message = ?,"
                        + " finished_at = COALESCE(finished_at, CURRENT_TIMESTAMP)"
                        + " WHERE status IN ('QUEUED', 'RUNNING') AND created_at < ?",
                message,
                offset(createdBefore));
    }

    /** Run rows that startup recovery is about to fail; used to write per-run audit events. */
    record InterruptedRun(UUID runId, UUID collectionId, String taskCode) {
    }

    List<InterruptedRun> findInterrupted(Instant createdBefore) {
        return jdbcTemplate.query(
                "SELECT run_id, collection_id, task_code FROM gov_collection_run"
                        + " WHERE status IN ('QUEUED', 'RUNNING') AND created_at < ?"
                        + " ORDER BY created_at ASC, run_id ASC",
                (rs, rowNum) -> new InterruptedRun(
                        rs.getObject("run_id", UUID.class),
                        rs.getObject("collection_id", UUID.class),
                        rs.getString("task_code")),
                offset(createdBefore));
    }

    int failInterrupted(UUID runId, String message) {
        return jdbcTemplate.update(
                "UPDATE gov_collection_run SET status = 'FAILED', error_message = ?,"
                        + " finished_at = COALESCE(finished_at, CURRENT_TIMESTAMP)"
                        + " WHERE run_id = ? AND status IN ('QUEUED', 'RUNNING')",
                message,
                runId);
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime offset(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, java.time.ZoneOffset.UTC);
    }
}
