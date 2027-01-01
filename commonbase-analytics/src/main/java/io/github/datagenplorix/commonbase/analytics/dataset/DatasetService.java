package io.github.datagenplorix.commonbase.analytics.dataset;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.analytics.common.AnalyticsText;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinition;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinitionLoader;
import io.github.datagenplorix.commonbase.analytics.query.DatasetFieldBinding;
import io.github.datagenplorix.commonbase.analytics.query.PhysicalColumnRef;
import io.github.datagenplorix.commonbase.analytics.query.QueryBindings;
import io.github.datagenplorix.commonbase.analytics.template.QueryTemplateRepository;
import io.github.datagenplorix.commonbase.governance.catalog.AssetDetailView;
import io.github.datagenplorix.commonbase.governance.catalog.CatalogService;
import io.github.datagenplorix.commonbase.governance.catalog.ColumnView;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.policy.PermissionDecision;
import io.github.datagenplorix.commonbase.system.policy.PermissionEvaluator;
import io.github.datagenplorix.commonbase.system.policy.PolicyEffect;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.ForbiddenException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Dataset CRUD and field management.
 *
 * <p>A dataset is bound to one executable governance asset: a physical
 * table/view, a logical model with an execution data source and read-only
 * definition SQL (Phase 7), or a wide table with a successful materialization
 * (Phase 7). Unbound models and unmaterialized wide tables are rejected with
 * 400 and an explanation. Fields map governance columns one-to-one with a
 * display alias; no computed expressions exist.</p>
 *
 * <p>Field UUIDs are stable across updates. Deleting a field (or the dataset)
 * that a Cube references is rejected with 409. Dataset detail filters fields
 * for the current user with the QUERY action; the actual query/export
 * permission evaluation and masking stay in the query engine.</p>
 *
 * <p>Write-side data-policy guards (Phase 6A hardening):</p>
 * <ul>
 *   <li>Field synchronization is rejected with 409 when the current user has
 *       a QUERY DENY on any existing field (the full
 *       {@code [DATASET, TABLE, COLUMN]} path), so hidden fields can never be
 *       deleted or rewritten by a user who cannot see them; metadata
 *       (name/description/enabled) remains updatable.</li>
 *   <li>Every physical column referenced by a create/update request is
 *       evaluated for the current user on the {@code [TABLE, COLUMN]} path
 *       (no DATASET segment); a DENY rejects the request with 403. A
 *       DATASET-level policy is dataset-scoped and cannot protect a dataset
 *       that a user with {@code analytics:dataset:create} is creating;
 *       administrative protection for dataset builders must use TABLE or
 *       COLUMN policies.</li>
 *   <li>The {@code sourceColumnId} of a Cube-referenced field is immutable
 *       (409); renaming the field or changing its description stays allowed.</li>
 *   <li>Field aliases are limited to 63 UTF-8 bytes so the generated result
 *       column label fits every supported source identifier limit.</li>
 * </ul>
 */
@Service
public class DatasetService {

    private static final Pattern CODE_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*");
    private static final int MAX_FIELDS = 200;
    private static final int MAX_FIELD_ALIAS_BYTES = 63;
    private static final int MAX_AUDIT_DETAIL_LENGTH = 1000;

    private final DatasetRepository datasetRepository;
    private final DatasetFieldRepository fieldRepository;
    private final QueryTemplateRepository templateRepository;
    private final CatalogService catalogService;
    private final DatasetDefinitionLoader definitionLoader;
    private final PermissionEvaluator permissionEvaluator;
    private final AuditService auditService;
    private final JdbcTemplate jdbcTemplate;

    public DatasetService(
            DatasetRepository datasetRepository,
            DatasetFieldRepository fieldRepository,
            QueryTemplateRepository templateRepository,
            CatalogService catalogService,
            DatasetDefinitionLoader definitionLoader,
            PermissionEvaluator permissionEvaluator,
            AuditService auditService,
            JdbcTemplate jdbcTemplate) {
        this.datasetRepository = datasetRepository;
        this.fieldRepository = fieldRepository;
        this.templateRepository = templateRepository;
        this.catalogService = catalogService;
        this.definitionLoader = definitionLoader;
        this.permissionEvaluator = permissionEvaluator;
        this.auditService = auditService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public PageResult<DatasetView> list(String keyword, Boolean enabled, int page, int size) {
        PageResult.requireValidPage(page, size);
        String trimmedKeyword = keyword == null ? "" : keyword.trim();
        Specification<Dataset> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (!trimmedKeyword.isEmpty()) {
                String pattern = "%" + escapeLike(trimmedKeyword.toLowerCase(Locale.ROOT)) + "%";
                predicates.add(builder.or(
                        builder.like(builder.lower(root.get("code")), pattern, '\\'),
                        builder.like(builder.lower(root.get("name")), pattern, '\\'),
                        builder.like(builder.lower(root.get("description")), pattern, '\\')));
            }
            if (enabled != null) {
                predicates.add(builder.equal(root.get("enabled"), enabled));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        Page<Dataset> result = datasetRepository.findAll(
                specification,
                PageRequest.of(page - 1, size, Sort.by(Sort.Order.asc("code"), Sort.Order.asc("id"))));
        List<DatasetView> items = new ArrayList<>();
        for (Dataset dataset : result.getContent()) {
            AssetDetailView asset = catalogService.get(dataset.getAssetId());
            long fieldCount = fieldRepository.countByDatasetId(dataset.getId());
            // Model/wide-table datasets resolve their execution source
            // dynamically from the base asset (current execution binding or
            // current materialized physical asset), so the list reports the
            // current source rather than the source captured at creation.
            Long effectiveSourceId = dataset.getSourceId();
            String sourceName = asset.sourceName();
            if (sourceName == null) {
                DatasetDefinitionLoader.EffectiveSource effective =
                        definitionLoader.effectiveSource(dataset.getAssetId());
                if (effective != null) {
                    if (effective.sourceId() != null) {
                        effectiveSourceId = effective.sourceId();
                    }
                    if (effective.sourceName() != null) {
                        sourceName = effective.sourceName();
                    }
                }
                if (sourceName == null) {
                    sourceName = definitionLoader.sourceName(effectiveSourceId);
                }
            }
            items.add(new DatasetView(
                    dataset.getId(),
                    dataset.getCode(),
                    dataset.getName(),
                    dataset.getDescription(),
                    dataset.getAssetId(),
                    asset.code(),
                    asset.name(),
                    asset.assetType(),
                    effectiveSourceId,
                    sourceName,
                    dataset.isEnabled(),
                    fieldCount,
                    dataset.getCreatedAt(),
                    dataset.getUpdatedAt()));
        }
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    /**
     * Dataset detail for the current user. Fields denied by a QUERY data
     * policy are not returned; masked fields carry {@code masked=true} and the
     * mask type.
     */
    @Transactional(readOnly = true)
    public DatasetDetailView get(UUID id, String username) {
        Dataset dataset = requireDataset(id);
        DatasetDefinition definition = definitionLoader.load(id);
        List<DatasetField> fields = fieldRepository.findByDatasetIdOrderByOrdinalPositionAscNameAsc(id);
        String user = username == null || username.isBlank() ? "anonymous" : username;
        List<DatasetFieldView> views = new ArrayList<>();
        for (DatasetField field : fields) {
            DatasetFieldBinding binding = definition.fieldsById().get(field.getId());
            if (binding == null) {
                continue;
            }
            PermissionDecision decision = permissionEvaluator.evaluate(
                    user, "QUERY", QueryBindings.columnPath(definition, binding));
            if (decision.effect() == PolicyEffect.DENY) {
                continue;
            }
            boolean masked = decision.effect() == PolicyEffect.MASK;
            views.add(new DatasetFieldView(
                    field.getId(),
                    field.getName(),
                    field.getDescription(),
                    field.getDataType(),
                    field.getSourceColumnId(),
                    binding.sourceColumnName(),
                    binding.sourceColumnPhysicalName(),
                    field.getOrdinalPosition(),
                    masked,
                    masked ? decision.maskType().name() : null,
                    field.getCreatedAt(),
                    field.getUpdatedAt()));
        }
        return new DatasetDetailView(
                dataset.getId(),
                dataset.getCode(),
                dataset.getName(),
                dataset.getDescription(),
                dataset.getAssetId(),
                definition.assetCode(),
                definition.assetName(),
                definition.assetType(),
                definition.sourceId(),
                definition.sourceName(),
                dataset.isEnabled(),
                fields.size(),
                dataset.getCreatedAt(),
                dataset.getUpdatedAt(),
                views);
    }

    @Transactional
    public DatasetDetailView create(CreateDatasetRequest request, AuditContext context) {
        return create(request, context == null ? null : context.actor(), context);
    }

    /**
     * Create overload used by the controller with the authenticated username
     * (the audit context carries the same principal). The username is needed
     * for the TABLE/COLUMN data-policy DENY guard on the requested physical
     * columns.
     */
    @Transactional
    public DatasetDetailView create(
            CreateDatasetRequest request, String username, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String requester = effectiveUsername(username, context);
        String code = AnalyticsText.requireText(request.code(), "code", 128);
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new BadRequestException(
                    "code must start with a letter or digit and contain only letters, digits, '.', '_' or '-'");
        }
        String name = AnalyticsText.requireText(request.name(), "name", 256);
        String description = AnalyticsText.optionalText(request.description(), "description", 1024);
        if (request.assetId() == null) {
            throw new BadRequestException("assetId is required");
        }
        boolean enabled = request.enabled() == null || request.enabled();
        BaseAsset base = requireBaseAsset(request.assetId(), true);
        if (datasetRepository.existsByCode(code)) {
            throw new ConflictException("dataset code already exists: " + code);
        }
        List<FieldDraft> drafts = createFieldDrafts(request.fields(), base);
        assertTargetColumnsAllowed(base, requester, draftColumns(drafts));
        String actor = AnalyticsText.actor(requester, 64);
        UUID id = UUID.randomUUID();
        Dataset dataset = new Dataset(
                id, code, name, description, request.assetId(), base.sourceId(), enabled, actor);
        datasetRepository.save(dataset);
        for (FieldDraft draft : drafts) {
            fieldRepository.save(new DatasetField(
                    draft.id(),
                    id,
                    draft.sourceColumnId(),
                    draft.name(),
                    draft.dataType(),
                    draft.description(),
                    draft.ordinalPosition()));
        }
        fieldRepository.flush();
        datasetRepository.flush();
        auditService.record(context.success(
                "ANA_DATASET_CREATE",
                "dataset",
                id.toString(),
                createAuditDetail(code, name, request.assetId(), drafts.size(), additionsOf(drafts))));
        return get(id, requester);
    }

    @Transactional
    public DatasetDetailView update(UUID id, UpdateDatasetRequest request, AuditContext context) {
        return update(id, request, context == null ? null : context.actor(), context);
    }

    /**
     * Update overload used by the controller with the authenticated username.
     * Metadata-only updates (name/description/enabled) never evaluate field
     * policies; any request containing {@code fields} is checked for hidden
     * existing fields and denied target columns before anything is modified.
     */
    @Transactional
    public DatasetDetailView update(
            UUID id, UpdateDatasetRequest request, String username, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String requester = effectiveUsername(username, context);
        Dataset dataset = requireDatasetForUpdate(id);
        if (request.name() != null) {
            dataset.setName(AnalyticsText.requireText(request.name(), "name", 256));
        }
        if (request.description() != null) {
            dataset.setDescription(AnalyticsText.optionalText(request.description(), "description", 1024));
        }
        if (request.enabled() != null) {
            dataset.setEnabled(request.enabled());
        }
        FieldChanges changes = FieldChanges.empty();
        if (request.fields() != null) {
            if (request.fields().isEmpty()) {
                throw new BadRequestException("fields must not be empty");
            }
            BaseAsset base = requireBaseAsset(dataset.getAssetId(), false);
            DatasetDefinition definition = definitionLoader.load(id);
            assertFieldsSyncAllowed(definition, requester);
            changes = syncFields(dataset, request.fields(), base, requester);
        }
        String actor = AnalyticsText.actor(requester, 64);
        dataset.setUpdatedBy(actor);
        dataset.setUpdatedAt(Instant.now());
        datasetRepository.saveAndFlush(dataset);
        long fieldCount = fieldRepository.countByDatasetId(id);
        auditService.record(context.success(
                "ANA_DATASET_UPDATE",
                "dataset",
                id.toString(),
                updateAuditDetail(dataset, fieldCount, changes)));
        return get(id, requester);
    }

    @Transactional
    public void delete(UUID id, AuditContext context) {
        Dataset dataset = requireDatasetForUpdate(id);
        String cubeCode = cubeUsingDataset(id);
        if (cubeCode != null) {
            throw new ConflictException(
                    "dataset is referenced by cube " + cubeCode + " and cannot be deleted");
        }
        List<DatasetField> fields = fieldRepository.findByDatasetIdOrderByOrdinalPositionAscNameAsc(id);
        for (DatasetField field : fields) {
            if (fieldReferencedByCube(field.getId())) {
                throw new ConflictException(
                        "field is referenced by a cube and cannot be deleted: " + field.getName());
            }
        }
        long templateCount = templateRepository.countByDatasetId(id);
        templateRepository.deleteByDatasetId(id);
        for (DatasetField field : fields) {
            fieldRepository.delete(field);
        }
        fieldRepository.flush();
        datasetRepository.delete(dataset);
        datasetRepository.flush();
        auditService.record(context.success(
                "ANA_DATASET_DELETE",
                "dataset",
                id.toString(),
                "code=" + dataset.getCode() + "; name=" + dataset.getName()
                        + "; templateCount=" + templateCount + "; fieldCount=" + fields.size()));
    }

    // ------------------------------------------------------------------
    // Field management
    // ------------------------------------------------------------------

    private List<FieldDraft> createFieldDrafts(List<DatasetFieldRequest> requests, BaseAsset base) {
        if (requests == null || requests.isEmpty()) {
            throw new BadRequestException("fields is required and must not be empty");
        }
        if (requests.size() > MAX_FIELDS) {
            throw new BadRequestException("fields must contain at most " + MAX_FIELDS + " entries");
        }
        List<FieldDraft> drafts = new ArrayList<>(requests.size());
        Set<String> names = new LinkedHashSet<>();
        int ordinal = 0;
        for (DatasetFieldRequest request : requests) {
            if (request == null) {
                throw new BadRequestException("fields must not contain null");
            }
            if (request.id() != null) {
                throw new BadRequestException("field id is not allowed when creating a dataset");
            }
            String fieldName = AnalyticsText.requireIdentifier(
                    request.name(), "field name", MAX_FIELD_ALIAS_BYTES);
            requireUniqueName(names, fieldName);
            if (request.sourceColumnId() == null) {
                throw new BadRequestException("sourceColumnId is required for field: " + fieldName);
            }
            ColumnView column = requireColumn(base, request.sourceColumnId());
            String dataType = request.dataType() == null || request.dataType().isBlank()
                    ? AnalyticsText.truncate(column.dataType(), 128)
                    : AnalyticsText.requireText(request.dataType(), "dataType", 128);
            String fieldDescription = AnalyticsText.optionalText(
                    request.description(), "description", 1024);
            drafts.add(new FieldDraft(
                    UUID.randomUUID(),
                    request.sourceColumnId(),
                    fieldName,
                    dataType,
                    fieldDescription,
                    ++ordinal));
        }
        return drafts;
    }

    /**
     * Synchronizes the field list: entries with an id update that field in
     * place (stable UUID), entries without an id are added, and existing fields
     * missing from the request are deleted after the Cube reference check.
     *
     * <p>Before any row is changed, every target physical column is evaluated
     * for the requesting user on the {@code [TABLE, COLUMN]} path (a DENY is
     * rejected with 403) and a Cube-referenced field is not allowed to change
     * its {@code sourceColumnId} (409). Returns the added/updated/removed field
     * references so the caller can put them into the audit detail.</p>
     */
    private FieldChanges syncFields(
            Dataset dataset, List<DatasetFieldRequest> requests, BaseAsset base, String username) {
        if (requests.size() > MAX_FIELDS) {
            throw new BadRequestException("fields must contain at most " + MAX_FIELDS + " entries");
        }
        List<DatasetField> existing = fieldRepository
                .findByDatasetIdOrderByOrdinalPositionAscNameAsc(dataset.getId());
        Map<UUID, DatasetField> existingById = new LinkedHashMap<>();
        for (DatasetField field : existing) {
            existingById.put(field.getId(), field);
        }
        Set<UUID> keptIds = new LinkedHashSet<>();
        Map<UUID, FieldUpdate> updates = new LinkedHashMap<>();
        List<FieldDraft> additions = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        int ordinal = 0;
        for (DatasetFieldRequest request : requests) {
            if (request == null) {
                throw new BadRequestException("fields must not contain null");
            }
            DatasetField current = null;
            if (request.id() != null) {
                current = existingById.get(request.id());
                if (current == null) {
                    throw new BadRequestException("unknown field id for dataset: " + request.id());
                }
                if (!keptIds.add(request.id())) {
                    throw new BadRequestException("duplicate field id: " + request.id());
                }
            }
            String rawFieldName = request.name() == null
                    ? (current == null ? null : current.getName())
                    : request.name();
            // Every resulting alias is validated, including an existing alias
            // kept by a request that omits "name", so no synchronized dataset
            // can expose a column label longer than the source limit.
            String fieldName = AnalyticsText.requireIdentifier(
                    rawFieldName, "field name", MAX_FIELD_ALIAS_BYTES);
            requireUniqueName(names, fieldName);
            UUID sourceColumnId = request.sourceColumnId() == null
                    ? (current == null ? null : current.getSourceColumnId())
                    : request.sourceColumnId();
            if (sourceColumnId == null) {
                throw new BadRequestException("sourceColumnId is required for field: " + fieldName);
            }
            if (current != null
                    && request.sourceColumnId() != null
                    && !request.sourceColumnId().equals(current.getSourceColumnId())
                    && fieldReferencedByCube(current.getId())) {
                throw new ConflictException(
                        "field is referenced by a cube and its sourceColumnId cannot be changed: "
                                + current.getName());
            }
            ColumnView column = requireColumn(base, sourceColumnId);
            String dataType;
            if (request.dataType() != null) {
                dataType = request.dataType().isBlank()
                        ? null
                        : AnalyticsText.requireText(request.dataType(), "dataType", 128);
            } else if (current != null) {
                dataType = current.getDataType();
            } else {
                dataType = AnalyticsText.truncate(column.dataType(), 128);
            }
            String fieldDescription;
            if (request.description() != null) {
                fieldDescription = AnalyticsText.optionalText(
                        request.description(), "description", 1024);
            } else if (current != null) {
                fieldDescription = current.getDescription();
            } else {
                fieldDescription = null;
            }
            ordinal++;
            if (current == null) {
                additions.add(new FieldDraft(
                        UUID.randomUUID(),
                        sourceColumnId,
                        fieldName,
                        dataType,
                        fieldDescription,
                        ordinal));
            } else {
                updates.put(current.getId(), new FieldUpdate(
                        fieldName, sourceColumnId, dataType, fieldDescription, ordinal));
            }
        }

        // Every physical column referenced by the request (kept or added) must
        // pass the write-side TABLE/COLUMN DENY guard for this user.
        Set<UUID> targetColumns = new LinkedHashSet<>();
        for (FieldUpdate update : updates.values()) {
            targetColumns.add(update.sourceColumnId());
        }
        for (FieldDraft addition : additions) {
            targetColumns.add(addition.sourceColumnId());
        }
        assertTargetColumnsAllowed(base, username, targetColumns);

        List<FieldRef> added = new ArrayList<>();
        for (FieldDraft addition : additions) {
            added.add(new FieldRef(addition.id(), addition.sourceColumnId()));
        }
        List<FieldRef> updated = new ArrayList<>();
        for (Map.Entry<UUID, FieldUpdate> entry : updates.entrySet()) {
            DatasetField field = existingById.get(entry.getKey());
            FieldUpdate update = entry.getValue();
            if (!field.getName().equals(update.name())
                    || !field.getSourceColumnId().equals(update.sourceColumnId())
                    || !Objects.equals(field.getDataType(), update.dataType())
                    || !Objects.equals(field.getDescription(), update.description())) {
                updated.add(new FieldRef(field.getId(), update.sourceColumnId()));
            }
        }
        List<FieldRef> removed = new ArrayList<>();
        for (DatasetField field : existing) {
            if (!keptIds.contains(field.getId())) {
                removed.add(new FieldRef(field.getId(), field.getSourceColumnId()));
            }
        }

        // 1. Delete fields that are no longer present (Cube protection first).
        for (DatasetField field : existing) {
            if (!keptIds.contains(field.getId())) {
                if (fieldReferencedByCube(field.getId())) {
                    throw new ConflictException(
                            "field is referenced by a cube and cannot be deleted: " + field.getName());
                }
                fieldRepository.delete(field);
            }
        }
        fieldRepository.flush();

        // 2. Rename changed fields to unique temporary names so swapping names
        //    (A -> B, B -> A) cannot trip the (dataset_id, name) unique index.
        for (Map.Entry<UUID, FieldUpdate> entry : updates.entrySet()) {
            DatasetField field = existingById.get(entry.getKey());
            if (!field.getName().equals(entry.getValue().name())) {
                field.setName("__pending__" + UUID.randomUUID());
            }
        }
        fieldRepository.flush();

        // 3. Apply the final values, then insert new fields.
        for (Map.Entry<UUID, FieldUpdate> entry : updates.entrySet()) {
            DatasetField field = existingById.get(entry.getKey());
            FieldUpdate update = entry.getValue();
            field.setName(update.name());
            field.setSourceColumnId(update.sourceColumnId());
            field.setDataType(update.dataType());
            field.setDescription(update.description());
            field.setOrdinalPosition(update.ordinalPosition());
        }
        fieldRepository.flush();
        for (FieldDraft draft : additions) {
            fieldRepository.save(new DatasetField(
                    draft.id(),
                    dataset.getId(),
                    draft.sourceColumnId(),
                    draft.name(),
                    draft.dataType(),
                    draft.description(),
                    draft.ordinalPosition()));
        }
        fieldRepository.flush();
        return new FieldChanges(added, updated, removed);
    }

    private static void requireUniqueName(Set<String> names, String fieldName) {
        if (!names.add(fieldName.toLowerCase(Locale.ROOT))) {
            throw new ConflictException("duplicate field name: " + fieldName);
        }
    }

    private static String effectiveUsername(String username, AuditContext context) {
        if (username != null && !username.isBlank()) {
            return username.trim();
        }
        if (context != null && context.actor() != null && !context.actor().isBlank()) {
            return context.actor().trim();
        }
        return "system";
    }

    private static List<UUID> draftColumns(List<FieldDraft> drafts) {
        List<UUID> columns = new ArrayList<>(drafts.size());
        for (FieldDraft draft : drafts) {
            columns.add(draft.sourceColumnId());
        }
        return columns;
    }

    /**
     * Write-side TABLE/COLUMN DENY guard. It deliberately omits the DATASET
     * segment: a DATASET policy is dataset-scoped and cannot restrain a user
     * holding {@code analytics:dataset:create} from building another dataset
     * from the same physical columns; TABLE or COLUMN policies are the
     * enforceable protection for dataset builders.
     */
    private void assertTargetColumnsAllowed(
            BaseAsset base, String username, Collection<UUID> sourceColumnIds) {
        if (sourceColumnIds == null || sourceColumnIds.isEmpty()) {
            return;
        }
        UUID assetId = UUID.fromString(base.asset().id());
        for (UUID sourceColumnId : new LinkedHashSet<>(sourceColumnIds)) {
            List<PhysicalColumnRef> physicalSources = base.physicalSourcesByColumn()
                    .getOrDefault(sourceColumnId, List.of());
            PermissionDecision decision = permissionEvaluator.evaluate(
                    username,
                    "QUERY",
                    QueryBindings.tableColumnPath(assetId, sourceColumnId.toString(), physicalSources));
            if (decision.effect() == PolicyEffect.DENY) {
                throw new ForbiddenException("physical column " + sourceColumnId
                        + " is denied by a data policy (TABLE/COLUMN path) and cannot be referenced"
                        + " by a dataset for user " + username);
            }
        }
    }

    /**
     * Hidden-field guard: if the current user cannot QUERY any existing field
     * of the dataset, field synchronization is rejected as a whole. Metadata
     * updates (name/description/enabled) do not call this method.
     */
    private void assertFieldsSyncAllowed(DatasetDefinition definition, String username) {
        for (DatasetFieldBinding binding : definition.fields()) {
            PermissionDecision decision = permissionEvaluator.evaluate(
                    username, "QUERY", QueryBindings.columnPath(definition, binding));
            if (decision.effect() == PolicyEffect.DENY) {
                throw new ConflictException("fields sync rejected: field '" + binding.name()
                        + "' is hidden from the current user by a data policy (QUERY DENY);"
                        + " name, description and enabled can still be updated");
            }
        }
    }

    private static FieldChanges additionsOf(List<FieldDraft> drafts) {
        List<FieldRef> added = new ArrayList<>(drafts.size());
        for (FieldDraft draft : drafts) {
            added.add(new FieldRef(draft.id(), draft.sourceColumnId()));
        }
        return new FieldChanges(added, List.of(), List.of());
    }

    private static String createAuditDetail(
            String code, String name, UUID assetId, int fieldCount, FieldChanges changes) {
        StringBuilder detail = new StringBuilder("code=").append(code)
                .append("; name=").append(name)
                .append("; assetId=").append(assetId)
                .append("; fieldCount=").append(fieldCount);
        appendFieldChanges(detail, changes);
        return detail.toString();
    }

    private static String updateAuditDetail(
            Dataset dataset, long fieldCount, FieldChanges changes) {
        StringBuilder detail = new StringBuilder("code=").append(dataset.getCode())
                .append("; name=").append(dataset.getName())
                .append("; enabled=").append(dataset.isEnabled())
                .append("; fieldCount=").append(fieldCount);
        appendFieldChanges(detail, changes);
        return detail.toString();
    }

    /**
     * Appends field change counts and bounded {@code fieldId:sourceColumnId}
     * lists to the audit detail. The audit column is 1024 characters; the
     * builder caps its own output at 1000 characters and marks omitted pairs.
     */
    private static void appendFieldChanges(StringBuilder detail, FieldChanges changes) {
        detail.append("; fieldAddedCount=").append(changes.added().size())
                .append("; fieldUpdatedCount=").append(changes.updated().size())
                .append("; fieldRemovedCount=").append(changes.removed().size());
        appendFieldRefs(detail, "fieldAdded", changes.added());
        appendFieldRefs(detail, "fieldUpdated", changes.updated());
        appendFieldRefs(detail, "fieldRemoved", changes.removed());
    }

    private static void appendFieldRefs(StringBuilder detail, String label, List<FieldRef> refs) {
        if (refs.isEmpty()) {
            return;
        }
        String prefix = "; " + label + "=";
        if (detail.length() + prefix.length() + 16 > MAX_AUDIT_DETAIL_LENGTH) {
            return;
        }
        detail.append(prefix);
        int listed = 0;
        for (int index = 0; index < refs.size(); index++) {
            String token = refs.get(index).fieldId() + ":" + refs.get(index).sourceColumnId();
            String separator = listed == 0 ? "" : ",";
            if (detail.length() + separator.length() + token.length() + 16
                    > MAX_AUDIT_DETAIL_LENGTH) {
                detail.append(separator)
                        .append("...(")
                        .append(refs.size() - listed)
                        .append(" more)");
                return;
            }
            detail.append(separator).append(token);
            listed++;
        }
    }

    // ------------------------------------------------------------------
    // Governance base and Cube references
    // ------------------------------------------------------------------

    private BaseAsset requireBaseAsset(UUID assetId, boolean requireActive) {
        DatasetDefinitionLoader.ResolvedBase resolved =
                definitionLoader.requireDatasetBase(assetId, requireActive);
        return new BaseAsset(
                resolved.asset(),
                resolved.sourceId(),
                resolved.columnsById(),
                resolved.physicalSourcesByColumn());
    }

    private static ColumnView requireColumn(BaseAsset base, UUID sourceColumnId) {
        ColumnView column = base.columnsById().get(sourceColumnId);
        if (column == null) {
            throw new BadRequestException(
                    "sourceColumnId does not belong to the base asset: " + sourceColumnId);
        }
        if (!column.active()) {
            throw new BadRequestException(
                    "sourceColumnId references an inactive governance column: " + sourceColumnId);
        }
        return column;
    }

    private String cubeUsingDataset(UUID datasetId) {
        List<String> codes = jdbcTemplate.queryForList(
                "select code from ana_cube where dataset_id = ? order by code limit 1",
                String.class,
                datasetId);
        return codes.isEmpty() ? null : codes.get(0);
    }

    private boolean fieldReferencedByCube(UUID fieldId) {
        Boolean exists = jdbcTemplate.queryForObject(
                "select exists(select 1 from ana_cube_dimension where field_id = ?)"
                        + " or exists(select 1 from ana_cube_measure where field_id = ?)",
                Boolean.class,
                fieldId,
                fieldId);
        return Boolean.TRUE.equals(exists);
    }

    private Dataset requireDataset(UUID id) {
        if (id == null) {
            throw new BadRequestException("dataset id is required");
        }
        return datasetRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("dataset not found: " + id));
    }

    private Dataset requireDatasetForUpdate(UUID id) {
        if (id == null) {
            throw new BadRequestException("dataset id is required");
        }
        return datasetRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("dataset not found: " + id));
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private record BaseAsset(
            AssetDetailView asset,
            long sourceId,
            Map<UUID, ColumnView> columnsById,
            Map<UUID, List<PhysicalColumnRef>> physicalSourcesByColumn) {
    }

    private record FieldDraft(
            UUID id,
            UUID sourceColumnId,
            String name,
            String dataType,
            String description,
            int ordinalPosition) {
    }

    private record FieldUpdate(
            String name,
            UUID sourceColumnId,
            String dataType,
            String description,
            int ordinalPosition) {
    }

    private record FieldRef(UUID fieldId, UUID sourceColumnId) {
    }

    private record FieldChanges(List<FieldRef> added, List<FieldRef> updated, List<FieldRef> removed) {

        private FieldChanges {
            added = added == null ? List.of() : List.copyOf(added);
            updated = updated == null ? List.of() : List.copyOf(updated);
            removed = removed == null ? List.of() : List.copyOf(removed);
        }

        private static FieldChanges empty() {
            return new FieldChanges(List.of(), List.of(), List.of());
        }
    }
}
