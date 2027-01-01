package io.github.datagenplorix.commonbase.market.delivery;

import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinition;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinitionLoader;
import io.github.datagenplorix.commonbase.analytics.query.DatasetFieldBinding;
import io.github.datagenplorix.commonbase.analytics.query.DatasetQueryRequest;
import io.github.datagenplorix.commonbase.analytics.query.DatasetQueryService;
import io.github.datagenplorix.commonbase.analytics.query.FilterRequest;
import io.github.datagenplorix.commonbase.analytics.query.QueryBindings;
import io.github.datagenplorix.commonbase.analytics.query.QueryPageResult;
import io.github.datagenplorix.commonbase.analytics.query.SortRequest;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.market.common.MarketJson;
import io.github.datagenplorix.commonbase.market.common.MarketText;
import io.github.datagenplorix.commonbase.market.grant.GrantRepository;
import io.github.datagenplorix.commonbase.market.product.DeliveryMode;
import io.github.datagenplorix.commonbase.market.product.FieldBindingSnapshot;
import io.github.datagenplorix.commonbase.market.product.ProductRepository;
import io.github.datagenplorix.commonbase.market.product.ProductStatus;
import io.github.datagenplorix.commonbase.market.product.ProductVersionRepository;
import io.github.datagenplorix.commonbase.market.product.ProductVersionStatus;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.ForbiddenException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Product delivery: API query and CSV export through the analytics query
 * service and Phase 5 engine.
 *
 * <p>Delivery reads only the <strong>published version snapshot</strong>
 * ({@code dataset_id}, {@code field_ids}, {@code delivery_mode}) of a
 * PUBLISHED product. A consumer needs no analytics authority; the current
 * authenticated user is passed to {@link DatasetQueryService#query} /
 * {@link DatasetQueryService#exportCsv}, so the engine keeps enforcing column
 * DENY/MASK, CSV neutralization and the QUERY/EXPORT/POLICY_* audits. The
 * market service never builds SQL and never evaluates data policies for
 * delivery.</p>
 *
 * <h2>Checks and status codes</h2>
 * <ul>
 *   <li>unknown product → 404;</li>
 *   <li>product not PUBLISHED (down/offline/pending), no valid grant, grant
 *       expired/revoked/not started → 403;</li>
 *   <li>delivery mode mismatch (API↔export, FILE↔query) → 409;</li>
 *   <li>requested fields, filter fields or sort fields outside the published
 *       version's allowed field IDs, empty/duplicate fields, invalid
 *       pagination → 400;</li>
 *   <li>dataset/field no longer queryable → 409 (or 400 for inactive fields
 *       reported by the query plan builder); engine policy denial → 403;</li>
 *   <li>engine/export failures keep the analytics/engine mapping
 *       (400/403/409/500 with the sanitized engine message).</li>
 * </ul>
 *
 * <p>When {@code fields} is omitted, the request selects <em>all</em> allowed
 * fields of the published version (in snapshot order). Data policies remain
 * authoritative: if any selected field is DENY for the current user the engine
 * rejects the whole query (403) — catalog views hide denied fields so the UI
 * sends an explicit visible subset. Filters/sort field IDs are always checked
 * against the product whitelist before the engine runs.</p>
 *
 * <p>{@code MKT_DELIVERY_QUERY}/{@code MKT_DELIVERY_EXPORT} are written for
 * successful deliveries and, as {@code failed}, for rejected attempts. Audit
 * details contain product/version IDs, counters and a reason code only — never
 * filter values, result rows or other data values. CSV exports are buffered
 * so validation/permission failures still return the JSON error body.</p>
 */
@Service
public class DeliveryService {

    static final String ACTION_QUERY = "MKT_DELIVERY_QUERY";
    static final String ACTION_EXPORT = "MKT_DELIVERY_EXPORT";

    private static final int DEFAULT_PAGE_SIZE = 50;
    private static final int MAX_AUDIT_DETAIL = 1000;
    private static final String GRANT_SUBJECT_TYPE = "USER";

    private final ProductRepository productRepository;
    private final ProductVersionRepository versionRepository;
    private final GrantRepository grantRepository;
    private final DatasetDefinitionLoader definitionLoader;
    private final DatasetQueryService datasetQueryService;
    private final AuditService auditService;
    private final QueryProperties queryProperties;

    public DeliveryService(
            ProductRepository productRepository,
            ProductVersionRepository versionRepository,
            GrantRepository grantRepository,
            DatasetDefinitionLoader definitionLoader,
            DatasetQueryService datasetQueryService,
            AuditService auditService,
            QueryProperties queryProperties) {
        this.productRepository = productRepository;
        this.versionRepository = versionRepository;
        this.grantRepository = grantRepository;
        this.definitionLoader = definitionLoader;
        this.datasetQueryService = datasetQueryService;
        this.auditService = auditService;
        this.queryProperties = queryProperties;
    }

    /**
     * Runs one page of a controlled dataset query for an API product.
     * Deliberately not annotated {@code @Transactional}: failed-attempt audit
     * rows must commit even though the request then fails, and the analytics
     * query service manages its own datasource/permission execution.
     */
    public QueryPageResult query(
            UUID productId, DatasetQueryRequest request, String username, AuditContext rawContext) {
        AuditContext context = context(rawContext);
        Delivery delivery;
        try {
            delivery = authorize(productId, request, username, DeliveryMode.API, false);
        } catch (Rejected rejected) {
            recordFailure(context, ACTION_QUERY, productId, rejected.reason());
            throw rejected.cause();
        } catch (RuntimeException exception) {
            recordFailure(context, ACTION_QUERY, productId, classCode(exception));
            throw exception;
        }
        QueryPageResult result;
        try {
            result = datasetQueryService.query(
                    delivery.version().datasetId(), delivery.request(), username, context);
        } catch (QueryException exception) {
            recordFailure(context, ACTION_QUERY, productId, engineCode(exception));
            throw exception;
        } catch (RuntimeException exception) {
            recordFailure(context, ACTION_QUERY, productId, classCode(exception));
            throw exception;
        }
        recordSuccess(context, ACTION_QUERY, delivery,
                "rows=" + result.rows().size() + "; page=" + result.page() + "; size=" + result.size()
                        + "; truncated=" + result.truncated());
        return result;
    }

    /**
     * Exports a FILE product as CSV through the engine. The CSV is generated
     * into memory first: validation/permission/engine failures discard the
     * buffer and keep the JSON error body. Deliberately not annotated
     * {@code @Transactional} for the same failed-audit reason as
     * {@link #query}.
     */
    public ExportedCsv export(
            UUID productId, DatasetQueryRequest request, String username, AuditContext rawContext) {
        AuditContext context = context(rawContext);
        Delivery delivery;
        try {
            delivery = authorize(productId, request, username, DeliveryMode.FILE, true);
        } catch (Rejected rejected) {
            recordFailure(context, ACTION_EXPORT, productId, rejected.reason());
            throw rejected.cause();
        } catch (RuntimeException exception) {
            recordFailure(context, ACTION_EXPORT, productId, classCode(exception));
            throw exception;
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] csv;
        try {
            datasetQueryService.exportCsv(
                    delivery.version().datasetId(), delivery.request(), username, context, buffer);
            csv = buffer.toByteArray();
        } catch (QueryException exception) {
            recordFailure(context, ACTION_EXPORT, productId, engineCode(exception));
            throw exception;
        } catch (RuntimeException exception) {
            recordFailure(context, ACTION_EXPORT, productId, classCode(exception));
            throw exception;
        }
        recordSuccess(context, ACTION_EXPORT, delivery, "bytes=" + csv.length);
        return new ExportedCsv(
                delivery.product().code(), delivery.version().versionNo(), csv, queryProperties.getMaxRows());
    }

    // ------------------------------------------------------------------
    // Authorization + request whitelist
    // ------------------------------------------------------------------

    private Delivery authorize(
            UUID productId,
            DatasetQueryRequest request,
            String username,
            DeliveryMode requiredMode,
            boolean ignorePaging) {
        if (productId == null) {
            throw reject("bad_request", new BadRequestException("product id is required"));
        }
        if (username == null || username.isBlank()) {
            throw reject("bad_request", new BadRequestException("authenticated user is required"));
        }
        ProductRepository.ProductRow product = productRepository.findById(productId)
                .orElse(null);
        if (product == null) {
            throw reject("product_not_found", new NotFoundException("product not found: " + productId));
        }
        if (!ProductStatus.PUBLISHED.name().equals(product.status())
                || product.publishedVersionId() == null) {
            throw reject("product_not_published",
                    new ForbiddenException("product is not published: " + product.code()));
        }
        ProductVersionRepository.VersionRow version = versionRepository
                .findById(product.publishedVersionId())
                .orElse(null);
        if (version == null) {
            throw reject("published_version_missing",
                    new ConflictException("published version not found for product: " + product.code()));
        }
        if (!version.productId().equals(product.id())) {
            throw reject("published_version_invalid",
                    new ConflictException("published version does not belong to product: " + product.code()));
        }
        if (!ProductVersionStatus.PUBLISHED.name().equals(version.status())) {
            throw reject("published_version_invalid",
                    new ConflictException("published version of product is not PUBLISHED: " + product.code()));
        }

        // A usable grant must belong to the current user (v1: USER subject),
        // be stored ACTIVE, already started and not yet expired.
        Instant now = Instant.now();
        requireActiveGrant(product, username, now);

        DeliveryMode actualMode;
        try {
            actualMode = DeliveryMode.valueOf(version.deliveryMode());
        } catch (IllegalArgumentException exception) {
            throw reject("mode_invalid",
                    new ConflictException("product has an unsupported delivery mode: " + version.deliveryMode()));
        }
        if (actualMode != requiredMode) {
            throw reject("mode_mismatch", new ConflictException("product delivery mode is " + actualMode
                    + "; " + (actualMode == DeliveryMode.API ? "use the query endpoint" : "use the export endpoint")));
        }
        if (request == null) {
            throw reject("bad_request", new BadRequestException("request body is required"));
        }

        DatasetDefinition definition;
        try {
            definition = definitionLoader.requireQueryable(version.datasetId());
        } catch (NotFoundException exception) {
            throw reject("dataset_unavailable",
                    new ConflictException("dataset of product was not found: " + version.datasetId()));
        } catch (ConflictException exception) {
            throw reject("dataset_unavailable", exception);
        }

        List<UUID> allowed = MarketJson.decodeUuidList(version.fieldIds());
        if (allowed.isEmpty()) {
            throw reject("product_has_no_fields",
                    new ConflictException("product version has no allowed fields: " + product.code()));
        }
        // Fail closed on the approved delivery scope: the published version's
        // frozen field bindings (field ID, alias, source column ID, data type)
        // must still match the current dataset. Missing legacy snapshots,
        // malformed snapshots, removed fields and renamed/remapped/retyped
        // fields are all 409 with an explicit "resubmit and republish" message;
        // no data is queried or exported and the failure is audited by reason.
        FieldBindingSnapshot.Check bindingCheck = FieldBindingSnapshot.check(
                version.fieldBindings(), allowed, definition);
        if (!bindingCheck.valid()) {
            throw reject(bindingCheck.reason(), new ConflictException(bindingCheck.message()));
        }
        for (UUID fieldId : allowed) {
            DatasetFieldBinding binding = definition.fieldsById().get(fieldId);
            if (binding == null) {
                throw reject("dataset_field_missing", new ConflictException(
                        "product version references a field that no longer belongs to the dataset: " + fieldId));
            }
            try {
                QueryBindings.requireUsableColumn(binding);
                QueryBindings.binding(definition, binding, null);
            } catch (ConflictException exception) {
                throw reject("dataset_field_unusable", exception);
            }
        }
        Set<UUID> allowedSet = new LinkedHashSet<>(allowed);

        List<UUID> effectiveFields = new ArrayList<>();
        if (request.fields() == null) {
            // Omitted fields = all allowed fields of the published snapshot.
            effectiveFields.addAll(allowed);
        } else {
            if (request.fields().isEmpty()) {
                throw reject("fields_empty", new BadRequestException(
                        "fields must not be empty; omit fields to use all allowed fields"));
            }
            Set<UUID> seen = new LinkedHashSet<>();
            for (UUID fieldId : request.fields()) {
                if (fieldId == null) {
                    throw reject("field_not_allowed",
                            new BadRequestException("fields must not contain null"));
                }
                if (!seen.add(fieldId)) {
                    throw reject("fields_duplicate",
                            new BadRequestException("duplicate field: " + fieldId));
                }
                if (!allowedSet.contains(fieldId)) {
                    throw reject("field_not_allowed",
                            new BadRequestException("field is not allowed by this product: " + fieldId));
                }
                effectiveFields.add(fieldId);
            }
        }
        if (request.filters() != null) {
            for (FilterRequest filter : request.filters()) {
                if (filter == null || filter.fieldId() == null) {
                    throw reject("filter_field_not_allowed",
                            new BadRequestException("filters must contain fieldId"));
                }
                if (!allowedSet.contains(filter.fieldId())) {
                    throw reject("filter_field_not_allowed", new BadRequestException(
                            "filter field is not allowed by this product: " + filter.fieldId()));
                }
            }
        }
        if (request.sort() != null) {
            for (SortRequest sort : request.sort()) {
                if (sort == null || sort.fieldId() == null) {
                    throw reject("sort_field_not_allowed",
                            new BadRequestException("sort must contain fieldId"));
                }
                if (!allowedSet.contains(sort.fieldId())) {
                    throw reject("sort_field_not_allowed", new BadRequestException(
                            "sort field is not allowed by this product: " + sort.fieldId()));
                }
            }
        }

        Integer page = null;
        Integer size = null;
        if (!ignorePaging) {
            page = request.page() == null ? 1 : request.page();
            size = request.size() == null ? DEFAULT_PAGE_SIZE : request.size();
            try {
                PageResult.requireValidPage(page, size);
            } catch (BadRequestException exception) {
                throw reject("bad_request", exception);
            }
        }
        DatasetQueryRequest effective = new DatasetQueryRequest(
                List.copyOf(effectiveFields),
                request.filters(),
                request.sort(),
                page,
                size);
        int filterCount = request.filters() == null ? 0 : request.filters().size();
        int sortCount = request.sort() == null ? 0 : request.sort().size();
        return new Delivery(product, version, effective, effectiveFields.size(), filterCount, sortCount);
    }

    private void requireActiveGrant(ProductRepository.ProductRow product, String username, Instant now) {
        List<GrantRepository.GrantViewRow> grants =
                grantRepository.findForDelivery(product.id(), GRANT_SUBJECT_TYPE, username);
        for (GrantRepository.GrantViewRow grant : grants) {
            boolean active = "ACTIVE".equals(grant.status());
            boolean started = grant.startsAt() != null && !grant.startsAt().isAfter(now);
            boolean notExpired = grant.expiresAt() != null && grant.expiresAt().isAfter(now);
            if (active && started && notExpired) {
                return;
            }
        }
        // No usable grant: explain why using the most recent grant (the list is
        // ordered newest first). A user may hold several historical grants for
        // the same product after re-applying; the latest one determines the
        // message instead of letting an older revoked grant mask a newer expiry.
        if (grants.isEmpty()) {
            throw reject("no_grant",
                    new ForbiddenException("no active grant for product: " + product.code()));
        }
        GrantRepository.GrantViewRow latest = grants.get(0);
        if ("REVOKED".equals(latest.status())) {
            throw reject("grant_revoked",
                    new ForbiddenException("grant has been revoked for product: " + product.code()));
        }
        if (latest.expiresAt() != null && !latest.expiresAt().isAfter(now)) {
            throw reject("grant_expired",
                    new ForbiddenException("grant has expired for product: " + product.code()));
        }
        if (latest.startsAt() != null && latest.startsAt().isAfter(now)) {
            throw reject("grant_not_started",
                    new ForbiddenException("grant is not active yet for product: " + product.code()));
        }
        throw reject("no_grant",
                new ForbiddenException("no active grant for product: " + product.code()));
    }

    // ------------------------------------------------------------------
    // Audit helpers
    // ------------------------------------------------------------------

    private void recordSuccess(AuditContext context, String action, Delivery delivery, String extra) {
        ProductRepository.ProductRow product = delivery.product();
        String detail = "productId=" + product.id()
                + "; productCode=" + product.code()
                + "; versionNo=" + delivery.version().versionNo()
                + "; fields=" + delivery.fieldCount()
                + "; filters=" + delivery.filterCount()
                + "; sort=" + delivery.sortCount()
                + (extra == null || extra.isBlank() ? "" : "; " + extra);
        auditService.record(context.success(
                action, "product", product.id().toString(), MarketText.limit(detail, MAX_AUDIT_DETAIL)));
    }

    private void recordFailure(AuditContext context, String action, UUID productId, String reason) {
        String detail = MarketText.limit(
                "productId=" + productId + "; reason=" + reason, MAX_AUDIT_DETAIL);
        auditService.record(new AuditEvent(
                context.actor(),
                action,
                "product",
                productId == null ? null : productId.toString(),
                AuditResult.FAILED,
                context.requestId(),
                context.ip(),
                detail));
    }

    private static String engineCode(QueryException exception) {
        return "engine_" + exception.code().name().toLowerCase(Locale.ROOT);
    }

    private static String classCode(RuntimeException exception) {
        if (exception instanceof BadRequestException) {
            return "bad_request";
        }
        if (exception instanceof ForbiddenException) {
            return "forbidden";
        }
        if (exception instanceof ConflictException) {
            return "conflict";
        }
        if (exception instanceof NotFoundException) {
            return "not_found";
        }
        return "error";
    }

    private static AuditContext context(AuditContext context) {
        return context == null ? AuditContext.system("system") : context;
    }

    private static Rejected reject(String reason, RuntimeException cause) {
        return new Rejected(reason, cause);
    }

    /** Internal control-flow exception: a rejected delivery with a stable audit reason code. */
    private static final class Rejected extends RuntimeException {

        private final String reason;
        private final RuntimeException cause;

        private Rejected(String reason, RuntimeException cause) {
            super(reason, cause, false, false);
            this.reason = reason;
            this.cause = cause;
        }

        private String reason() {
            return reason;
        }

        private RuntimeException cause() {
            return cause;
        }
    }

    private record Delivery(
            ProductRepository.ProductRow product,
            ProductVersionRepository.VersionRow version,
            DatasetQueryRequest request,
            int fieldCount,
            int filterCount,
            int sortCount) {
    }
}
