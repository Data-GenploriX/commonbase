package io.github.datagenplorix.commonbase.market.grant;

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
 * JDBC access to {@code mkt_product_grant}. The table stores {@code ACTIVE} /
 * {@code REVOKED}; {@code EXPIRED} is derived from {@code expires_at} at read
 * time. Effective-status filtering uses a caller-supplied {@code now} so the
 * same instant decides both the SQL filter and the returned view status.
 */
@Repository
public class GrantRepository {

    private static final String CORE_COLUMNS = "id, product_id, application_id, subject_type, subject_id, status,"
            + " starts_at, expires_at, granted_by, revoked_by, revoked_at, created_at, updated_at";

    private static final String VIEW_COLUMNS = "g.id, g.product_id, p.code AS product_code,"
            + " p.name AS product_name, g.application_id, g.subject_type, g.subject_id, g.status,"
            + " g.starts_at, g.expires_at, g.granted_by, g.revoked_by, g.revoked_at, g.created_at";

    private static final String VIEW_FROM = " FROM mkt_product_grant g"
            + " JOIN mkt_product p ON p.id = g.product_id";

    private static final RowMapper<GrantRow> CORE_MAPPER = (rs, rowNum) -> new GrantRow(
            rs.getObject("id", UUID.class),
            rs.getObject("product_id", UUID.class),
            rs.getObject("application_id", UUID.class),
            rs.getString("subject_type"),
            rs.getString("subject_id"),
            rs.getString("status"),
            instant(rs, "starts_at"),
            instant(rs, "expires_at"),
            rs.getString("granted_by"),
            rs.getString("revoked_by"),
            instant(rs, "revoked_at"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    private static final RowMapper<GrantViewRow> VIEW_MAPPER = (rs, rowNum) -> new GrantViewRow(
            rs.getObject("id", UUID.class),
            rs.getObject("product_id", UUID.class),
            rs.getString("product_code"),
            rs.getString("product_name"),
            rs.getObject("application_id", UUID.class),
            rs.getString("subject_type"),
            rs.getString("subject_id"),
            rs.getString("status"),
            instant(rs, "starts_at"),
            instant(rs, "expires_at"),
            rs.getString("granted_by"),
            rs.getString("revoked_by"),
            instant(rs, "revoked_at"),
            instant(rs, "created_at"));

    private final JdbcTemplate jdbcTemplate;

    public GrantRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Full grant row used for writes and delivery authorization. */
    public record GrantRow(
            UUID id,
            UUID productId,
            UUID applicationId,
            String subjectType,
            String subjectId,
            String status,
            Instant startsAt,
            Instant expiresAt,
            String grantedBy,
            String revokedBy,
            Instant revokedAt,
            Instant createdAt,
            Instant updatedAt) {
    }

    /** Grant joined with its product code/name for views. */
    public record GrantViewRow(
            UUID id,
            UUID productId,
            String productCode,
            String productName,
            UUID applicationId,
            String subjectType,
            String subjectId,
            String status,
            Instant startsAt,
            Instant expiresAt,
            String grantedBy,
            String revokedBy,
            Instant revokedAt,
            Instant createdAt) {
    }

    public void insert(GrantRow row) {
        jdbcTemplate.update(
                "INSERT INTO mkt_product_grant (" + CORE_COLUMNS + ")"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(),
                row.productId(),
                row.applicationId(),
                row.subjectType(),
                row.subjectId(),
                row.status(),
                timestamp(row.startsAt()),
                timestamp(row.expiresAt()),
                row.grantedBy(),
                row.revokedBy(),
                timestamp(row.revokedAt()),
                timestamp(row.createdAt()),
                timestamp(row.updatedAt()));
    }

    public Optional<GrantRow> findById(UUID id) {
        return jdbcTemplate
                .query("SELECT " + CORE_COLUMNS + " FROM mkt_product_grant WHERE id = ?", CORE_MAPPER, id)
                .stream()
                .findFirst();
    }

    public Optional<GrantRow> findByIdForUpdate(UUID id) {
        return jdbcTemplate
                .query("SELECT " + CORE_COLUMNS + " FROM mkt_product_grant WHERE id = ? FOR UPDATE",
                        CORE_MAPPER, id)
                .stream()
                .findFirst();
    }

    public Optional<GrantViewRow> findViewById(UUID id) {
        return jdbcTemplate
                .query("SELECT " + VIEW_COLUMNS + VIEW_FROM + " WHERE g.id = ?", VIEW_MAPPER, id)
                .stream()
                .findFirst();
    }

    /** All grants (any stored status) of one subject for one product, newest first. */
    public List<GrantViewRow> findForDelivery(UUID productId, String subjectType, String subjectId) {
        return jdbcTemplate.query(
                "SELECT " + VIEW_COLUMNS + VIEW_FROM
                        + " WHERE g.product_id = ? AND g.subject_type = ? AND g.subject_id = ?"
                        + " ORDER BY g.created_at DESC, g.id DESC",
                VIEW_MAPPER,
                productId,
                subjectType,
                subjectId);
    }

    public long count(String subjectId, GrantStatus effectiveStatus, Instant now) {
        List<Object> args = new ArrayList<>();
        String where = where(subjectId, effectiveStatus, now, args);
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM mkt_product_grant g" + where, Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    public List<GrantViewRow> findPage(
            String subjectId, GrantStatus effectiveStatus, Instant now, int size, long offset) {
        List<Object> args = new ArrayList<>();
        String where = where(subjectId, effectiveStatus, now, args);
        args.add(size);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + VIEW_COLUMNS + VIEW_FROM + where
                        + " ORDER BY g.created_at DESC, g.id DESC LIMIT ? OFFSET ?",
                VIEW_MAPPER,
                args.toArray());
    }

    private static String where(
            String subjectId, GrantStatus effectiveStatus, Instant now, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (subjectId != null) {
            where.append(" AND g.subject_type = 'USER' AND g.subject_id = ?");
            args.add(subjectId);
        }
        if (effectiveStatus == GrantStatus.ACTIVE) {
            where.append(" AND g.status = 'ACTIVE' AND g.expires_at > ?");
            args.add(timestamp(now));
        } else if (effectiveStatus == GrantStatus.EXPIRED) {
            where.append(" AND g.status = 'ACTIVE' AND g.expires_at <= ?");
            args.add(timestamp(now));
        } else if (effectiveStatus == GrantStatus.REVOKED) {
            where.append(" AND g.status = 'REVOKED'");
        }
        return where.toString();
    }

    public int revoke(UUID id, String revokedBy, Instant revokedAt, Instant updatedAt) {
        return jdbcTemplate.update(
                "UPDATE mkt_product_grant SET status = 'REVOKED', revoked_by = ?, revoked_at = ?, updated_at = ?"
                        + " WHERE id = ? AND status = 'ACTIVE'",
                revokedBy,
                timestamp(revokedAt),
                timestamp(updatedAt),
                id);
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
