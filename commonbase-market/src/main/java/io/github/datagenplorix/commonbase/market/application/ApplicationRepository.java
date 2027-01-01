package io.github.datagenplorix.commonbase.market.application;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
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
 * JDBC access to {@code mkt_product_application}. Views join the product
 * (code/name/current status) and the optional grant created by approval.
 * Mutation paths lock the application row ({@link #findByIdForUpdate}) so
 * approve/reject/cancel serialize per application.
 */
@Repository
public class ApplicationRepository {

    private static final String CORE_COLUMNS = "id, product_id, applicant, purpose, requested_expires_at, status,"
            + " reviewer, review_comment, reviewed_at, created_at, updated_at";

    private static final String VIEW_COLUMNS = "a.id, a.product_id, p.code AS product_code, p.name AS product_name,"
            + " p.status AS product_status, a.applicant, a.purpose, a.requested_expires_at, a.status,"
            + " a.reviewer, a.review_comment, a.reviewed_at, a.created_at, a.updated_at, g.id AS grant_id";

    private static final String VIEW_FROM = " FROM mkt_product_application a"
            + " JOIN mkt_product p ON p.id = a.product_id"
            + " LEFT JOIN mkt_product_grant g ON g.application_id = a.id";

    private static final RowMapper<ApplicationRow> CORE_MAPPER = (rs, rowNum) -> new ApplicationRow(
            rs.getObject("id", UUID.class),
            rs.getObject("product_id", UUID.class),
            rs.getString("applicant"),
            rs.getString("purpose"),
            instant(rs, "requested_expires_at"),
            rs.getString("status"),
            rs.getString("reviewer"),
            rs.getString("review_comment"),
            instant(rs, "reviewed_at"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    private static final RowMapper<ApplicationViewRow> VIEW_MAPPER = (rs, rowNum) -> new ApplicationViewRow(
            rs.getObject("id", UUID.class),
            rs.getObject("product_id", UUID.class),
            rs.getString("product_code"),
            rs.getString("product_name"),
            rs.getString("product_status"),
            rs.getString("applicant"),
            rs.getString("purpose"),
            instant(rs, "requested_expires_at"),
            rs.getString("status"),
            rs.getString("reviewer"),
            rs.getString("review_comment"),
            instant(rs, "reviewed_at"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"),
            rs.getObject("grant_id", UUID.class));

    private final JdbcTemplate jdbcTemplate;

    public ApplicationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Application row used for mutations/locking. */
    public record ApplicationRow(
            UUID id,
            UUID productId,
            String applicant,
            String purpose,
            Instant requestedExpiresAt,
            String status,
            String reviewer,
            String reviewComment,
            Instant reviewedAt,
            Instant createdAt,
            Instant updatedAt) {
    }

    /** Application joined with product info and the grant created by approval. */
    public record ApplicationViewRow(
            UUID id,
            UUID productId,
            String productCode,
            String productName,
            String productStatus,
            String applicant,
            String purpose,
            Instant requestedExpiresAt,
            String status,
            String reviewer,
            String reviewComment,
            Instant reviewedAt,
            Instant createdAt,
            Instant updatedAt,
            UUID grantId) {
    }

    public void insert(ApplicationRow row) {
        jdbcTemplate.update(
                "INSERT INTO mkt_product_application (" + CORE_COLUMNS + ")"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(),
                row.productId(),
                row.applicant(),
                row.purpose(),
                timestamp(row.requestedExpiresAt()),
                row.status(),
                row.reviewer(),
                row.reviewComment(),
                timestamp(row.reviewedAt()),
                timestamp(row.createdAt()),
                timestamp(row.updatedAt()));
    }

    public Optional<ApplicationRow> findByIdForUpdate(UUID id) {
        return jdbcTemplate
                .query("SELECT " + CORE_COLUMNS + " FROM mkt_product_application WHERE id = ? FOR UPDATE",
                        CORE_MAPPER, id)
                .stream()
                .findFirst();
    }

    public Optional<ApplicationViewRow> findViewById(UUID id) {
        return jdbcTemplate
                .query("SELECT " + VIEW_COLUMNS + VIEW_FROM + " WHERE a.id = ?", VIEW_MAPPER, id)
                .stream()
                .findFirst();
    }

    public boolean existsPending(UUID productId, String applicant) {
        Boolean exists = jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM mkt_product_application"
                        + " WHERE product_id = ? AND applicant = ? AND status = 'PENDING')",
                Boolean.class,
                productId,
                applicant);
        return Boolean.TRUE.equals(exists);
    }

    public int updateReview(
            UUID id,
            String status,
            String reviewer,
            String reviewComment,
            Instant reviewedAt,
            Instant updatedAt) {
        return jdbcTemplate.update(
                "UPDATE mkt_product_application SET status = ?, reviewer = ?, review_comment = ?,"
                        + " reviewed_at = ?, updated_at = ? WHERE id = ? AND status = 'PENDING'",
                status,
                reviewer,
                reviewComment,
                timestamp(reviewedAt),
                timestamp(updatedAt),
                id);
    }

    public int cancel(UUID id, Instant updatedAt) {
        return jdbcTemplate.update(
                "UPDATE mkt_product_application SET status = 'CANCELLED', updated_at = ?"
                        + " WHERE id = ? AND status = 'PENDING'",
                timestamp(updatedAt),
                id);
    }

    public long count(String applicant, String status, UUID productId) {
        List<Object> args = new ArrayList<>();
        String where = where(applicant, status, productId, args);
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM mkt_product_application a" + where, Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    public List<ApplicationViewRow> findPage(
            String applicant, String status, UUID productId, int size, long offset) {
        List<Object> args = new ArrayList<>();
        String where = where(applicant, status, productId, args);
        args.add(size);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + VIEW_COLUMNS + VIEW_FROM + where
                        + " ORDER BY a.created_at DESC, a.id DESC LIMIT ? OFFSET ?",
                VIEW_MAPPER,
                args.toArray());
    }

    private static String where(String applicant, String status, UUID productId, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (applicant != null) {
            where.append(" AND a.applicant = ?");
            args.add(applicant);
        }
        if (status != null) {
            where.append(" AND a.status = ?");
            args.add(status);
        }
        if (productId != null) {
            where.append(" AND a.product_id = ?");
            args.add(productId);
        }
        return where.toString();
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
