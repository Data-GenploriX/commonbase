package io.github.datagenplorix.commonbase.market.grant;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.market.common.MarketText;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Grant views and revocation.
 *
 * <p>The database stores only ACTIVE/REVOKED; views and filters use the
 * effective status derived from {@code expires_at} at the same instant:
 * REVOKED wins, then expired ACTIVE rows are EXPIRED, the rest are ACTIVE.
 * {@code /grants/mine} is scoped to the current user; the management listing
 * is guarded by the controller for grant revoke / application approval
 * authority (or ADMIN).</p>
 *
 * <p>Only an effectively ACTIVE grant can be revoked; revoking an already
 * revoked or expired grant returns 409. Revocation takes effect immediately
 * and is enforced by delivery through the grant row.</p>
 */
@Service
public class GrantService {

    private static final int ACTOR_LENGTH = 128;
    private static final int MAX_AUDIT_DETAIL = 1000;

    private final GrantRepository grantRepository;
    private final AuditService auditService;

    public GrantService(GrantRepository grantRepository, AuditService auditService) {
        this.grantRepository = grantRepository;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public PageResult<GrantView> mine(String status, int page, int size, String username) {
        PageResult.requireValidPage(page, size);
        GrantStatus statusFilter = GrantStatus.parseFilter(status);
        String subjectId = MarketText.actor(username, ACTOR_LENGTH);
        return page(subjectId, statusFilter, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<GrantView> all(String status, int page, int size) {
        PageResult.requireValidPage(page, size);
        GrantStatus statusFilter = GrantStatus.parseFilter(status);
        return page(null, statusFilter, page, size);
    }

    private PageResult<GrantView> page(
            String subjectId, GrantStatus statusFilter, int page, int size) {
        Instant now = Instant.now();
        long total = grantRepository.count(subjectId, statusFilter, now);
        long offset = (long) (page - 1) * size;
        List<GrantView> items = new ArrayList<>();
        for (GrantRepository.GrantViewRow row : grantRepository.findPage(
                subjectId, statusFilter, now, size, offset)) {
            items.add(toView(row, now));
        }
        return new PageResult<>(items, total, page, size);
    }

    @Transactional
    public GrantView revoke(UUID id, AuditContext rawContext) {
        AuditContext context = context(rawContext);
        if (id == null) {
            throw new BadRequestException("grant id is required");
        }
        GrantRepository.GrantRow grant = grantRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("grant not found: " + id));
        Instant now = Instant.now();
        if ("REVOKED".equals(grant.status())) {
            throw new ConflictException("grant is already revoked: " + id);
        }
        if (grant.expiresAt() == null || !grant.expiresAt().isAfter(now)) {
            throw new ConflictException("grant is expired and cannot be revoked: " + id);
        }
        String actor = MarketText.actor(context.actor(), ACTOR_LENGTH);
        int updated = grantRepository.revoke(id, actor, now, now);
        if (updated != 1) {
            throw new ConflictException("grant was modified concurrently; retry the request");
        }
        auditService.record(context.success(
                "MKT_GRANT_REVOKE",
                "grant",
                id.toString(),
                MarketText.limit("applicationId=" + grant.applicationId()
                        + "; productId=" + grant.productId()
                        + "; subjectType=" + grant.subjectType()
                        + "; subjectId=" + grant.subjectId()
                        + "; status=REVOKED", MAX_AUDIT_DETAIL)));
        return toView(requireView(id), Instant.now());
    }

    private GrantRepository.GrantViewRow requireView(UUID id) {
        return grantRepository.findViewById(id)
                .orElseThrow(() -> new NotFoundException("grant not found: " + id));
    }

    private static GrantView toView(GrantRepository.GrantViewRow row, Instant now) {
        return new GrantView(
                row.id(),
                row.productId(),
                row.productCode(),
                row.productName(),
                row.applicationId(),
                row.subjectType(),
                row.subjectId(),
                GrantStatus.effective(row.status(), row.expiresAt(), now).name(),
                row.startsAt(),
                row.expiresAt(),
                row.grantedBy(),
                row.revokedBy(),
                row.revokedAt(),
                row.createdAt());
    }

    private static AuditContext context(AuditContext context) {
        return context == null ? AuditContext.system("system") : context;
    }
}
