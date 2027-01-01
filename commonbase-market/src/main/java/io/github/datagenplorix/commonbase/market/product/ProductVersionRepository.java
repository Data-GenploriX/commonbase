package io.github.datagenplorix.commonbase.market.product;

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
 * JDBC access to {@code mkt_product_version}. Version rows are immutable
 * snapshots: only the review fields/status transition once (PENDING_REVIEW →
 * PUBLISHED/REJECTED) and an older PUBLISHED row becomes SUPERSEDED when a
 * newer version is approved. The service serializes submissions/reviews by
 * locking the owning product row.
 */
@Repository
public class ProductVersionRepository {

    private static final String COLUMNS = "id, product_id, version_no, dataset_id, field_ids, field_bindings,"
            + " delivery_mode, status, submitted_by, submitted_at, reviewed_by, reviewed_at, review_comment,"
            + " created_at";

    private static final RowMapper<VersionRow> MAPPER = (rs, rowNum) -> new VersionRow(
            rs.getObject("id", UUID.class),
            rs.getObject("product_id", UUID.class),
            rs.getInt("version_no"),
            rs.getObject("dataset_id", UUID.class),
            rs.getString("field_ids"),
            rs.getString("field_bindings"),
            rs.getString("delivery_mode"),
            rs.getString("status"),
            rs.getString("submitted_by"),
            instant(rs, "submitted_at"),
            rs.getString("reviewed_by"),
            instant(rs, "reviewed_at"),
            rs.getString("review_comment"),
            instant(rs, "created_at"));

    private final JdbcTemplate jdbcTemplate;

    public ProductVersionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record VersionRow(
            UUID id,
            UUID productId,
            int versionNo,
            UUID datasetId,
            String fieldIds,
            String fieldBindings,
            String deliveryMode,
            String status,
            String submittedBy,
            Instant submittedAt,
            String reviewedBy,
            Instant reviewedAt,
            String reviewComment,
            Instant createdAt) {
    }

    public void insert(VersionRow row) {
        jdbcTemplate.update(
                "INSERT INTO mkt_product_version (" + COLUMNS + ")"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(),
                row.productId(),
                row.versionNo(),
                row.datasetId(),
                row.fieldIds(),
                row.fieldBindings(),
                row.deliveryMode(),
                row.status(),
                row.submittedBy(),
                timestamp(row.submittedAt()),
                row.reviewedBy(),
                timestamp(row.reviewedAt()),
                row.reviewComment(),
                timestamp(row.createdAt()));
    }

    public Optional<VersionRow> findById(UUID id) {
        return jdbcTemplate
                .query("SELECT " + COLUMNS + " FROM mkt_product_version WHERE id = ?", MAPPER, id)
                .stream()
                .findFirst();
    }

    public List<VersionRow> findByProductId(UUID productId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM mkt_product_version WHERE product_id = ?"
                        + " ORDER BY version_no DESC",
                MAPPER,
                productId);
    }

    public int maxVersionNo(UUID productId) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(version_no), 0) FROM mkt_product_version WHERE product_id = ?",
                Integer.class,
                productId);
        return value == null ? 0 : value;
    }

    public int markPublished(UUID id, String reviewedBy, Instant reviewedAt, String reviewComment) {
        return jdbcTemplate.update(
                "UPDATE mkt_product_version SET status = 'PUBLISHED', reviewed_by = ?, reviewed_at = ?,"
                        + " review_comment = ? WHERE id = ? AND status = 'PENDING_REVIEW'",
                reviewedBy,
                timestamp(reviewedAt),
                reviewComment,
                id);
    }

    public int markRejected(UUID id, String reviewedBy, Instant reviewedAt, String reviewComment) {
        return jdbcTemplate.update(
                "UPDATE mkt_product_version SET status = 'REJECTED', reviewed_by = ?, reviewed_at = ?,"
                        + " review_comment = ? WHERE id = ? AND status = 'PENDING_REVIEW'",
                reviewedBy,
                timestamp(reviewedAt),
                reviewComment,
                id);
    }

    /** Marks the previous published snapshot(s) as SUPERSEDED after a new version is approved. */
    public int supersedePublished(UUID productId, UUID exceptVersionId) {
        return jdbcTemplate.update(
                "UPDATE mkt_product_version SET status = 'SUPERSEDED'"
                        + " WHERE product_id = ? AND status = 'PUBLISHED' AND id <> ?",
                productId,
                exceptVersionId);
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
