package io.github.datagenplorix.commonbase.governance.collection;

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
 * JDBC access to {@code gov_collection} plus the read-only catalog rows the
 * collection validation and copy job need ({@code gov_asset}, {@code gov_column},
 * {@code gov_data_source}). Run records live in {@link CollectionRunRepository}.
 */
@Repository
public class CollectionRepository {

    private static final String COLLECTION_SELECT = "SELECT c.id, c.code, c.name, c.description,"
            + " c.source_asset_id, a.name AS source_asset_name, c.target_source_id,"
            + " s.name AS target_source_name, c.target_schema_name, c.target_table_name,"
            + " c.write_mode, c.create_target, c.enabled, c.created_by, c.updated_by,"
            + " c.created_at, c.updated_at"
            + " FROM gov_collection c"
            + " LEFT JOIN gov_asset a ON a.id = c.source_asset_id"
            + " LEFT JOIN gov_data_source s ON s.id = c.target_source_id";

    private static final RowMapper<CollectionRow> COLLECTION_MAPPER = (rs, rowNum) -> new CollectionRow(
            uuid(rs, "id"),
            rs.getString("code"),
            rs.getString("name"),
            rs.getString("description"),
            uuid(rs, "source_asset_id"),
            rs.getString("source_asset_name"),
            nullableLong(rs, "target_source_id"),
            rs.getString("target_source_name"),
            rs.getString("target_schema_name"),
            rs.getString("target_table_name"),
            rs.getString("write_mode"),
            rs.getBoolean("create_target"),
            rs.getBoolean("enabled"),
            rs.getString("created_by"),
            rs.getString("updated_by"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    private static final RowMapper<AssetRef> ASSET_MAPPER = (rs, rowNum) -> new AssetRef(
            uuid(rs, "id"),
            rs.getString("asset_type"),
            rs.getString("code"),
            rs.getString("name"),
            rs.getBoolean("enabled"),
            rs.getBoolean("active"),
            nullableLong(rs, "source_id"),
            rs.getString("schema_name"),
            rs.getString("physical_name"));

    private static final RowMapper<ColumnRow> COLUMN_MAPPER = (rs, rowNum) -> new ColumnRow(
            uuid(rs, "id"),
            rs.getString("name"),
            rs.getString("physical_name"),
            rs.getInt("ordinal_position"),
            rs.getString("data_type"),
            nullableBoolean(rs, "nullable"),
            rs.getString("source_comment"),
            rs.getString("description"),
            rs.getBoolean("active"));

    private static final RowMapper<DataSourceRef> SOURCE_MAPPER = (rs, rowNum) -> new DataSourceRef(
            rs.getLong("id"),
            rs.getString("code"),
            rs.getString("name"),
            rs.getString("source_type"),
            rs.getBoolean("enabled"),
            rs.getString("jdbc_url"));

    private final JdbcTemplate jdbcTemplate;

    public CollectionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record CollectionRow(
            UUID id,
            String code,
            String name,
            String description,
            UUID sourceAssetId,
            String sourceAssetName,
            Long targetSourceId,
            String targetSourceName,
            String targetSchemaName,
            String targetTableName,
            String writeMode,
            boolean createTarget,
            boolean enabled,
            String createdBy,
            String updatedBy,
            Instant createdAt,
            Instant updatedAt) {
    }

    public record AssetRef(
            UUID id,
            String assetType,
            String code,
            String name,
            boolean enabled,
            boolean active,
            Long sourceId,
            String schemaName,
            String physicalName) {
    }

    public record ColumnRow(
            UUID id,
            String name,
            String physicalName,
            int ordinalPosition,
            String dataType,
            Boolean nullable,
            String sourceComment,
            String description,
            boolean active) {
    }

    public record DataSourceRef(
            long id, String code, String name, String sourceType, boolean enabled, String jdbcUrl) {
    }

    long count(String keyword, Boolean enabled) {
        List<Object> args = new ArrayList<>();
        String where = where(keyword, enabled, args);
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gov_collection c" + where, Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    List<CollectionRow> findPage(String keyword, Boolean enabled, int size, long offset) {
        List<Object> args = new ArrayList<>();
        String where = where(keyword, enabled, args);
        args.add(size);
        args.add(offset);
        return jdbcTemplate.query(
                COLLECTION_SELECT + where + " ORDER BY c.created_at DESC, c.code ASC LIMIT ? OFFSET ?",
                COLLECTION_MAPPER,
                args.toArray());
    }

    private static String where(String keyword, Boolean enabled, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String trimmed = keyword == null ? "" : keyword.trim();
        if (!trimmed.isEmpty()) {
            String pattern = "%" + escapeLike(trimmed.toLowerCase(Locale.ROOT)) + "%";
            where.append(" AND (LOWER(c.code) LIKE ? OR LOWER(c.name) LIKE ?)");
            args.add(pattern);
            args.add(pattern);
        }
        if (enabled != null) {
            where.append(" AND c.enabled = ?");
            args.add(enabled);
        }
        return where.toString();
    }

    Optional<CollectionRow> findById(UUID id) {
        return jdbcTemplate.query(COLLECTION_SELECT + " WHERE c.id = ?", COLLECTION_MAPPER, id)
                .stream()
                .findFirst();
    }

    Optional<CollectionRow> findByCode(String code) {
        return jdbcTemplate.query(COLLECTION_SELECT + " WHERE c.code = ?", COLLECTION_MAPPER, code)
                .stream()
                .findFirst();
    }

    void insert(
            UUID id,
            String code,
            String name,
            String description,
            UUID sourceAssetId,
            long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            String writeMode,
            boolean createTarget,
            boolean enabled,
            String actor) {
        jdbcTemplate.update(
                "INSERT INTO gov_collection (id, code, name, description, source_asset_id,"
                        + " target_source_id, target_schema_name, target_table_name, write_mode,"
                        + " create_target, enabled, created_by, updated_by, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                id,
                code,
                name,
                description,
                sourceAssetId,
                targetSourceId,
                targetSchemaName,
                targetTableName,
                writeMode,
                createTarget,
                enabled,
                actor,
                actor);
    }

    void update(
            UUID id,
            String name,
            String description,
            UUID sourceAssetId,
            long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            String writeMode,
            boolean createTarget,
            boolean enabled,
            String actor) {
        jdbcTemplate.update(
                "UPDATE gov_collection SET name = ?, description = ?, source_asset_id = ?,"
                        + " target_source_id = ?, target_schema_name = ?, target_table_name = ?,"
                        + " write_mode = ?, create_target = ?, enabled = ?, updated_by = ?,"
                        + " updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                name,
                description,
                sourceAssetId,
                targetSourceId,
                targetSchemaName,
                targetTableName,
                writeMode,
                createTarget,
                enabled,
                actor,
                id);
    }

    void delete(UUID id) {
        jdbcTemplate.update("DELETE FROM gov_collection WHERE id = ?", id);
    }

    Optional<AssetRef> findAsset(UUID id) {
        return jdbcTemplate.query(
                        "SELECT id, asset_type, code, name, enabled, active, source_id, schema_name,"
                                + " physical_name FROM gov_asset WHERE id = ?",
                        ASSET_MAPPER,
                        id)
                .stream()
                .findFirst();
    }

    List<ColumnRow> findActiveColumns(UUID assetId) {
        return jdbcTemplate.query(
                "SELECT id, name, physical_name, ordinal_position, data_type, nullable,"
                        + " source_comment, description, active FROM gov_column"
                        + " WHERE asset_id = ? AND active = TRUE ORDER BY ordinal_position ASC, name ASC",
                COLUMN_MAPPER,
                assetId);
    }

    Optional<DataSourceRef> findDataSource(long id) {
        return jdbcTemplate.query(
                        "SELECT id, code, name, source_type, enabled, jdbc_url"
                                + " FROM gov_data_source WHERE id = ?",
                        SOURCE_MAPPER,
                        id)
                .stream()
                .findFirst();
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Boolean nullableBoolean(ResultSet rs, String column) throws SQLException {
        boolean value = rs.getBoolean(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
