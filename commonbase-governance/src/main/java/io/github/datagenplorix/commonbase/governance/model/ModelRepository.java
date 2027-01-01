package io.github.datagenplorix.commonbase.governance.model;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * JDBC access to the shared {@code gov_asset}/{@code gov_column} tables for
 * logical models and wide tables. Phase 4B intentionally does not create JPA
 * entities for these tables (Phase 4A owns their entity mapping) and also
 * cleans up classification assignments and validates quality-rule references
 * through plain SQL. Deletion is guarded against active wide-table builds in
 * {@code gov_wide_table_build}; the model row is locked for the delete
 * transaction so a concurrent build-row insert cannot slip in between the
 * guard query and the delete.
 */
@Repository
public class ModelRepository {

    private static final String MODEL_TYPES = "('LOGICAL_MODEL', 'WIDE_TABLE')";

    private static final RowMapper<ModelRow> MODEL_MAPPER = (rs, rowNum) -> new ModelRow(
            rs.getObject("id", UUID.class),
            rs.getString("asset_type"),
            rs.getString("code"),
            rs.getString("name"),
            rs.getString("description"),
            rs.getBoolean("enabled"),
            rs.getString("definition_sql"),
            nullableLong(rs, "target_source_id"),
            rs.getString("target_table_name"),
            nullableLong(rs, "execution_source_id"),
            rs.getString("target_schema_name"),
            rs.getObject("materialized_asset_id", UUID.class),
            instant(rs, "materialized_at"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    private static final RowMapper<ColumnRow> COLUMN_MAPPER = (rs, rowNum) -> new ColumnRow(
            rs.getObject("id", UUID.class),
            rs.getObject("asset_id", UUID.class),
            rs.getString("name"),
            rs.getString("data_type"),
            rs.getString("expression"),
            rs.getString("description"),
            rs.getInt("ordinal_position"),
            rs.getBoolean("active"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    private final JdbcTemplate jdbcTemplate;

    public ModelRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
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
            String targetTableName,
            Long executionSourceId,
            String targetSchemaName,
            UUID materializedAssetId,
            Instant materializedAt,
            Instant createdAt,
            Instant updatedAt) {
    }

    record ColumnRow(
            UUID id,
            UUID assetId,
            String name,
            String dataType,
            String expression,
            String description,
            int ordinalPosition,
            boolean active,
            Instant createdAt,
            Instant updatedAt) {
    }

    Optional<ModelRow> findModel(UUID id) {
        return jdbcTemplate.query(
                        "SELECT id, asset_type, code, name, description, enabled, definition_sql,"
                                + " target_source_id, target_table_name, execution_source_id,"
                                + " target_schema_name, materialized_asset_id, materialized_at,"
                                + " created_at, updated_at"
                                + " FROM gov_asset WHERE id = ? AND asset_type IN " + MODEL_TYPES,
                        MODEL_MAPPER,
                        id)
                .stream()
                .findFirst();
    }

    /**
     * Same row as {@link #findModel(UUID)} but locks it with {@code FOR
     * UPDATE} for the surrounding delete transaction. A concurrent wide-table
     * build inserts its {@code gov_wide_table_build} row with a foreign key to
     * this row, which needs a {@code FOR KEY SHARE} lock on it; the {@code FOR
     * UPDATE} lock therefore serializes the delete with build-row creation. If
     * the build row was committed first, the active-build guard sees it; if
     * the delete wins, the build-row insert fails its foreign key before any
     * target work starts.
     */
    Optional<ModelRow> findModelForUpdate(UUID id) {
        return jdbcTemplate.query(
                        "SELECT id, asset_type, code, name, description, enabled, definition_sql,"
                                + " target_source_id, target_table_name, execution_source_id,"
                                + " target_schema_name, materialized_asset_id, materialized_at,"
                                + " created_at, updated_at"
                                + " FROM gov_asset WHERE id = ? AND asset_type IN " + MODEL_TYPES
                                + " FOR UPDATE",
                        MODEL_MAPPER,
                        id)
                .stream()
                .findFirst();
    }

    /**
     * Returns the asset type already registered for a code, if any. The code
     * is unique across every asset type in {@code gov_asset}, so a model code
     * can collide with a physical asset synchronized by Phase 4A as well as
     * with another model/wide table.
     */
    Optional<String> findAssetTypeByCode(String code) {
        return jdbcTemplate.query(
                        "SELECT asset_type FROM gov_asset WHERE code = ?",
                        (rs, rowNum) -> rs.getString("asset_type"),
                        code)
                .stream()
                .findFirst();
    }

    long countModels(String keyword, ModelAssetType assetType, Boolean enabled) {
        List<Object> args = new ArrayList<>();
        String where = buildModelWhere(keyword, assetType, enabled, args);
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_asset" + where, Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    List<ModelRow> findModels(
            String keyword, ModelAssetType assetType, Boolean enabled, int size, long offset) {
        List<Object> args = new ArrayList<>();
        String where = buildModelWhere(keyword, assetType, enabled, args);
        args.add(size);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT id, asset_type, code, name, description, enabled, definition_sql,"
                        + " target_source_id, target_table_name, execution_source_id,"
                        + " target_schema_name, materialized_asset_id, materialized_at,"
                        + " created_at, updated_at"
                        + " FROM gov_asset" + where
                        + " ORDER BY created_at DESC, code ASC LIMIT ? OFFSET ?",
                MODEL_MAPPER,
                args.toArray());
    }

    private static String buildModelWhere(
            String keyword, ModelAssetType assetType, Boolean enabled, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE asset_type IN " + MODEL_TYPES);
        if (assetType != null) {
            where.append(" AND asset_type = ?");
            args.add(assetType.name());
        }
        if (enabled != null) {
            where.append(" AND enabled = ?");
            args.add(enabled);
        }
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + escapeLike(keyword.trim().toLowerCase(Locale.ROOT)) + "%";
            where.append(" AND (LOWER(code) LIKE ? ESCAPE '\\' OR LOWER(name) LIKE ? ESCAPE '\\')");
            args.add(like);
            args.add(like);
        }
        return where.toString();
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    void insertModel(
            UUID id,
            ModelAssetType assetType,
            String code,
            String name,
            String description,
            boolean enabled,
            String definitionSql,
            Long targetSourceId,
            String targetTableName,
            Long executionSourceId,
            String targetSchemaName,
            String actor) {
        jdbcTemplate.update(
                "INSERT INTO gov_asset (id, asset_type, code, name, description, source_id, schema_name,"
                        + " physical_name, definition_sql, target_source_id, target_table_name,"
                        + " execution_source_id, target_schema_name, source_comment,"
                        + " enabled, active, last_seen_at, version, created_by, created_at, updated_by, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, NULL, NULL, NULL, ?, ?, ?, ?, ?, NULL, ?, TRUE, NULL, 0, ?,"
                        + " CURRENT_TIMESTAMP, ?, CURRENT_TIMESTAMP)",
                id,
                assetType.name(),
                code,
                name,
                description,
                definitionSql,
                targetSourceId,
                targetTableName,
                executionSourceId,
                targetSchemaName,
                enabled,
                actor,
                actor);
    }

    void updateModel(
            UUID id,
            String name,
            String description,
            boolean enabled,
            String definitionSql,
            Long targetSourceId,
            String targetTableName,
            Long executionSourceId,
            String targetSchemaName,
            String actor) {
        jdbcTemplate.update(
                "UPDATE gov_asset SET name = ?, description = ?, enabled = ?, definition_sql = ?,"
                        + " target_source_id = ?, target_table_name = ?, execution_source_id = ?,"
                        + " target_schema_name = ?, updated_by = ?,"
                        + " updated_at = CURRENT_TIMESTAMP, version = version + 1"
                        + " WHERE id = ? AND asset_type IN " + MODEL_TYPES,
                name,
                description,
                enabled,
                definitionSql,
                targetSourceId,
                targetTableName,
                executionSourceId,
                targetSchemaName,
                actor,
                id);
    }

    void deleteModel(UUID id) {
        jdbcTemplate.update(
                "DELETE FROM gov_asset WHERE id = ? AND asset_type IN " + MODEL_TYPES, id);
    }

    List<ColumnRow> findFields(UUID assetId) {
        return jdbcTemplate.query(
                "SELECT id, asset_id, name, data_type, expression, description, ordinal_position, active,"
                        + " created_at, updated_at FROM gov_column WHERE asset_id = ?"
                        + " ORDER BY ordinal_position ASC, name ASC",
                COLUMN_MAPPER,
                assetId);
    }

    Optional<ColumnRow> findField(UUID assetId, UUID fieldId) {
        return jdbcTemplate.query(
                        "SELECT id, asset_id, name, data_type, expression, description, ordinal_position, active,"
                                + " created_at, updated_at FROM gov_column WHERE id = ? AND asset_id = ?",
                        COLUMN_MAPPER,
                        fieldId,
                        assetId)
                .stream()
                .findFirst();
    }

    /**
     * @return the asset type owning the column, or {@code null} when the
     *         column does not exist
     */
    String findColumnAssetType(UUID columnId) {
        return jdbcTemplate.query(
                        "SELECT a.asset_type FROM gov_column c JOIN gov_asset a ON a.id = c.asset_id"
                                + " WHERE c.id = ?",
                        (rs, rowNum) -> rs.getString("asset_type"),
                        columnId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    boolean fieldNameExists(UUID assetId, String name, UUID excludeFieldId) {
        Long count;
        if (excludeFieldId == null) {
            count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM gov_column WHERE asset_id = ? AND name = ?",
                    Long.class,
                    assetId,
                    name);
        } else {
            count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM gov_column WHERE asset_id = ? AND name = ? AND id <> ?",
                    Long.class,
                    assetId,
                    name,
                    excludeFieldId);
        }
        return count != null && count > 0;
    }

    int nextOrdinal(UUID assetId) {
        Integer next = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(ordinal_position), 0) + 1 FROM gov_column WHERE asset_id = ?",
                Integer.class,
                assetId);
        return next == null ? 1 : next;
    }

    void insertField(
            UUID id,
            UUID assetId,
            String name,
            int ordinalPosition,
            String dataType,
            String expression,
            String description) {
        jdbcTemplate.update(
                "INSERT INTO gov_column (id, asset_id, name, physical_name, ordinal_position, data_type,"
                        + " nullable, default_value, expression, source_comment, description, active,"
                        + " last_seen_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, NULL, ?, ?, NULL, NULL, ?, NULL, ?, TRUE, NULL,"
                        + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                id,
                assetId,
                name,
                ordinalPosition,
                dataType,
                expression,
                description);
    }

    void updateField(
            UUID id,
            UUID assetId,
            String name,
            int ordinalPosition,
            String dataType,
            String expression,
            String description) {
        jdbcTemplate.update(
                "UPDATE gov_column SET name = ?, ordinal_position = ?, data_type = ?, expression = ?,"
                        + " description = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ? AND asset_id = ?",
                name,
                ordinalPosition,
                dataType,
                expression,
                description,
                id,
                assetId);
    }

    void deleteField(UUID assetId, UUID fieldId) {
        jdbcTemplate.update(
                "DELETE FROM gov_column WHERE id = ? AND asset_id = ?", fieldId, assetId);
    }

    void deleteFieldsByAsset(UUID assetId) {
        jdbcTemplate.update("DELETE FROM gov_column WHERE asset_id = ?", assetId);
    }

    List<UUID> findSourceColumnIds(UUID targetColumnId) {
        return jdbcTemplate.queryForList(
                "SELECT source_id FROM gov_lineage_edge WHERE source_type = 'COLUMN'"
                        + " AND target_type = 'COLUMN' AND origin IN ('MODEL_MAPPING', 'WIDE_TABLE')"
                        + " AND target_id = ? ORDER BY id",
                UUID.class,
                targetColumnId);
    }

    boolean dataSourceExists(long id) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_data_source WHERE id = ?", Long.class, id);
        return count != null && count > 0;
    }

    boolean dataSourceEnabled(long id) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_data_source WHERE id = ? AND enabled = TRUE",
                Long.class,
                id);
        return count != null && count > 0;
    }

    boolean hasQualityRulesForAsset(UUID assetId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_quality_rule WHERE asset_id = ?"
                        + " OR column_id IN (SELECT id FROM gov_column WHERE asset_id = ?)",
                Long.class,
                assetId,
                assetId);
        return count != null && count > 0;
    }

    /**
     * @return whether the model/wide table has a wide-table build row that is
     *         still QUEUED or RUNNING; such a model must not be deleted because
     *         the cascading delete would remove the run record while the
     *         handler could still switch a target table into place.
     */
    boolean hasActiveWideTableBuild(UUID assetId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_wide_table_build WHERE asset_id = ?"
                        + " AND status IN ('QUEUED', 'RUNNING')",
                Long.class,
                assetId);
        return count != null && count > 0;
    }

    boolean hasQualityRulesForColumn(UUID columnId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_quality_rule WHERE column_id = ?", Long.class, columnId);
        return count != null && count > 0;
    }

    void deleteClassificationAssignmentsForAsset(UUID assetId) {
        jdbcTemplate.update(
                "DELETE FROM gov_classification_assignment"
                        + " WHERE (target_type = 'ASSET' AND target_id = ?)"
                        + " OR (target_type = 'COLUMN' AND target_id IN"
                        + " (SELECT id FROM gov_column WHERE asset_id = ?))",
                assetId,
                assetId);
    }

    void deleteClassificationAssignmentsForColumn(UUID columnId) {
        jdbcTemplate.update(
                "DELETE FROM gov_classification_assignment WHERE target_type = 'COLUMN' AND target_id = ?",
                columnId);
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
