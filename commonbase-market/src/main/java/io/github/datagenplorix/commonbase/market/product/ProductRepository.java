package io.github.datagenplorix.commonbase.market.product;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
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
 * JDBC access to {@code mkt_product}. Definition and state updates are
 * explicit SQL statements; the service layer serializes every state change by
 * locking the product row ({@link #findByIdForUpdate}) inside a transaction.
 */
@Repository
public class ProductRepository {

    private static final String COLUMNS = "id, code, name, description, category, tags, dataset_id, field_ids,"
            + " delivery_mode, status, pending_version_id, published_version_id, created_by, updated_by,"
            + " created_at, updated_at";

    private static final RowMapper<ProductRow> MAPPER = (rs, rowNum) -> new ProductRow(
            rs.getObject("id", UUID.class),
            rs.getString("code"),
            rs.getString("name"),
            rs.getString("description"),
            rs.getString("category"),
            rs.getString("tags"),
            rs.getObject("dataset_id", UUID.class),
            rs.getString("field_ids"),
            rs.getString("delivery_mode"),
            rs.getString("status"),
            rs.getObject("pending_version_id", UUID.class),
            rs.getObject("published_version_id", UUID.class),
            rs.getString("created_by"),
            rs.getString("updated_by"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    private final JdbcTemplate jdbcTemplate;

    public ProductRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Stored product row. {@code tags} and {@code fieldIds} are JSON array
     * text; {@code fieldIds} is the current definition (draft) list and the
     * version rows keep their own immutable snapshots.
     */
    public record ProductRow(
            UUID id,
            String code,
            String name,
            String description,
            String category,
            String tags,
            UUID datasetId,
            String fieldIds,
            String deliveryMode,
            String status,
            UUID pendingVersionId,
            UUID publishedVersionId,
            String createdBy,
            String updatedBy,
            Instant createdAt,
            Instant updatedAt) {
    }

    public boolean existsByCode(String code) {
        Boolean exists = jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM mkt_product WHERE code = ?)", Boolean.class, code);
        return Boolean.TRUE.equals(exists);
    }

    public Optional<ProductRow> findById(UUID id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM mkt_product WHERE id = ?", MAPPER, id)
                .stream()
                .findFirst();
    }

    /**
     * Locks the product row for the current transaction. All state transitions
     * (update, submit, review, offline) and application creation take this lock
     * first so they serialize per product.
     */
    public Optional<ProductRow> findByIdForUpdate(UUID id) {
        return jdbcTemplate
                .query("SELECT " + COLUMNS + " FROM mkt_product WHERE id = ? FOR UPDATE", MAPPER, id)
                .stream()
                .findFirst();
    }

    public void insert(ProductRow row) {
        jdbcTemplate.update(
                "INSERT INTO mkt_product (" + COLUMNS + ")"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(),
                row.code(),
                row.name(),
                row.description(),
                row.category(),
                row.tags(),
                row.datasetId(),
                row.fieldIds(),
                row.deliveryMode(),
                row.status(),
                row.pendingVersionId(),
                row.publishedVersionId(),
                row.createdBy(),
                row.updatedBy(),
                timestamp(row.createdAt()),
                timestamp(row.updatedAt()));
    }

    /**
     * Replaces the editable definition. The SQL repeats the lifecycle guard so
     * a row can never be edited while PUBLISHED/PENDING_REVIEW even if a caller
     * forgot the service-level check.
     */
    public int updateDefinition(
            UUID id,
            String name,
            String description,
            String category,
            String tags,
            UUID datasetId,
            String fieldIds,
            String deliveryMode,
            String updatedBy,
            Instant updatedAt) {
        return jdbcTemplate.update(
                "UPDATE mkt_product SET name = ?, description = ?, category = ?, tags = ?, dataset_id = ?,"
                        + " field_ids = ?, delivery_mode = ?, updated_by = ?, updated_at = ?"
                        + " WHERE id = ? AND status IN ('DRAFT', 'OFFLINE')",
                name,
                description,
                category,
                tags,
                datasetId,
                fieldIds,
                deliveryMode,
                updatedBy,
                timestamp(updatedAt),
                id);
    }

    /** Persists a lifecycle transition (status, pending/published version pointers). */
    public int updateState(
            UUID id,
            String status,
            UUID pendingVersionId,
            UUID publishedVersionId,
            String updatedBy,
            Instant updatedAt) {
        return jdbcTemplate.update(
                "UPDATE mkt_product SET status = ?, pending_version_id = ?, published_version_id = ?,"
                        + " updated_by = ?, updated_at = ? WHERE id = ?",
                status,
                pendingVersionId,
                publishedVersionId,
                updatedBy,
                timestamp(updatedAt),
                id);
    }

    public long count(String keyword, String status, String category, boolean publishedOnly) {
        List<Object> args = new ArrayList<>();
        String where = where(keyword, status, category, publishedOnly, args);
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM mkt_product p" + where, Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    public List<ProductRow> findPage(
            String keyword,
            String status,
            String category,
            boolean publishedOnly,
            int size,
            long offset) {
        List<Object> args = new ArrayList<>();
        String where = where(keyword, status, category, publishedOnly, args);
        args.add(size);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM mkt_product p" + where
                        + " ORDER BY p.updated_at DESC, p.code ASC LIMIT ? OFFSET ?",
                MAPPER,
                args.toArray());
    }

    /**
     * All matching PUBLISHED products (newest updated first, then code) without
     * pagination. Catalog availability depends on the frozen version binding
     * snapshot matching the current dataset mapping, which must be resolved per
     * product; the service then filters unavailable entries and paginates the
     * remaining list so {@code total} and page contents stay consistent.
     */
    public List<ProductRow> findAllPublished(String keyword, String category) {
        List<Object> args = new ArrayList<>();
        String where = where(keyword, null, category, true, args);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM mkt_product p" + where
                        + " ORDER BY p.updated_at DESC, p.code ASC",
                MAPPER,
                args.toArray());
    }

    private static String where(
            String keyword, String status, String category, boolean publishedOnly, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (publishedOnly) {
            where.append(" AND p.status = 'PUBLISHED' AND p.published_version_id IS NOT NULL");
        }
        if (status != null) {
            where.append(" AND p.status = ?");
            args.add(status);
        }
        if (category != null) {
            where.append(" AND p.category = ?");
            args.add(category);
        }
        String trimmed = keyword == null ? "" : keyword.trim();
        if (!trimmed.isEmpty()) {
            String pattern = "%" + escapeLike(trimmed.toLowerCase(Locale.ROOT)) + "%";
            where.append(" AND (LOWER(p.code) LIKE ? OR LOWER(p.name) LIKE ?"
                    + " OR LOWER(COALESCE(p.description, '')) LIKE ?"
                    + " OR LOWER(COALESCE(p.category, '')) LIKE ?"
                    + " OR LOWER(COALESCE(p.tags, '')) LIKE ?)");
            for (int index = 0; index < 5; index++) {
                args.add(pattern);
            }
        }
        return where.toString();
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
