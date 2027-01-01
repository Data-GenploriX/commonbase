package io.github.datagenplorix.commonbase.governance.quality;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * JDBC access to {@code gov_quality_rule}/{@code gov_quality_result}; the
 * target asset and column are validated against the shared
 * {@code gov_asset}/{@code gov_column} tables.
 */
@Repository
public class QualityRepository {

    private static final String RULE_COLUMNS = "id, asset_id, column_id, name, rule_type, params, severity,"
            + " enabled, description, created_at, updated_at";

    private static final RowMapper<RuleRow> RULE_MAPPER = (rs, rowNum) -> new RuleRow(
            rs.getLong("id"),
            rs.getObject("asset_id", UUID.class),
            rs.getObject("column_id", UUID.class),
            rs.getString("name"),
            rs.getString("rule_type"),
            rs.getString("params"),
            rs.getString("severity"),
            rs.getBoolean("enabled"),
            rs.getString("description"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    private static final RowMapper<ResultRow> RESULT_MAPPER = (rs, rowNum) -> new ResultRow(
            rs.getLong("id"),
            rs.getLong("rule_id"),
            rs.getObject("run_id", UUID.class),
            rs.getString("status"),
            rs.getBoolean("passed"),
            rs.getString("metrics"),
            rs.getString("message"),
            instant(rs, "checked_at"));

    private final JdbcTemplate jdbcTemplate;

    public QualityRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    record RuleRow(
            long id,
            UUID assetId,
            UUID columnId,
            String name,
            String ruleType,
            String params,
            String severity,
            boolean enabled,
            String description,
            Instant createdAt,
            Instant updatedAt) {
    }

    record ResultRow(
            long id,
            long ruleId,
            UUID runId,
            String status,
            boolean passed,
            String metrics,
            String message,
            Instant checkedAt) {
    }

    record AssetRow(
            UUID id,
            String assetType,
            boolean enabled,
            boolean active,
            Long sourceId,
            String schemaName,
            String physicalName) {
    }

    record ColumnRow(
            UUID id,
            UUID assetId,
            String name,
            String physicalName,
            boolean active) {
    }

    Optional<RuleRow> findRule(long id) {
        return jdbcTemplate.query(
                        "SELECT " + RULE_COLUMNS + " FROM gov_quality_rule WHERE id = ?",
                        RULE_MAPPER,
                        id)
                .stream()
                .findFirst();
    }

    List<RuleRow> findEnabledRulesByAsset(UUID assetId) {
        return jdbcTemplate.query(
                "SELECT " + RULE_COLUMNS + " FROM gov_quality_rule"
                        + " WHERE asset_id = ? AND enabled = TRUE ORDER BY id ASC",
                RULE_MAPPER,
                assetId);
    }

    Optional<AssetRow> findAsset(UUID assetId) {
        return jdbcTemplate.query(
                        "SELECT id, asset_type, enabled, active, source_id, schema_name, physical_name"
                                + " FROM gov_asset WHERE id = ?",
                        (rs, rowNum) -> new AssetRow(
                                rs.getObject("id", UUID.class),
                                rs.getString("asset_type"),
                                rs.getBoolean("enabled"),
                                rs.getBoolean("active"),
                                nullableLong(rs, "source_id"),
                                rs.getString("schema_name"),
                                rs.getString("physical_name")),
                        assetId)
                .stream()
                .findFirst();
    }

    Optional<ColumnRow> findColumn(UUID columnId) {
        return jdbcTemplate.query(
                        "SELECT id, asset_id, name, physical_name, active FROM gov_column WHERE id = ?",
                        (rs, rowNum) -> new ColumnRow(
                                rs.getObject("id", UUID.class),
                                rs.getObject("asset_id", UUID.class),
                                rs.getString("name"),
                                rs.getString("physical_name"),
                                rs.getBoolean("active")),
                        columnId)
                .stream()
                .findFirst();
    }

    long countRules(UUID assetId, UUID columnId, String ruleType, Boolean enabled) {
        List<Object> args = new ArrayList<>();
        String where = buildRuleWhere(assetId, columnId, ruleType, enabled, args);
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_quality_rule" + where, Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    List<RuleRow> findRules(
            UUID assetId,
            UUID columnId,
            String ruleType,
            Boolean enabled,
            int size,
            long offset) {
        List<Object> args = new ArrayList<>();
        String where = buildRuleWhere(assetId, columnId, ruleType, enabled, args);
        args.add(size);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + RULE_COLUMNS + " FROM gov_quality_rule" + where
                        + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                RULE_MAPPER,
                args.toArray());
    }

    private static String buildRuleWhere(
            UUID assetId, UUID columnId, String ruleType, Boolean enabled, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (assetId != null) {
            where.append(" AND asset_id = ?");
            args.add(assetId);
        }
        if (columnId != null) {
            where.append(" AND column_id = ?");
            args.add(columnId);
        }
        if (ruleType != null) {
            where.append(" AND rule_type = ?");
            args.add(ruleType);
        }
        if (enabled != null) {
            where.append(" AND enabled = ?");
            args.add(enabled);
        }
        return where.toString();
    }

    boolean assetExists(UUID assetId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_asset WHERE id = ?", Long.class, assetId);
        return count != null && count > 0;
    }

    Optional<UUID> findColumnAssetId(UUID columnId) {
        return jdbcTemplate.query(
                        "SELECT asset_id FROM gov_column WHERE id = ?",
                        (rs, rowNum) -> rs.getObject("asset_id", UUID.class),
                        columnId)
                .stream()
                .findFirst();
    }

    long insertRule(
            UUID assetId,
            UUID columnId,
            String name,
            String ruleType,
            String params,
            String severity,
            boolean enabled,
            String description,
            String actor) {
        Long id = jdbcTemplate.queryForObject(
                "INSERT INTO gov_quality_rule (asset_id, column_id, name, rule_type, params, severity,"
                        + " enabled, description, created_by, created_at, updated_by, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, ?, CURRENT_TIMESTAMP)"
                        + " RETURNING id",
                Long.class,
                assetId,
                columnId,
                name,
                ruleType,
                params,
                severity,
                enabled,
                description,
                actor,
                actor);
        if (id == null) {
            throw new IllegalStateException("quality rule insert did not return an id");
        }
        return id;
    }

    void updateRule(
            long id,
            UUID assetId,
            UUID columnId,
            String name,
            String ruleType,
            String params,
            String severity,
            boolean enabled,
            String description,
            String actor) {
        jdbcTemplate.update(
                "UPDATE gov_quality_rule SET asset_id = ?, column_id = ?, name = ?, rule_type = ?,"
                        + " params = ?, severity = ?, enabled = ?, description = ?, updated_by = ?,"
                        + " updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                assetId,
                columnId,
                name,
                ruleType,
                params,
                severity,
                enabled,
                description,
                actor,
                id);
    }

    void deleteRule(long id) {
        jdbcTemplate.update("DELETE FROM gov_quality_rule WHERE id = ?", id);
    }

    long countResults(Long ruleId, String status) {
        List<Object> args = new ArrayList<>();
        String where = buildResultWhere(ruleId, status, args);
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_quality_result" + where, Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    List<ResultRow> findResults(Long ruleId, String status, int size, long offset) {
        List<Object> args = new ArrayList<>();
        String where = buildResultWhere(ruleId, status, args);
        args.add(size);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT id, rule_id, run_id, status, passed, metrics, message, checked_at"
                        + " FROM gov_quality_result" + where
                        + " ORDER BY checked_at DESC, id DESC LIMIT ? OFFSET ?",
                RESULT_MAPPER,
                args.toArray());
    }

    private static String buildResultWhere(Long ruleId, String status, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (ruleId != null) {
            where.append(" AND rule_id = ?");
            args.add(ruleId);
        }
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        return where.toString();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
