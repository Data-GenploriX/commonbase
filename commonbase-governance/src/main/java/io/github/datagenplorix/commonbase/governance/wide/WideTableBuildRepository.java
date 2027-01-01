package io.github.datagenplorix.commonbase.governance.wide;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * JDBC access for wide-table materialization: the Phase 7
 * {@code gov_wide_table_build} run table plus the {@code gov_asset} columns
 * added by V7 ({@code execution_source_id}, {@code target_schema_name},
 * {@code materialized_asset_id}, {@code materialized_at}). The shared asset
 * table is owned by Phase 4A's JPA mapping; V7's new columns are read/written
 * here with plain SQL because the entity does not map them.
 */
@Repository
public class WideTableBuildRepository {

    private static final String MODEL_TYPES = "('LOGICAL_MODEL', 'WIDE_TABLE')";

    private static final RowMapper<WideTableBuildView> BUILD_MAPPER = (rs, rowNum) -> new WideTableBuildView(
            rs.getObject("run_id", UUID.class),
            rs.getObject("asset_id", UUID.class),
            rs.getString("task_code"),
            rs.getString("status"),
            nullableLong(rs, "target_source_id"),
            rs.getString("target_schema_name"),
            rs.getString("target_table_name"),
            rs.getLong("rows_written"),
            rs.getString("error_message"),
            instant(rs, "started_at"),
            instant(rs, "finished_at"),
            instant(rs, "created_at"),
            rs.getString("created_by"));

    private final JdbcTemplate jdbcTemplate;

    public WideTableBuildRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    record FieldRow(UUID id, String name, String description, boolean active) {
    }

    record ModelRow(
            UUID id,
            String assetType,
            String code,
            String name,
            String description,
            boolean enabled,
            String definitionSql,
            Long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            UUID materializedAssetId,
            Instant materializedAt,
            List<FieldRow> fields) {
    }

    /**
     * Minimal row projection used by startup recovery to reconcile the durable
     * switch state with the physical target table.
     */
    record RecoveryRow(
            UUID runId,
            UUID assetId,
            String taskCode,
            String status,
            String switchState,
            Instant switchedAt,
            Long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            Instant createdAt) {
    }

    Optional<ModelRow> findModelAsset(UUID assetId) {
        Optional<ModelHeader> header = jdbcTemplate.query(
                        "SELECT id, asset_type, code, name, description, enabled, definition_sql,"
                                + " target_source_id, target_schema_name, target_table_name,"
                                + " materialized_asset_id, materialized_at"
                                + " FROM gov_asset WHERE id = ? AND asset_type IN " + MODEL_TYPES,
                        (rs, rowNum) -> new ModelHeader(
                                rs.getObject("id", UUID.class),
                                rs.getString("asset_type"),
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("description"),
                                rs.getBoolean("enabled"),
                                rs.getString("definition_sql"),
                                nullableLong(rs, "target_source_id"),
                                rs.getString("target_schema_name"),
                                rs.getString("target_table_name"),
                                rs.getObject("materialized_asset_id", UUID.class),
                                instant(rs, "materialized_at")),
                        assetId)
                .stream()
                .findFirst();
        if (header.isEmpty()) {
            return Optional.empty();
        }
        ModelHeader row = header.get();
        List<FieldRow> fields = jdbcTemplate.query(
                "SELECT id, name, description, active FROM gov_column WHERE asset_id = ?"
                        + " ORDER BY ordinal_position ASC, name ASC",
                (rs, rowNum) -> new FieldRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getString("description"),
                        rs.getBoolean("active")),
                assetId);
        return Optional.of(new ModelRow(
                row.id(),
                row.assetType(),
                row.code(),
                row.name(),
                row.description(),
                row.enabled(),
                row.definitionSql(),
                row.targetSourceId(),
                row.targetSchemaName(),
                row.targetTableName(),
                row.materializedAssetId(),
                row.materializedAt(),
                fields));
    }

    /**
     * @return whether the given physical asset is a physical table/view that
     *         currently lives at the target natural key; used to prove that a
     *         pre-existing target table is owned by this wide table
     */
    boolean physicalAssetMatches(UUID physicalAssetId, long sourceId, String schemaName, String tableName) {
        return physicalAssetMatches(physicalAssetId, sourceId, schemaName, tableName, false);
    }

    /**
     * @param caseInsensitiveTableNames whether the target's MySQL table names
     *        are case-insensitive ({@code lower_case_table_names != 0}); target
     *        metadata may store the server-normalized table-name case
     */
    boolean physicalAssetMatches(
            UUID physicalAssetId,
            long sourceId,
            String schemaName,
            String tableName,
            boolean caseInsensitiveTableNames) {
        String relationClause = relationMatchClause(caseInsensitiveTableNames);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_asset WHERE id = ?"
                        + " AND asset_type IN ('PHYSICAL_TABLE', 'PHYSICAL_VIEW')"
                        + " AND source_id = ?" + relationClause,
                Long.class,
                physicalAssetId,
                sourceId,
                schemaName,
                tableName);
        return count != null && count > 0;
    }

    Optional<UUID> findPhysicalAssetId(long sourceId, String schemaName, String tableName) {
        return findPhysicalAssetId(sourceId, schemaName, tableName, false);
    }

    Optional<UUID> findPhysicalAssetId(
            long sourceId, String schemaName, String tableName, boolean caseInsensitiveTableNames) {
        String relationClause = relationMatchClause(caseInsensitiveTableNames);
        return jdbcTemplate.query(
                        "SELECT id FROM gov_asset WHERE source_id = ?" + relationClause
                                + " AND asset_type IN ('PHYSICAL_TABLE', 'PHYSICAL_VIEW')"
                                + " ORDER BY active DESC, id ASC LIMIT 1",
                        (rs, rowNum) -> rs.getObject("id", UUID.class),
                        sourceId,
                        schemaName,
                        tableName)
                .stream()
                .findFirst();
    }

    /**
     * @return whether this wide table has at least one SUCCEEDED build row for
     *         the given target. Used for target ownership: a target table
     *         switched into place by a successful build is still owned by the
     *         wide table even when the following metadata refresh failed and
     *         {@code materialized_asset_id} has not been written yet, so a
     *         retry must not be rejected as an unknown occupied table.
     */
    boolean hasSuccessfulBuildForTarget(
            UUID assetId, long targetSourceId, String targetSchemaName, String targetTableName) {
        return hasSuccessfulBuildForTarget(
                assetId, targetSourceId, targetSchemaName, targetTableName, false);
    }

    boolean hasSuccessfulBuildForTarget(
            UUID assetId,
            long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            boolean caseInsensitiveTableNames) {
        String relationClause = buildTargetMatchClause(caseInsensitiveTableNames);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_wide_table_build WHERE asset_id = ? AND status = 'SUCCEEDED'"
                        + " AND target_source_id = ?" + relationClause,
                Long.class,
                assetId,
                targetSourceId,
                targetSchemaName,
                targetTableName);
        return count != null && count > 0;
    }

    private static String relationMatchClause(boolean caseInsensitiveTableNames) {
        return caseInsensitiveTableNames
                ? " AND LOWER(schema_name) = LOWER(?) AND LOWER(physical_name) = LOWER(?)"
                : " AND schema_name = ? AND physical_name = ?";
    }

    /** Variant of {@link #relationMatchClause(boolean)} for the build table columns. */
    private static String buildTargetMatchClause(boolean caseInsensitiveTableNames) {
        return caseInsensitiveTableNames
                ? " AND LOWER(target_schema_name) = LOWER(?) AND LOWER(target_table_name) = LOWER(?)"
                : " AND target_schema_name = ? AND target_table_name = ?";
    }

    void updateMaterialized(UUID wideTableId, UUID physicalAssetId, Instant materializedAt, String actor) {
        jdbcTemplate.update(
                "UPDATE gov_asset SET materialized_asset_id = ?, materialized_at = ?,"
                        + " updated_by = ?, updated_at = CURRENT_TIMESTAMP"
                        + " WHERE id = ? AND asset_type = 'WIDE_TABLE'",
                physicalAssetId,
                timestamp(materializedAt),
                actor,
                wideTableId);
    }

    void insertQueued(
            UUID runId,
            UUID assetId,
            String taskCode,
            Long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            String createdBy) {
        jdbcTemplate.update(
                "INSERT INTO gov_wide_table_build (run_id, asset_id, task_code, status,"
                        + " target_source_id, target_schema_name, target_table_name, rows_written,"
                        + " created_by) VALUES (?, ?, ?, 'QUEUED', ?, ?, ?, 0, ?)"
                        + " ON CONFLICT (run_id) DO UPDATE SET created_by = EXCLUDED.created_by"
                        + " WHERE gov_wide_table_build.created_by LIKE 'scheduler:%'",
                runId,
                assetId,
                taskCode,
                targetSourceId,
                targetSchemaName,
                targetTableName,
                createdBy);
    }

    /**
     * Creates the run row when the handler was triggered without the REST
     * endpoint and transitions a QUEUED row to RUNNING. Terminal rows are never
     * regressed (a fast handler may finish before the REST request inserts its
     * QUEUED row; the insert is then ignored via ON CONFLICT DO NOTHING).
     */
    void ensureRunning(
            UUID runId,
            UUID assetId,
            String taskCode,
            Long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            String createdBy) {
        jdbcTemplate.update(
                "INSERT INTO gov_wide_table_build (run_id, asset_id, task_code, status,"
                        + " target_source_id, target_schema_name, target_table_name, rows_written,"
                        + " started_at, created_by)"
                        + " VALUES (?, ?, ?, 'RUNNING', ?, ?, ?, 0, CURRENT_TIMESTAMP, ?)"
                        + " ON CONFLICT (run_id) DO UPDATE SET status = 'RUNNING',"
                        + " started_at = COALESCE(gov_wide_table_build.started_at, CURRENT_TIMESTAMP),"
                        + " finished_at = NULL, error_message = NULL,"
                        // A new attempt starts before any switch; a stale switch
                        // state from an earlier attempt must not leak into it.
                        + " switch_state = NULL, switched_at = NULL",
                runId,
                assetId,
                taskCode,
                targetSourceId,
                targetSchemaName,
                targetTableName,
                createdBy);
    }

    /**
     * Finalizes the build row as SUCCEEDED. The service calls this immediately
     * after the target table switch (before the metadata refresh), so the
     * SUCCEEDED row doubles as the persisted switch/ownership marker that
     * target ownership checks recognize on retry.
     */
    void markSucceeded(UUID runId, long rowsWritten, Instant finishedAt) {
        jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET status = 'SUCCEEDED', rows_written = ?,"
                        + " error_message = NULL, finished_at = ?, switch_state = 'COMMITTED',"
                        + " switched_at = ? WHERE run_id = ?",
                rowsWritten,
                timestamp(finishedAt),
                timestamp(finishedAt),
                runId);
    }

    /**
     * Persists the durable switch intent immediately before the target switch
     * starts. Only a RUNNING build row may enter PENDING; if the row vanished
     * (for example a concurrent delete that bypassed the API guard) the caller
     * refuses to switch the target.
     *
     * @return number of updated rows (0 when the build row is no longer RUNNING)
     */
    int markSwitchPending(UUID runId) {
        return jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET switch_state = 'PENDING', switched_at = NULL"
                        + " WHERE run_id = ? AND status = 'RUNNING'",
                runId);
    }

    /**
     * Startup recovery: finalizes a build whose target switch is proven to
     * have happened (durable COMMITTED marker, or PENDING verified against the
     * physical target table). The build row becomes SUCCEEDED so ownership and
     * a later metadata reconciliation work; the warning tells the operator that
     * the post-switch association may still be pending.
     */
    int markRecoveredSucceeded(UUID runId, Instant finishedAt, String warning) {
        return jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET status = 'SUCCEEDED',"
                        + " rows_written = COALESCE(rows_written, 0), error_message = ?,"
                        + " finished_at = ?, switch_state = 'COMMITTED',"
                        + " switched_at = COALESCE(switched_at, ?)"
                        + " WHERE run_id = ? AND status IN ('QUEUED', 'RUNNING', 'FAILED', 'CANCELLED')",
                warning,
                timestamp(finishedAt),
                timestamp(finishedAt),
                runId);
    }

    /**
     * Startup recovery: records that a pending switch was not applied or was
     * not adopted. The target table is never touched; ABORTED stops the row
     * from being inspected again on every startup.
     */
    int markSwitchAborted(UUID runId, String message, Instant finishedAt) {
        return jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET status = 'FAILED', switch_state = 'ABORTED',"
                        + " error_message = ?, finished_at = ?"
                        + " WHERE run_id = ? AND status <> 'SUCCEEDED'",
                message,
                timestamp(finishedAt),
                runId);
    }

    /**
     * Build rows that startup recovery must inspect: stale QUEUED/RUNNING
     * rows and any PENDING switch row created before the cutoff (including an
     * in-process "switch uncertain" failure that was never finalized).
     */
    List<RecoveryRow> findRecoveryRows(Instant createdBefore) {
        return jdbcTemplate.query(
                "SELECT run_id, asset_id, task_code, status, switch_state, switched_at,"
                        + " target_source_id, target_schema_name, target_table_name, created_at"
                        + " FROM gov_wide_table_build WHERE created_at < ?"
                        + " AND (status IN ('QUEUED', 'RUNNING') OR switch_state = 'PENDING')"
                        + " ORDER BY created_at ASC, run_id ASC",
                (rs, rowNum) -> new RecoveryRow(
                        rs.getObject("run_id", UUID.class),
                        rs.getObject("asset_id", UUID.class),
                        rs.getString("task_code"),
                        rs.getString("status"),
                        rs.getString("switch_state"),
                        instant(rs, "switched_at"),
                        nullableLong(rs, "target_source_id"),
                        rs.getString("target_schema_name"),
                        rs.getString("target_table_name"),
                        instant(rs, "created_at")),
                timestamp(createdBefore));
    }

    /**
     * FAILED rows of one wide table whose switch outcome was uncertain (M9).
     * A later trigger of the same wide table reconciles them before the
     * ownership check so an in-process "switch uncertain" failure does not
     * leave the target unclaimable until the next restart. RUNNING rows are
     * deliberately excluded so a concurrent live build is never inspected.
     */
    List<RecoveryRow> findFailedPendingSwitchRows(UUID assetId) {
        return jdbcTemplate.query(
                "SELECT run_id, asset_id, task_code, status, switch_state, switched_at,"
                        + " target_source_id, target_schema_name, target_table_name, created_at"
                        + " FROM gov_wide_table_build WHERE asset_id = ? AND status = 'FAILED'"
                        + " AND switch_state = 'PENDING' ORDER BY created_at ASC, run_id ASC",
                (rs, rowNum) -> new RecoveryRow(
                        rs.getObject("run_id", UUID.class),
                        rs.getObject("asset_id", UUID.class),
                        rs.getString("task_code"),
                        rs.getString("status"),
                        rs.getString("switch_state"),
                        instant(rs, "switched_at"),
                        nullableLong(rs, "target_source_id"),
                        rs.getString("target_schema_name"),
                        rs.getString("target_table_name"),
                        instant(rs, "created_at")),
                assetId);
    }

    /**
     * Wide tables whose current target already has a SUCCEEDED build (the
     * ownership marker) but whose {@code materialized_asset_id} was never
     * written (post-switch metadata refresh failed or the process died before
     * the association). Startup reconciliation retries the association without
     * rebuilding the target table.
     */
    List<UUID> findWideTablesMissingMaterializedAssociation() {
        return jdbcTemplate.queryForList(
                "SELECT a.id FROM gov_asset a"
                        + " WHERE a.asset_type = 'WIDE_TABLE' AND a.materialized_asset_id IS NULL"
                        + " AND a.target_source_id IS NOT NULL"
                        + " AND a.target_schema_name IS NOT NULL AND a.target_table_name IS NOT NULL"
                        + " AND EXISTS (SELECT 1 FROM gov_wide_table_build b"
                        + "   WHERE b.asset_id = a.id AND b.status = 'SUCCEEDED'"
                        + "   AND b.target_source_id = a.target_source_id"
                        + "   AND b.target_schema_name = a.target_schema_name"
                        + "   AND b.target_table_name = a.target_table_name)"
                        + " ORDER BY a.id",
                UUID.class);
    }

    /**
     * Clears the retry warning after startup metadata reconciliation associated
     * the materialized physical asset. Only SUCCEEDED rows for the target are
     * touched; historical failure rows keep their diagnostics.
     */
    int clearMetadataWarning(
            UUID assetId,
            long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            boolean caseInsensitiveTableNames) {
        String relationClause = buildTargetMatchClause(caseInsensitiveTableNames);
        return jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET error_message = NULL"
                        + " WHERE asset_id = ? AND status = 'SUCCEEDED' AND target_source_id = ?"
                        + relationClause + " AND error_message IS NOT NULL",
                assetId,
                targetSourceId,
                targetSchemaName,
                targetTableName);
    }

    /**
     * Records a retry warning on an already-SUCCEEDED build row (the data
     * switch succeeded but the following metadata refresh / materialized
     * association failed). The row stays SUCCEEDED so target ownership and
     * retries remain valid.
     */
    void updateMetadataWarning(UUID runId, String warning) {
        jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET error_message = ?"
                        + " WHERE run_id = ? AND status = 'SUCCEEDED'",
                warning,
                runId);
    }

    /**
     * Marks a build row as having a missing audit event (completion, switch or
     * failure audit could not be persisted). The data status is left untouched;
     * an existing metadata/lineage warning is preserved and the marker is
     * appended, so the gap is observable in build history and eligible for
     * reconciliation.
     */
    void markAuditPending(UUID runId, String pendingMessage) {
        jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET error_message = CASE"
                        + " WHEN error_message IS NULL OR error_message = '' THEN ?"
                        + " ELSE LEFT(error_message || ' | ' || ?, 4000) END"
                        + " WHERE run_id = ?",
                pendingMessage,
                pendingMessage,
                runId);
    }

    /**
     * Startup recovery: RUNNING builds left behind by a previous process are
     * marked FAILED. Only rows started before the current process (cutoff) are
     * touched; a handler that started after startup (for example a redelivered
     * QUEUED run) has a newer {@code started_at} and is not harmed.
     */
    int failStaleRunningBuilds(Instant createdBefore, Instant finishedAt, String message) {
        return jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET status = 'FAILED', error_message = ?, finished_at = ?"
                        + " WHERE status = 'RUNNING' AND created_at < ?"
                        + " AND (started_at IS NULL OR started_at < ?)",
                message,
                timestamp(finishedAt),
                timestamp(createdBefore),
                timestamp(createdBefore));
    }

    /**
     * Startup recovery: QUEUED builds created before the current process are
     * marked CANCELLED. If the scheduler later redelivers one of them and the
     * handler starts, {@link #ensureRunning} transitions the row back to
     * RUNNING for the new attempt.
     */
    int cancelStaleQueuedBuilds(Instant createdBefore, Instant finishedAt, String message) {
        return jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET status = 'CANCELLED', error_message = ?, finished_at = ?"
                        + " WHERE status = 'QUEUED' AND created_at < ?",
                message,
                timestamp(finishedAt),
                timestamp(createdBefore));
    }

    void markFailed(UUID runId, String status, String errorMessage, Instant finishedAt) {
        jdbcTemplate.update(
                "UPDATE gov_wide_table_build SET status = ?, error_message = ?, finished_at = ?"
                        + " WHERE run_id = ? AND status IN ('QUEUED', 'RUNNING')",
                status,
                errorMessage,
                timestamp(finishedAt),
                runId);
    }

    Optional<WideTableBuildView> findByRunId(UUID runId) {
        return jdbcTemplate.query(
                        "SELECT run_id, asset_id, task_code, status, target_source_id,"
                                + " target_schema_name, target_table_name, rows_written, error_message,"
                                + " started_at, finished_at, created_at, created_by"
                                + " FROM gov_wide_table_build WHERE run_id = ?",
                        BUILD_MAPPER,
                        runId)
                .stream()
                .findFirst();
    }

    List<WideTableBuildView> findByAsset(UUID assetId, int size, long offset) {
        return jdbcTemplate.query(
                "SELECT run_id, asset_id, task_code, status, target_source_id,"
                        + " target_schema_name, target_table_name, rows_written, error_message,"
                        + " started_at, finished_at, created_at, created_by"
                        + " FROM gov_wide_table_build WHERE asset_id = ?"
                        + " ORDER BY created_at DESC, run_id DESC LIMIT ? OFFSET ?",
                BUILD_MAPPER,
                assetId,
                size,
                offset);
    }

    long countByAsset(UUID assetId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_wide_table_build WHERE asset_id = ?", Long.class, assetId);
        return count == null ? 0L : count;
    }

    private record ModelHeader(
            UUID id,
            String assetType,
            String code,
            String name,
            String description,
            boolean enabled,
            String definitionSql,
            Long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            UUID materializedAssetId,
            Instant materializedAt) {
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }
}
