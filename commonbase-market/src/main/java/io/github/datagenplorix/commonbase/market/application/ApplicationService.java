package io.github.datagenplorix.commonbase.market.application;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.market.common.MarketText;
import io.github.datagenplorix.commonbase.market.grant.GrantRepository;
import io.github.datagenplorix.commonbase.market.product.ProductRepository;
import io.github.datagenplorix.commonbase.market.product.ProductStatus;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.ForbiddenException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Product applications, approval and grant creation.
 *
 * <h2>Rules</h2>
 * <ul>
 *   <li>Only PUBLISHED products accept applications; a user may have at most
 *       one PENDING application per product. Creation locks the product row,
 *       so duplicate checks and product down/offline transitions serialize.</li>
 *   <li>An applicant may cancel only their own PENDING application. A reviewer
 *       may not approve or reject their own application (409); the reviewer
 *       uses cancel for that.</li>
 *   <li>Approval locks the application row first and then the product row,
 *       requires the product to still be PUBLISHED, creates exactly one USER
 *       grant for the applicant (unique {@code application_id}) and records
 *       both {@code MKT_APPLICATION_APPROVE} and {@code MKT_GRANT_CREATE}.</li>
 *   <li>Expiry: approval request {@code expiresAt}, else the application's
 *       {@code requestedExpiresAt}, else 30 days after approval. The effective
 *       expiry must be in the future (400).</li>
 *   <li>Rejecting clears no product state; the application is only APPROVED
 *       when a grant was created in the same transaction.</li>
 * </ul>
 *
 * <p>Lock order is consistently application → product for approval/reject and
 * product only for creation, so the two paths cannot deadlock (creation does
 * not lock an existing application row).</p>
 */
@Service
public class ApplicationService {

    private static final int ACTOR_LENGTH = 128;
    private static final int MAX_AUDIT_DETAIL = 1000;
    private static final int DEFAULT_GRANT_DAYS = 30;

    private final ApplicationRepository applicationRepository;
    private final ProductRepository productRepository;
    private final GrantRepository grantRepository;
    private final AuditService auditService;

    public ApplicationService(
            ApplicationRepository applicationRepository,
            ProductRepository productRepository,
            GrantRepository grantRepository,
            AuditService auditService) {
        this.applicationRepository = applicationRepository;
        this.productRepository = productRepository;
        this.grantRepository = grantRepository;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public PageResult<ApplicationView> listMine(String status, int page, int size, String username) {
        PageResult.requireValidPage(page, size);
        ApplicationStatus statusFilter = ApplicationStatus.parseFilter(status);
        String applicant = MarketText.actor(username, ACTOR_LENGTH);
        return page(applicant, statusFilter, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<ApplicationView> listQueue(String status, UUID productId, int page, int size) {
        PageResult.requireValidPage(page, size);
        ApplicationStatus statusFilter = ApplicationStatus.parseFilter(status);
        return page(null, statusFilter, productId, page, size);
    }

    private PageResult<ApplicationView> page(
            String applicant, ApplicationStatus status, UUID productId, int page, int size) {
        String statusName = status == null ? null : status.name();
        long total = applicationRepository.count(applicant, statusName, productId);
        long offset = (long) (page - 1) * size;
        List<ApplicationView> items = new ArrayList<>();
        for (ApplicationRepository.ApplicationViewRow row : applicationRepository.findPage(
                applicant, statusName, productId, size, offset)) {
            items.add(toView(row));
        }
        return new PageResult<>(items, total, page, size);
    }

    @Transactional
    public ApplicationView create(ApplicationRequest request, AuditContext rawContext) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        AuditContext context = context(rawContext);
        String applicant = MarketText.actor(context.actor(), ACTOR_LENGTH);
        if (request.productId() == null) {
            throw new BadRequestException("productId is required");
        }
        String purpose = MarketText.requireText(request.purpose(), "purpose", 1024);
        Instant now = Instant.now();
        Instant requestedExpiresAt = request.requestedExpiresAt() == null
                ? null
                : request.requestedExpiresAt().toInstant();
        if (requestedExpiresAt != null && !requestedExpiresAt.isAfter(now)) {
            throw new BadRequestException("requestedExpiresAt must be in the future");
        }
        ProductRepository.ProductRow product = productRepository.findByIdForUpdate(request.productId())
                .orElseThrow(() -> new NotFoundException("product not found: " + request.productId()));
        if (!ProductStatus.PUBLISHED.name().equals(product.status())
                || product.publishedVersionId() == null) {
            throw new ConflictException("product is not published and cannot be requested: " + product.code());
        }
        if (applicationRepository.existsPending(product.id(), applicant)) {
            throw new ConflictException(
                    "a pending application already exists for this product and user: " + product.code());
        }
        UUID id = UUID.randomUUID();
        applicationRepository.insert(new ApplicationRepository.ApplicationRow(
                id,
                product.id(),
                applicant,
                purpose,
                requestedExpiresAt,
                ApplicationStatus.PENDING.name(),
                null,
                null,
                null,
                now,
                now));
        auditService.record(context.success(
                "MKT_APPLICATION_CREATE",
                "application",
                id.toString(),
                limit("productId=" + product.id()
                        + "; productCode=" + product.code()
                        + "; purposeLength=" + purpose.length()
                        + "; requestedExpiresAt=" + requestedExpiresAt)));
        return toView(requireView(id));
    }

    @Transactional
    public ApplicationView cancel(UUID id, AuditContext rawContext) {
        AuditContext context = context(rawContext);
        ApplicationRepository.ApplicationRow application = requireForUpdate(id);
        String actor = MarketText.actor(context.actor(), ACTOR_LENGTH);
        if (!actor.equals(application.applicant())) {
            throw new ForbiddenException("only the applicant can cancel this application: " + id);
        }
        if (!ApplicationStatus.PENDING.name().equals(application.status())) {
            throw new ConflictException(
                    "only PENDING applications can be cancelled (current: " + application.status() + ")");
        }
        Instant now = Instant.now();
        int updated = applicationRepository.cancel(id, now);
        if (updated != 1) {
            throw new ConflictException("application was modified concurrently; retry the request");
        }
        auditService.record(context.success(
                "MKT_APPLICATION_CANCEL",
                "application",
                id.toString(),
                limit("productId=" + application.productId()
                        + "; applicant=" + application.applicant()
                        + "; status=CANCELLED")));
        return toView(requireView(id));
    }

    @Transactional
    public ApplicationView approve(UUID id, ApproveApplicationRequest request, AuditContext rawContext) {
        AuditContext context = context(rawContext);
        ApproveApplicationRequest body = request == null
                ? new ApproveApplicationRequest(null, null)
                : request;
        ApplicationRepository.ApplicationRow application = requireForUpdate(id);
        if (!ApplicationStatus.PENDING.name().equals(application.status())) {
            throw new ConflictException(
                    "only PENDING applications can be approved (current: " + application.status() + ")");
        }
        String actor = MarketText.actor(context.actor(), ACTOR_LENGTH);
        if (actor.equals(application.applicant())) {
            throw new ConflictException("applicant cannot approve their own application");
        }
        String comment = MarketText.optionalText(body.comment(), "comment", 1024);

        // Lock the product after the application. Approval requires the product
        // to still be PUBLISHED (and to have a published version snapshot).
        ProductRepository.ProductRow product = productRepository.findByIdForUpdate(application.productId())
                .orElseThrow(() -> new ConflictException(
                        "product of application was not found: " + application.productId()));
        if (!ProductStatus.PUBLISHED.name().equals(product.status())
                || product.publishedVersionId() == null) {
            throw new ConflictException(
                    "product is no longer published; application cannot be approved: " + product.code());
        }

        Instant now = Instant.now();
        Instant expiresAt = body.expiresAt() != null
                ? body.expiresAt().toInstant()
                : (application.requestedExpiresAt() != null
                        ? application.requestedExpiresAt()
                        : now.plus(DEFAULT_GRANT_DAYS, ChronoUnit.DAYS));
        if (!expiresAt.isAfter(now)) {
            throw new BadRequestException(
                    "expiresAt must be in the future (approval expiry must be after now;"
                            + " provide expiresAt to override an elapsed requested expiry)");
        }

        int updated = applicationRepository.updateReview(
                id,
                ApplicationStatus.APPROVED.name(),
                actor,
                comment,
                now,
                now);
        if (updated != 1) {
            throw new ConflictException("application was modified concurrently; retry the request");
        }
        UUID grantId = UUID.randomUUID();
        grantRepository.insert(new GrantRepository.GrantRow(
                grantId,
                product.id(),
                id,
                "USER",
                application.applicant(),
                "ACTIVE",
                now,
                expiresAt,
                actor,
                null,
                null,
                now,
                now));
        auditService.record(context.success(
                "MKT_GRANT_CREATE",
                "grant",
                grantId.toString(),
                limit("applicationId=" + id
                        + "; productId=" + product.id()
                        + "; subjectType=USER"
                        + "; subjectId=" + application.applicant()
                        + "; startsAt=" + now
                        + "; expiresAt=" + expiresAt)));
        auditService.record(context.success(
                "MKT_APPLICATION_APPROVE",
                "application",
                id.toString(),
                limit("productId=" + product.id()
                        + "; productCode=" + product.code()
                        + "; applicant=" + application.applicant()
                        + "; grantId=" + grantId
                        + "; expiresAt=" + expiresAt)));
        return toView(requireView(id));
    }

    @Transactional
    public ApplicationView reject(UUID id, RejectApplicationRequest request, AuditContext rawContext) {
        AuditContext context = context(rawContext);
        RejectApplicationRequest body = request == null ? new RejectApplicationRequest(null) : request;
        ApplicationRepository.ApplicationRow application = requireForUpdate(id);
        if (!ApplicationStatus.PENDING.name().equals(application.status())) {
            throw new ConflictException(
                    "only PENDING applications can be rejected (current: " + application.status() + ")");
        }
        String actor = MarketText.actor(context.actor(), ACTOR_LENGTH);
        if (actor.equals(application.applicant())) {
            throw new ConflictException("applicant cannot review their own application");
        }
        String comment = MarketText.optionalText(body.comment(), "comment", 1024);
        Instant now = Instant.now();
        int updated = applicationRepository.updateReview(
                id,
                ApplicationStatus.REJECTED.name(),
                actor,
                comment,
                now,
                now);
        if (updated != 1) {
            throw new ConflictException("application was modified concurrently; retry the request");
        }
        auditService.record(context.success(
                "MKT_APPLICATION_REJECT",
                "application",
                id.toString(),
                limit("productId=" + application.productId()
                        + "; applicant=" + application.applicant()
                        + "; status=REJECTED")));
        return toView(requireView(id));
    }

    private ApplicationRepository.ApplicationRow requireForUpdate(UUID id) {
        if (id == null) {
            throw new BadRequestException("application id is required");
        }
        return applicationRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("application not found: " + id));
    }

    private ApplicationRepository.ApplicationViewRow requireView(UUID id) {
        return applicationRepository.findViewById(id)
                .orElseThrow(() -> new NotFoundException("application not found: " + id));
    }

    private static ApplicationView toView(ApplicationRepository.ApplicationViewRow row) {
        return new ApplicationView(
                row.id(),
                row.productId(),
                row.productCode(),
                row.productName(),
                row.productStatus(),
                row.applicant(),
                row.purpose(),
                row.requestedExpiresAt(),
                row.status(),
                row.reviewer(),
                row.reviewComment(),
                row.reviewedAt(),
                row.createdAt(),
                row.updatedAt(),
                row.grantId());
    }

    private static AuditContext context(AuditContext context) {
        return context == null ? AuditContext.system("system") : context;
    }

    private static String limit(String detail) {
        return MarketText.limit(detail, MAX_AUDIT_DETAIL);
    }
}
