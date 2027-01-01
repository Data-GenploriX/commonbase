package io.github.datagenplorix.commonbase.governance.lineage;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * JDBC access to {@code gov_lineage_edge} plus read-only lookups of the shared
 * {@code gov_asset}/{@code gov_column} tables. Phase 4B never maps
 * {@code gov_asset}/{@code gov_column} with JPA (owned by Phase 4A).
 */
@Repository
public class LineageRepository {

    private static final RowMapper<EdgeRow> EDGE_MAPPER = (rs, rowNum) -> new EdgeRow(
            rs.getLong("id"),
            rs.getString("source_type"),
            rs.getObject("source_id", UUID.class),
            rs.getString("target_type"),
            rs.getObject("target_id", UUID.class),
            rs.getString("origin"),
            rs.getString("description"),
            instant(rs, "created_at"));

    private final JdbcTemplate jdbcTemplate;

    public LineageRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    record AssetRef(UUID id, String assetType, String code, String name) {
    }

    record ColumnRef(UUID id, String name, UUID assetId, String assetCode, String assetName) {
    }

    record EdgeRow(
            long id,
            String sourceType,
            UUID sourceId,
            String targetType,
            UUID targetId,
            String origin,
            String description,
            Instant createdAt) {
    }

    Optional<AssetRef> findAsset(UUID id) {
        return jdbcTemplate.query(
                        "SELECT id, asset_type, code, name FROM gov_asset WHERE id = ?",
                        (rs, rowNum) -> new AssetRef(
                                rs.getObject("id", UUID.class),
                                rs.getString("asset_type"),
                                rs.getString("code"),
                                rs.getString("name")),
                        id)
                .stream()
                .findFirst();
    }

    Optional<ColumnRef> findColumn(UUID id) {
        String sql = """
                SELECT c.id, c.name, c.asset_id, a.code AS asset_code, a.name AS asset_name
                FROM gov_column c
                JOIN gov_asset a ON a.id = c.asset_id
                WHERE c.id = ?
                """;
        return jdbcTemplate.query(
                        sql,
                        (rs, rowNum) -> new ColumnRef(
                                rs.getObject("id", UUID.class),
                                rs.getString("name"),
                                rs.getObject("asset_id", UUID.class),
                                rs.getString("asset_code"),
                                rs.getString("asset_name")),
                        id)
                .stream()
                .findFirst();
    }

    Optional<EdgeRow> findEdge(long id) {
        return jdbcTemplate.query(
                        "SELECT id, source_type, source_id, target_type, target_id, origin, description, created_at"
                                + " FROM gov_lineage_edge WHERE id = ?",
                        EDGE_MAPPER,
                        id)
                .stream()
                .findFirst();
    }

    boolean manualEdgeExists(
            String sourceType, UUID sourceId, String targetType, UUID targetId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_lineage_edge"
                        + " WHERE source_type = ? AND source_id = ? AND target_type = ? AND target_id = ?"
                        + " AND origin = 'MANUAL'",
                Long.class,
                sourceType,
                sourceId,
                targetType,
                targetId);
        return count != null && count > 0;
    }

    long insertManualEdge(
            String sourceType,
            UUID sourceId,
            String targetType,
            UUID targetId,
            String description,
            String actor) {
        Long id = jdbcTemplate.queryForObject(
                "INSERT INTO gov_lineage_edge"
                        + " (source_type, source_id, target_type, target_id, origin, description, created_by, created_at)"
                        + " VALUES (?, ?, ?, ?, 'MANUAL', ?, ?, CURRENT_TIMESTAMP) RETURNING id",
                Long.class,
                sourceType,
                sourceId,
                targetType,
                targetId,
                description,
                actor);
        if (id == null) {
            throw new IllegalStateException("lineage edge insert did not return an id");
        }
        return id;
    }

    void deleteEdge(long id) {
        jdbcTemplate.update("DELETE FROM gov_lineage_edge WHERE id = ?", id);
    }

    /**
     * Edges that make up the asset-level graph: every manually managed
     * ASSET-to-ASSET edge plus ASSET-to-ASSET edges derived from column-level
     * MODEL_MAPPING/WIDE_TABLE edges (edges within the same asset are skipped).
     */
    List<EdgeRow> listAssetGraphEdges() {
        String sql = """
                SELECT id, 'ASSET' AS source_type, source_id, 'ASSET' AS target_type, target_id, origin,
                       description, created_at
                FROM gov_lineage_edge
                WHERE source_type = 'ASSET' AND target_type = 'ASSET'
                UNION ALL
                SELECT e.id, 'ASSET' AS source_type, sc.asset_id AS source_id, 'ASSET' AS target_type,
                       tc.asset_id AS target_id, e.origin, e.description, e.created_at
                FROM gov_lineage_edge e
                JOIN gov_column sc ON sc.id = e.source_id
                JOIN gov_column tc ON tc.id = e.target_id
                WHERE e.source_type = 'COLUMN' AND e.target_type = 'COLUMN'
                  AND e.origin IN ('MODEL_MAPPING', 'WIDE_TABLE')
                  AND sc.asset_id <> tc.asset_id
                ORDER BY id, origin
                """;
        List<EdgeRow> rows = jdbcTemplate.query(sql, EDGE_MAPPER);
        // Several column edges may map to the same asset pair. Keep one
        // asset-level edge per (source, target, origin), using the smallest id
        // as the representative column edge id.
        Map<String, EdgeRow> unique = new LinkedHashMap<>();
        for (EdgeRow row : rows) {
            String key = row.sourceId() + "->" + row.targetId() + ":" + row.origin();
            unique.putIfAbsent(key, row);
        }
        return new ArrayList<>(unique.values());
    }

    List<EdgeRow> listColumnEdges() {
        String sql = """
                SELECT id, source_type, source_id, target_type, target_id, origin, description, created_at
                FROM gov_lineage_edge
                WHERE source_type = 'COLUMN' AND target_type = 'COLUMN'
                ORDER BY id
                """;
        return jdbcTemplate.query(sql, EDGE_MAPPER);
    }

    Map<UUID, AssetRef> findAssets(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = "SELECT id, asset_type, code, name FROM gov_asset WHERE id IN (" + placeholders + ")";
        Map<UUID, AssetRef> result = new LinkedHashMap<>();
        jdbcTemplate.query(sql, rs -> {
            AssetRef ref = new AssetRef(
                    rs.getObject("id", UUID.class),
                    rs.getString("asset_type"),
                    rs.getString("code"),
                    rs.getString("name"));
            result.put(ref.id(), ref);
        }, ids.toArray());
        return result;
    }

    Map<UUID, ColumnRef> findColumns(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = "SELECT c.id, c.name, c.asset_id, a.code AS asset_code, a.name AS asset_name"
                + " FROM gov_column c JOIN gov_asset a ON a.id = c.asset_id WHERE c.id IN (" + placeholders + ")";
        Map<UUID, ColumnRef> result = new LinkedHashMap<>();
        jdbcTemplate.query(sql, rs -> {
            ColumnRef ref = new ColumnRef(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getObject("asset_id", UUID.class),
                    rs.getString("asset_code"),
                    rs.getString("asset_name"));
            result.put(ref.id(), ref);
        }, ids.toArray());
        return result;
    }

    /**
     * Replaces the generated COLUMN-to-COLUMN edges of one model field. Manual
     * edges and edges owned by other origins are left untouched.
     */
    public void replaceGeneratedColumnEdges(
            UUID targetColumnId, LineageOrigin origin, Collection<UUID> sourceColumnIds, String actor) {
        jdbcTemplate.update(
                "DELETE FROM gov_lineage_edge WHERE source_type = 'COLUMN' AND target_type = 'COLUMN'"
                        + " AND target_id = ? AND origin = ?",
                targetColumnId,
                origin.name());
        for (UUID sourceColumnId : sourceColumnIds) {
            jdbcTemplate.update(
                    "INSERT INTO gov_lineage_edge"
                            + " (source_type, source_id, target_type, target_id, origin, description, created_by, created_at)"
                            + " VALUES ('COLUMN', ?, 'COLUMN', ?, ?, NULL, ?, CURRENT_TIMESTAMP)",
                    sourceColumnId,
                    targetColumnId,
                    origin.name(),
                    actor);
        }
    }

    /**
     * Deletes every lineage edge attached to an asset or any of its fields.
     * Must run before the asset's columns are deleted.
     */
    public void deleteEdgesTouchingAsset(UUID assetId) {
        jdbcTemplate.update(
                "DELETE FROM gov_lineage_edge"
                        + " WHERE (source_type = 'ASSET' AND source_id = ?)"
                        + " OR (target_type = 'ASSET' AND target_id = ?)"
                        + " OR (source_type = 'COLUMN' AND source_id IN (SELECT id FROM gov_column WHERE asset_id = ?))"
                        + " OR (target_type = 'COLUMN' AND target_id IN (SELECT id FROM gov_column WHERE asset_id = ?))",
                assetId,
                assetId,
                assetId,
                assetId);
    }

    public void deleteEdgesTouchingColumn(UUID columnId) {
        jdbcTemplate.update(
                "DELETE FROM gov_lineage_edge"
                        + " WHERE (source_type = 'COLUMN' AND source_id = ?)"
                        + " OR (target_type = 'COLUMN' AND target_id = ?)",
                columnId,
                columnId);
    }

    /** Active columns of an asset used to link wide-table fields to the materialized target columns. */
    record AssetColumnRow(UUID id, String name, String physicalName) {
    }

    List<AssetColumnRow> findActiveAssetColumns(UUID assetId) {
        return jdbcTemplate.query(
                "SELECT id, name, physical_name FROM gov_column WHERE asset_id = ? AND active = TRUE"
                        + " ORDER BY ordinal_position ASC, id ASC",
                (rs, rowNum) -> new AssetColumnRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getString("physical_name")),
                assetId);
    }

    /**
     * Removes the generated edges written when a wide table was materialized
     * (wide-table field column → materialized physical target column). Incoming
     * declared source edges (physical column → wide-table field, also origin
     * WIDE_TABLE) are intentionally left untouched.
     */
    void deleteWideTableMaterializedEdges(UUID wideTableId) {
        jdbcTemplate.update(
                "DELETE FROM gov_lineage_edge WHERE source_type = 'COLUMN' AND target_type = 'COLUMN'"
                        + " AND origin = 'WIDE_TABLE' AND source_id IN"
                        + " (SELECT id FROM gov_column WHERE asset_id = ?)",
                wideTableId);
    }

    void insertWideTableMaterializedEdge(
            UUID wideTableColumnId, UUID physicalColumnId, String actor) {
        jdbcTemplate.update(
                "INSERT INTO gov_lineage_edge"
                        + " (source_type, source_id, target_type, target_id, origin, description,"
                        + " created_by, created_at)"
                        + " VALUES ('COLUMN', ?, 'COLUMN', ?, 'WIDE_TABLE',"
                        + " 'wide table materialized target column', ?, CURRENT_TIMESTAMP)",
                wideTableColumnId,
                physicalColumnId,
                actor);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
