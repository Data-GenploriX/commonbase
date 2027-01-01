package io.github.datagenplorix.commonbase.market.product;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.analytics.dataset.DatasetField;
import io.github.datagenplorix.commonbase.analytics.dataset.DatasetFieldRepository;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinition;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinitionLoader;
import io.github.datagenplorix.commonbase.analytics.query.DatasetFieldBinding;
import io.github.datagenplorix.commonbase.analytics.query.QueryBindings;
import io.github.datagenplorix.commonbase.market.common.MarketJson;
import io.github.datagenplorix.commonbase.market.common.MarketText;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.policy.PermissionDecision;
import io.github.datagenplorix.commonbase.system.policy.PermissionEvaluator;
import io.github.datagenplorix.commonbase.system.policy.PolicyEffect;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Data product lifecycle and catalog.
 *
 * <h2>State machine</h2>
 * <pre>
 * DRAFT --submit--> PENDING_REVIEW --approve--> PUBLISHED --offline--> OFFLINE
 *   ^                    |--reject--> DRAFT (no historical published version)
 *   |                    |--reject--> OFFLINE (has a historical published version)
 *   +--submit (from OFFLINE)--> PENDING_REVIEW
 * </pre>
 *
 * <p>Submitting creates an immutable version snapshot ({@code dataset_id},
 * {@code field_ids}, {@code delivery_mode}) and points
 * {@code pending_version_id} at it. Approval validates the snapshot against
 * the current dataset (must still be queryable and every field usable),
 * supersedes the previous published version and points
 * {@code published_version_id} at the new one. Rejection marks the version
 * REJECTED and clears the pending pointer; the product returns to DRAFT when
 * it has never been published or OFFLINE when a historical published version
 * exists. Offline keeps the published version snapshot and pointer so a
 * rejected resubmission returns to OFFLINE with the old snapshot intact.</p>
 *
 * <p>Each version also freezes its delivery binding in
 * {@code field_bindings} (see {@link FieldBindingSnapshot}): the base /
 * execution binding fingerprint plus, in product field order, each field's
 * identity/type, ordered physical source columns and resolved column names.
 * Approval revalidates the frozen binding against the current dataset and
 * fails closed (409) when the field mapping, physical source lineage or
 * model/wide-table execution binding/target changed since submit; the product
 * must be resubmitted and republished. Legacy snapshots without the current
 * envelope fail closed on approval, catalog and delivery.</p>
 *
 * <p>The editable definition lives in {@code mkt_product}; catalog and
 * delivery read only the published version snapshot. Product editing is
 * limited to DRAFT/OFFLINE. A reviewer may not review a product they created
 * or submitted (409). All state transitions lock the product row first.</p>
 *
 * <h2>Catalog field visibility</h2>
 * <p>Catalog views only expose products whose published version is PUBLISHED
 * and whose frozen field bindings still match the current dataset (including
 * usable columns); stale or legacy-snapshot entries are excluded from the
 * list/total and the detail endpoint answers 409 "resubmit and republish".
 * Allowed fields are evaluated for the current user with the QUERY data
 * policy ({@code allowedFields}/{@code fieldIds}); {@code exportAllowedFields}
 * is evaluated with the EXPORT action so FILE products can offer the right
 * fields. DENY fields are omitted and MASK fields are marked per action.
 * Management views return the full current-definition metadata without policy
 * filtering. This is metadata only: the query engine remains the authority
 * for row-level delivery (and evaluates EXPORT for FILE products).</p>
 */
@Service
public class ProductService {

    private static final int PRODUCT_ACTOR_LENGTH = 64;
    private static final int MAX_AUDIT_DETAIL = 1000;

    private final ProductRepository productRepository;
    private final ProductVersionRepository versionRepository;
    private final DatasetDefinitionLoader definitionLoader;
    private final DatasetFieldRepository datasetFieldRepository;
    private final PermissionEvaluator permissionEvaluator;
    private final AuditService auditService;

    public ProductService(
            ProductRepository productRepository,
            ProductVersionRepository versionRepository,
            DatasetDefinitionLoader definitionLoader,
            DatasetFieldRepository datasetFieldRepository,
            PermissionEvaluator permissionEvaluator,
            AuditService auditService) {
        this.productRepository = productRepository;
        this.versionRepository = versionRepository;
        this.definitionLoader = definitionLoader;
        this.datasetFieldRepository = datasetFieldRepository;
        this.permissionEvaluator = permissionEvaluator;
        this.auditService = auditService;
    }

    // ------------------------------------------------------------------
    // Management views
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public PageResult<ProductView> list(String keyword, String status, String category, int page, int size) {
        PageResult.requireValidPage(page, size);
        ProductStatus statusFilter = ProductStatus.parseFilter(status);
        String categoryFilter = blankToNull(category);
        long total = productRepository.count(keyword, statusFilter == null ? null : statusFilter.name(),
                categoryFilter, false);
        long offset = (long) (page - 1) * size;
        List<ProductView> items = new ArrayList<>();
        for (ProductRepository.ProductRow row : productRepository.findPage(
                keyword, statusFilter == null ? null : statusFilter.name(), categoryFilter, false, size, offset)) {
            items.add(toView(row));
        }
        return new PageResult<>(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public ProductDetailView get(UUID id) {
        return toDetail(requireProduct(id));
    }

    // ------------------------------------------------------------------
    // Mutations
    // ------------------------------------------------------------------

    @Transactional
    public ProductDetailView create(CreateProductRequest request, AuditContext rawContext) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        AuditContext context = context(rawContext);
        String actor = MarketText.actor(context.actor(), PRODUCT_ACTOR_LENGTH);
        Definition definition = validateRequest(
                request.code(),
                request.name(),
                request.description(),
                request.category(),
                request.tags(),
                request.datasetId(),
                request.fieldIds(),
                request.deliveryMode(),
                null);
        if (productRepository.existsByCode(definition.code())) {
            throw new ConflictException("product code already exists: " + definition.code());
        }
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        productRepository.insert(new ProductRepository.ProductRow(
                id,
                definition.code(),
                definition.name(),
                definition.description(),
                definition.category(),
                definition.tagsJson(),
                definition.datasetId(),
                definition.fieldIdsJson(),
                definition.deliveryMode().name(),
                ProductStatus.DRAFT.name(),
                null,
                null,
                actor,
                actor,
                now,
                now));
        auditService.record(context.success(
                "MKT_PRODUCT_CREATE",
                "product",
                id.toString(),
                limit("code=" + definition.code()
                        + "; name=" + definition.name()
                        + "; datasetId=" + definition.datasetId()
                        + "; fieldCount=" + definition.fieldIds().size()
                        + "; deliveryMode=" + definition.deliveryMode()
                        + "; status=DRAFT")));
        return toDetail(requireProduct(id));
    }

    @Transactional
    public ProductDetailView update(UUID id, UpdateProductRequest request, AuditContext rawContext) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        AuditContext context = context(rawContext);
        ProductRepository.ProductRow current = requireProductForUpdate(id);
        assertEditable(current);
        if (request.code() != null && !request.code().trim().isEmpty()
                && !request.code().trim().equals(current.code())) {
            throw new BadRequestException("code cannot be changed");
        }
        String actor = MarketText.actor(context.actor(), PRODUCT_ACTOR_LENGTH);
        Definition definition = validateRequest(
                current.code(),
                request.name(),
                request.description(),
                request.category(),
                request.tags(),
                request.datasetId(),
                request.fieldIds(),
                request.deliveryMode(),
                current);
        Instant now = Instant.now();
        int updated = productRepository.updateDefinition(
                id,
                definition.name(),
                definition.description(),
                definition.category(),
                definition.tagsJson(),
                definition.datasetId(),
                definition.fieldIdsJson(),
                definition.deliveryMode().name(),
                actor,
                now);
        if (updated != 1) {
            throw new ConflictException("product was modified concurrently; retry the request");
        }
        auditService.record(context.success(
                "MKT_PRODUCT_UPDATE",
                "product",
                id.toString(),
                limit("code=" + current.code()
                        + "; name=" + definition.name()
                        + "; datasetId=" + definition.datasetId()
                        + "; fieldCount=" + definition.fieldIds().size()
                        + "; deliveryMode=" + definition.deliveryMode())));
        return toDetail(requireProduct(id));
    }

    @Transactional
    public ProductDetailView submit(UUID id, AuditContext rawContext) {
        AuditContext context = context(rawContext);
        ProductRepository.ProductRow current = requireProductForUpdate(id);
        if (!ProductStatus.valueOf(current.status()).editable()) {
            throw new ConflictException(
                    "product can only be submitted from DRAFT or OFFLINE status (current: " + current.status() + ")");
        }
        String actor = MarketText.actor(context.actor(), PRODUCT_ACTOR_LENGTH);
        List<UUID> fieldIds = MarketJson.decodeUuidList(current.fieldIds());
        DeliveryMode deliveryMode = DeliveryMode.parseRequired(current.deliveryMode());
        DatasetDefinition definition = requireSnapshotDataset(current.datasetId(), current.code());
        validateSnapshotFields(definition, fieldIds, current.code());
        // Freeze the approved delivery scope: the resolved base/execution
        // binding plus, in product field order, each allowed field's alias,
        // governance source column, data type, ordered physical sources and
        // resolved column names. The snapshot is immutable and is what
        // delivery/catalog/approval compare against.
        String fieldBindings = FieldBindingSnapshot.encode(
                FieldBindingSnapshot.freeze(definition, fieldIds));

        Instant now = Instant.now();
        int versionNo = versionRepository.maxVersionNo(id) + 1;
        UUID versionId = UUID.randomUUID();
        versionRepository.insert(new ProductVersionRepository.VersionRow(
                versionId,
                id,
                versionNo,
                current.datasetId(),
                current.fieldIds(),
                fieldBindings,
                deliveryMode.name(),
                ProductVersionStatus.PENDING_REVIEW.name(),
                actor,
                now,
                null,
                null,
                null,
                now));
        int updated = productRepository.updateState(
                id,
                ProductStatus.PENDING_REVIEW.name(),
                versionId,
                current.publishedVersionId(),
                actor,
                now);
        if (updated != 1) {
            throw new ConflictException("product was modified concurrently; retry the request");
        }
        auditService.record(context.success(
                "MKT_PRODUCT_SUBMIT",
                "product",
                id.toString(),
                limit("code=" + current.code()
                        + "; versionId=" + versionId
                        + "; versionNo=" + versionNo
                        + "; datasetId=" + current.datasetId()
                        + "; fieldCount=" + fieldIds.size()
                        + "; deliveryMode=" + deliveryMode.name())));
        return toDetail(requireProduct(id));
    }

    @Transactional
    public ProductDetailView review(UUID id, ReviewProductRequest request, AuditContext rawContext) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        AuditContext context = context(rawContext);
        ProductRepository.ProductRow product = requireProductForUpdate(id);
        if (!ProductStatus.PENDING_REVIEW.name().equals(product.status())
                || product.pendingVersionId() == null) {
            throw new ConflictException("product is not pending review: " + id);
        }
        ProductVersionRepository.VersionRow version = versionRepository
                .findById(product.pendingVersionId())
                .orElseThrow(() -> new ConflictException(
                        "pending version not found for product: " + product.pendingVersionId()));
        if (!version.productId().equals(product.id())) {
            throw new ConflictException("pending version does not belong to product: " + version.id());
        }
        if (!ProductVersionStatus.PENDING_REVIEW.name().equals(version.status())) {
            throw new ConflictException("product version is not pending review: " + version.id());
        }
        String actor = context.actor() == null ? "system" : context.actor().trim();
        if (actor.equals(product.createdBy()) || actor.equals(version.submittedBy())) {
            throw new ConflictException("reviewer cannot review a product they created or submitted");
        }
        ReviewDecision decision = request.requireDecision();
        String comment = MarketText.optionalText(request.comment(), "comment", 1024);
        String storedActor = MarketText.actor(actor, PRODUCT_ACTOR_LENGTH);
        Instant now = Instant.now();

        if (decision == ReviewDecision.APPROVE) {
            List<UUID> fieldIds = MarketJson.decodeUuidList(version.fieldIds());
            DatasetDefinition definition = requireSnapshotDataset(version.datasetId(), product.code());
            // The reviewer approves the frozen bindings, not a mutable field
            // reference: if the dataset mapping changed since submit, publishing
            // must fail closed and the product has to be resubmitted.
            FieldBindingSnapshot.Check bindingCheck = FieldBindingSnapshot.check(
                    version.fieldBindings(), fieldIds, definition);
            if (!bindingCheck.valid()) {
                throw new ConflictException("product " + product.code()
                        + " cannot be published: " + bindingCheck.message());
            }
            validateSnapshotFields(definition, fieldIds, product.code());
            versionRepository.supersedePublished(product.id(), version.id());
            int published = versionRepository.markPublished(version.id(), storedActor, now, comment);
            if (published != 1) {
                throw new ConflictException("product version is not pending review: " + version.id());
            }
            int updated = productRepository.updateState(
                    id,
                    ProductStatus.PUBLISHED.name(),
                    null,
                    version.id(),
                    storedActor,
                    now);
            if (updated != 1) {
                throw new ConflictException("product was modified concurrently; retry the request");
            }
            auditService.record(context.success(
                    "MKT_PRODUCT_REVIEW",
                    "product",
                    id.toString(),
                    limit("code=" + product.code()
                            + "; versionId=" + version.id()
                            + "; versionNo=" + version.versionNo()
                            + "; decision=APPROVE"
                            + commentDetail(comment)
                            + "; publishedVersionId=" + version.id())));
        } else {
            int rejected = versionRepository.markRejected(version.id(), storedActor, now, comment);
            if (rejected != 1) {
                throw new ConflictException("product version is not pending review: " + version.id());
            }
            // No historical published version -> back to DRAFT; otherwise OFFLINE
            // while keeping the historical published version and pointer.
            ProductStatus nextStatus = product.publishedVersionId() != null
                    ? ProductStatus.OFFLINE
                    : ProductStatus.DRAFT;
            int updated = productRepository.updateState(
                    id,
                    nextStatus.name(),
                    null,
                    product.publishedVersionId(),
                    storedActor,
                    now);
            if (updated != 1) {
                throw new ConflictException("product was modified concurrently; retry the request");
            }
            auditService.record(context.success(
                    "MKT_PRODUCT_REVIEW",
                    "product",
                    id.toString(),
                    limit("code=" + product.code()
                            + "; versionId=" + version.id()
                            + "; versionNo=" + version.versionNo()
                            + "; decision=REJECT"
                            + commentDetail(comment)
                            + "; status=" + nextStatus.name())));
        }
        return toDetail(requireProduct(id));
    }

    @Transactional
    public ProductDetailView offline(UUID id, AuditContext rawContext) {
        AuditContext context = context(rawContext);
        ProductRepository.ProductRow product = requireProductForUpdate(id);
        if (!ProductStatus.PUBLISHED.name().equals(product.status())) {
            throw new ConflictException(
                    "product can only be taken offline from PUBLISHED status (current: " + product.status() + ")");
        }
        if (product.publishedVersionId() == null) {
            throw new ConflictException("product has no published version: " + id);
        }
        String actor = MarketText.actor(context.actor(), PRODUCT_ACTOR_LENGTH);
        Instant now = Instant.now();
        int updated = productRepository.updateState(
                id,
                ProductStatus.OFFLINE.name(),
                null,
                product.publishedVersionId(),
                actor,
                now);
        if (updated != 1) {
            throw new ConflictException("product was modified concurrently; retry the request");
        }
        auditService.record(context.success(
                "MKT_PRODUCT_OFFLINE",
                "product",
                id.toString(),
                limit("code=" + product.code()
                        + "; publishedVersionId=" + product.publishedVersionId()
                        + "; status=OFFLINE")));
        return toDetail(requireProduct(id));
    }

    // ------------------------------------------------------------------
    // Catalog
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public PageResult<ProductCatalogView> catalog(
            String keyword, String category, int page, int size, String username) {
        PageResult.requireValidPage(page, size);
        String categoryFilter = blankToNull(category);
        // Catalog availability depends on the frozen binding snapshot matching
        // the current dataset mapping, which SQL alone cannot decide. Resolve
        // the matching published products first, exclude unavailable entries,
        // and only then compute total/slice so pagination and total always agree
        // with the items that are actually exposed.
        List<ProductCatalogView> available = new ArrayList<>();
        for (ProductRepository.ProductRow row : productRepository.findAllPublished(keyword, categoryFilter)) {
            CatalogResolution resolution = resolveCatalog(row, username);
            if (resolution.available()) {
                available.add(resolution.view());
            }
        }
        long total = available.size();
        long offset = (long) (page - 1) * size;
        List<ProductCatalogView> items;
        if (offset >= available.size()) {
            items = List.of();
        } else {
            int from = (int) offset;
            int to = (int) Math.min((long) from + size, available.size());
            items = List.copyOf(available.subList(from, to));
        }
        return new PageResult<>(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public ProductCatalogDetailView catalogDetail(UUID id, String username) {
        ProductRepository.ProductRow row = requireProduct(id);
        if (!ProductStatus.PUBLISHED.name().equals(row.status()) || row.publishedVersionId() == null) {
            // Draft/pending/offline products are not part of the catalog; do not
            // reveal their existence through the consumer endpoint.
            throw new NotFoundException("product not found: " + id);
        }
        CatalogResolution resolution = resolveCatalog(row, username);
        if (!resolution.available()) {
            // A PUBLISHED product whose frozen bindings no longer match the
            // dataset (or whose legacy version has no binding snapshot) is
            // explicitly unavailable instead of being shown with a changed
            // mapping; republishing a new version restores it.
            throw new ConflictException("product catalog entry is unavailable: " + resolution.reason());
        }
        ProductCatalogView view = resolution.view();
        return new ProductCatalogDetailView(
                view.id(),
                view.code(),
                view.name(),
                view.description(),
                view.category(),
                view.tags(),
                view.datasetId(),
                view.datasetCode(),
                view.datasetName(),
                view.deliveryMode(),
                view.status(),
                view.publishedVersionId(),
                view.versionNo(),
                view.fieldIds(),
                view.allowedFields(),
                view.exportAllowedFields(),
                view.updatedAt());
    }

    // ------------------------------------------------------------------
    // View mapping
    // ------------------------------------------------------------------

    private ProductView toView(ProductRepository.ProductRow row) {
        List<ProductVersionRepository.VersionRow> versions = versionRepository.findByProductId(row.id());
        ProductVersionRepository.VersionRow latest = versions.isEmpty() ? null : versions.get(0);
        ProductVersionRepository.VersionRow published = publishedVersion(row, versions);
        List<UUID> fieldIds = MarketJson.decodeUuidList(row.fieldIds());
        AllowedResolution allowed = resolveManagementFields(row.datasetId(), fieldIds);
        return new ProductView(
                row.id(),
                row.code(),
                row.name(),
                row.description(),
                row.category(),
                MarketJson.decodeStringList(row.tags()),
                row.datasetId(),
                allowed.datasetCode(),
                allowed.datasetName(),
                fieldIds,
                allowed.allowedFields(),
                row.deliveryMode(),
                row.status(),
                row.pendingVersionId(),
                row.publishedVersionId(),
                latest == null ? 0 : latest.versionNo(),
                latest == null ? null : latest.status(),
                published == null ? null : published.versionNo(),
                row.createdBy(),
                row.updatedBy(),
                row.createdAt(),
                row.updatedAt());
    }

    private ProductDetailView toDetail(ProductRepository.ProductRow row) {
        ProductView view = toView(row);
        List<ProductVersionView> versions = new ArrayList<>();
        for (ProductVersionRepository.VersionRow version : versionRepository.findByProductId(row.id())) {
            versions.add(new ProductVersionView(
                    version.id(),
                    version.versionNo(),
                    version.datasetId(),
                    MarketJson.decodeUuidList(version.fieldIds()),
                    version.deliveryMode(),
                    version.status(),
                    version.submittedBy(),
                    version.submittedAt(),
                    version.reviewedBy(),
                    version.reviewedAt(),
                    version.reviewComment(),
                    version.createdAt()));
        }
        return new ProductDetailView(
                view.id(),
                view.code(),
                view.name(),
                view.description(),
                view.category(),
                view.tags(),
                view.datasetId(),
                view.datasetCode(),
                view.datasetName(),
                view.fieldIds(),
                view.allowedFields(),
                view.deliveryMode(),
                view.status(),
                view.pendingVersionId(),
                view.publishedVersionId(),
                view.latestVersionNo(),
                view.latestVersionStatus(),
                view.publishedVersionNo(),
                view.createdBy(),
                view.updatedBy(),
                view.createdAt(),
                view.updatedAt(),
                List.copyOf(versions));
    }

    /**
     * Resolves the catalog view of a PUBLISHED product from its published
     * version snapshot. The entry is available only when:
     * <ul>
     *   <li>the published version pointer resolves to a PUBLISHED version of
     *       this product;</li>
     *   <li>the dataset is currently queryable for delivery: enabled dataset,
     *       executable/enabled/active base asset and enabled data source
     *       (the same checks/reasons as {@code requireQueryable});</li>
     *   <li>the version has a non-empty, well-formed binding snapshot whose
     *       field IDs and order match {@code field_ids};</li>
     *   <li>the frozen base/execution binding fingerprint still matches the
     *       current resolved model/wide-table execution source, definition SQL,
     *       target and materialized asset;</li>
     *   <li>every frozen field still exists in the dataset with the same alias,
     *       source column ID, data type, ordered physical source columns and
     *       resolved column names, and is usable (active column / physical
     *       source path).</li>
     * </ul>
     *
     * <p>Field name and data type come from the frozen snapshot; only the
     * description is read from the current dataset field. {@code allowedFields}
     * / {@code fieldIds} are evaluated with the QUERY action and
     * {@code exportAllowedFields} with the EXPORT action on the current
     * (matching) field path, so column data policies stay authoritative.</p>
     */
    private CatalogResolution resolveCatalog(ProductRepository.ProductRow row, String username) {
        ProductVersionRepository.VersionRow version = versionRepository
                .findById(row.publishedVersionId())
                .orElse(null);
        if (version == null || !version.productId().equals(row.id())) {
            return CatalogResolution.unavailable("published version snapshot is missing");
        }
        if (!ProductVersionStatus.PUBLISHED.name().equals(version.status())) {
            return CatalogResolution.unavailable("published version is not in PUBLISHED state");
        }
        DatasetDefinitionLoader.Queryability queryability =
                definitionLoader.resolveQueryable(version.datasetId());
        if (!queryability.available()) {
            return CatalogResolution.unavailable(queryability.reason());
        }
        DatasetDefinition definition = queryability.definition();
        Map<UUID, DatasetField> datasetFields = new LinkedHashMap<>();
        for (DatasetField field : datasetFieldRepository
                .findByDatasetIdOrderByOrdinalPositionAscNameAsc(version.datasetId())) {
            datasetFields.put(field.getId(), field);
        }
        List<UUID> fieldIds = MarketJson.decodeUuidList(version.fieldIds());
        FieldBindingSnapshot.Check bindingCheck = FieldBindingSnapshot.check(
                version.fieldBindings(), fieldIds, definition);
        if (!bindingCheck.valid()) {
            return CatalogResolution.unavailable(bindingCheck.message());
        }
        for (FieldBindingSnapshot snapshot : bindingCheck.bindings()) {
            DatasetFieldBinding current = definition.fieldsById().get(snapshot.fieldId());
            try {
                QueryBindings.requireUsableColumn(current);
                QueryBindings.binding(definition, current, null);
            } catch (ConflictException exception) {
                return CatalogResolution.unavailable(exception.getMessage());
            }
        }
        String user = username == null || username.isBlank() ? "anonymous" : username;
        List<AllowedFieldView> queryFields = evaluatedCatalogFields(
                bindingCheck.bindings(), definition, datasetFields, user, "QUERY");
        List<AllowedFieldView> exportFields = evaluatedCatalogFields(
                bindingCheck.bindings(), definition, datasetFields, user, "EXPORT");
        ProductCatalogView view = new ProductCatalogView(
                row.id(),
                row.code(),
                row.name(),
                row.description(),
                row.category(),
                MarketJson.decodeStringList(row.tags()),
                version.datasetId(),
                definition.code(),
                definition.name(),
                version.deliveryMode(),
                row.status(),
                version.id(),
                version.versionNo(),
                queryFields.stream().map(AllowedFieldView::fieldId).toList(),
                queryFields,
                exportFields,
                row.updatedAt());
        return CatalogResolution.available(view);
    }

    /**
     * Evaluates one catalog field list for the given data-policy action
     * ({@code QUERY} for {@code allowedFields}, {@code EXPORT} for
     * {@code exportAllowedFields}). DENY fields are omitted; MASK fields are
     * marked with the action's mask type. Field name/data type come from the
     * frozen version snapshot, description from the current dataset field.
     */
    private List<AllowedFieldView> evaluatedCatalogFields(
            List<FieldBindingSnapshot> bindings,
            DatasetDefinition definition,
            Map<UUID, DatasetField> datasetFields,
            String username,
            String action) {
        List<AllowedFieldView> fields = new ArrayList<>();
        for (FieldBindingSnapshot snapshot : bindings) {
            DatasetFieldBinding current = definition.fieldsById().get(snapshot.fieldId());
            if (current == null) {
                continue;
            }
            PermissionDecision decision = permissionEvaluator.evaluate(
                    username, action, QueryBindings.columnPath(definition, current));
            if (decision.effect() == PolicyEffect.DENY) {
                continue;
            }
            boolean masked = decision.effect() == PolicyEffect.MASK;
            String maskType = masked && decision.maskType() != null ? decision.maskType().name() : null;
            DatasetField field = datasetFields.get(snapshot.fieldId());
            fields.add(new AllowedFieldView(
                    snapshot.fieldId(),
                    snapshot.fieldName(),
                    snapshot.dataType(),
                    field == null ? null : field.getDescription(),
                    masked,
                    maskType));
        }
        return List.copyOf(fields);
    }

    private static ProductVersionRepository.VersionRow publishedVersion(
            ProductRepository.ProductRow row, List<ProductVersionRepository.VersionRow> versions) {
        if (row.publishedVersionId() == null) {
            return null;
        }
        for (ProductVersionRepository.VersionRow version : versions) {
            if (version.id().equals(row.publishedVersionId())) {
                return version;
            }
        }
        return null;
    }

    /**
     * Resolves the management-view allowed-field metadata from the current
     * definition ({@code mkt_product.field_ids}) in order. Management views
     * return the full metadata and never filter by data policy; a broken
     * dataset binding only empties the metadata (the product list/detail stays
     * usable for reconfiguration). Catalog views use the frozen version
     * snapshot through {@link #resolveCatalog} instead.
     */
    private AllowedResolution resolveManagementFields(UUID datasetId, List<UUID> fieldIds) {
        DatasetDefinition definition;
        Map<UUID, DatasetField> datasetFields;
        try {
            definition = definitionLoader.load(datasetId);
            datasetFields = new LinkedHashMap<>();
            for (DatasetField field : datasetFieldRepository
                    .findByDatasetIdOrderByOrdinalPositionAscNameAsc(datasetId)) {
                datasetFields.put(field.getId(), field);
            }
        } catch (NotFoundException | ConflictException exception) {
            return new AllowedResolution(List.copyOf(fieldIds), List.of(), null, null);
        }
        List<AllowedFieldView> allowed = new ArrayList<>();
        List<UUID> visibleIds = new ArrayList<>();
        for (UUID fieldId : fieldIds) {
            DatasetFieldBinding binding = definition.fieldsById().get(fieldId);
            if (binding == null) {
                continue;
            }
            DatasetField field = datasetFields.get(fieldId);
            String description = field == null ? null : field.getDescription();
            String dataType = field == null || field.getDataType() == null || field.getDataType().isBlank()
                    ? binding.fieldDataType()
                    : field.getDataType();
            allowed.add(new AllowedFieldView(fieldId, binding.name(), dataType, description, false, null));
            visibleIds.add(fieldId);
        }
        return new AllowedResolution(
                List.copyOf(visibleIds),
                List.copyOf(allowed),
                definition.code(),
                definition.name());
    }

    // ------------------------------------------------------------------
    // Validation / helpers
    // ------------------------------------------------------------------

    /**
     * Validates the request definition and resolves it against the bound
     * dataset. Dataset existence/queryability and field membership are checked
     * here so create/update never store an unqueryable definition.
     */
    private Definition validateRequest(
            String rawCode,
            String rawName,
            String rawDescription,
            String rawCategory,
            List<String> rawTags,
            UUID datasetId,
            List<UUID> rawFieldIds,
            String rawDeliveryMode,
            ProductRepository.ProductRow current) {
        String code = current != null ? current.code() : MarketText.requireCode(rawCode);
        String name = MarketText.requireText(rawName, "name", 256);
        String description = MarketText.optionalText(rawDescription, "description", 1024);
        String category = MarketText.optionalText(rawCategory, "category", 128);
        List<String> tags = MarketText.normalizeTags(rawTags);
        String tagsJson = MarketJson.encodeStringList(tags);
        if (tagsJson.length() > 512) {
            throw new BadRequestException("tags are too long: serialized length must be at most 512 characters");
        }
        if (datasetId == null) {
            throw new BadRequestException("datasetId is required");
        }
        List<UUID> fieldIds = MarketText.requireFieldIds(rawFieldIds);
        DeliveryMode deliveryMode = DeliveryMode.parseRequired(rawDeliveryMode);
        DatasetDefinition definition;
        try {
            definition = definitionLoader.requireQueryable(datasetId);
        } catch (NotFoundException exception) {
            throw new BadRequestException("unknown datasetId: " + datasetId);
        }
        validateRequestFields(definition, fieldIds);
        return new Definition(
                code,
                name,
                description,
                category,
                tags,
                tagsJson,
                datasetId,
                fieldIds,
                MarketJson.encodeUuidList(fieldIds),
                deliveryMode);
    }

    private void validateRequestFields(DatasetDefinition definition, List<UUID> fieldIds) {
        for (UUID fieldId : fieldIds) {
            DatasetFieldBinding field = definition.fieldsById().get(fieldId);
            if (field == null) {
                throw new BadRequestException("field does not belong to dataset: " + fieldId);
            }
            try {
                QueryBindings.requireUsableColumn(field);
                QueryBindings.binding(definition, field, null);
            } catch (ConflictException exception) {
                throw new BadRequestException(exception.getMessage());
            }
        }
    }

    /**
     * Re-validates a stored definition at submit/approve time. Failures are
     * conflicts (409) because they are not caused by the current request body.
     */
    private DatasetDefinition requireSnapshotDataset(UUID datasetId, String productCode) {
        try {
            return definitionLoader.requireQueryable(datasetId);
        } catch (NotFoundException exception) {
            throw new ConflictException("dataset of product " + productCode + " was not found: " + datasetId);
        }
    }

    private void validateSnapshotFields(DatasetDefinition definition, List<UUID> fieldIds, String productCode) {
        if (fieldIds.isEmpty()) {
            throw new ConflictException("product " + productCode + " has no allowed fields");
        }
        for (UUID fieldId : fieldIds) {
            DatasetFieldBinding field = definition.fieldsById().get(fieldId);
            if (field == null) {
                throw new ConflictException("product " + productCode
                        + " references a field that no longer belongs to dataset " + definition.datasetId()
                        + ": " + fieldId);
            }
            QueryBindings.requireUsableColumn(field);
            QueryBindings.binding(definition, field, null);
        }
    }

    private void assertEditable(ProductRepository.ProductRow row) {
        if (!ProductStatus.valueOf(row.status()).editable()) {
            throw new ConflictException("product can only be edited in DRAFT or OFFLINE status (current: "
                    + row.status() + ")");
        }
    }

    private ProductRepository.ProductRow requireProduct(UUID id) {
        if (id == null) {
            throw new BadRequestException("product id is required");
        }
        return productRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("product not found: " + id));
    }

    private ProductRepository.ProductRow requireProductForUpdate(UUID id) {
        if (id == null) {
            throw new BadRequestException("product id is required");
        }
        return productRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("product not found: " + id));
    }

    private static AuditContext context(AuditContext context) {
        return context == null ? AuditContext.system("system") : context;
    }

    private static String blankToNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw.trim();
    }

    private static String commentDetail(String comment) {
        return comment == null ? "" : "; comment=" + comment;
    }

    private static String limit(String detail) {
        return MarketText.limit(detail, MAX_AUDIT_DETAIL);
    }

    private record Definition(
            String code,
            String name,
            String description,
            String category,
            List<String> tags,
            String tagsJson,
            UUID datasetId,
            List<UUID> fieldIds,
            String fieldIdsJson,
            DeliveryMode deliveryMode) {
    }

    private record AllowedResolution(
            List<UUID> fieldIds,
            List<AllowedFieldView> allowedFields,
            String datasetCode,
            String datasetName) {
    }

    /**
     * Catalog resolution result: either an available view, or an unavailable
     * entry with a safe reason (never physical column names or data values).
     */
    private record CatalogResolution(boolean available, ProductCatalogView view, String reason) {

        private static CatalogResolution available(ProductCatalogView view) {
            return new CatalogResolution(true, view, null);
        }

        private static CatalogResolution unavailable(String reason) {
            return new CatalogResolution(false, null, reason);
        }
    }
}
