package io.github.datagenplorix.commonbase.governance.collection;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Collection definition CRUD and validation.
 *
 * <p>A collection copies one active physical table/view into a target
 * PostgreSQL/MySQL table. Validation guarantees at create/update time that
 * the source asset is an enabled, active PHYSICAL_TABLE/PHYSICAL_VIEW backed
 * by an enabled PostgreSQL/MySQL data source and that the target data source
 * is an enabled PostgreSQL/MySQL source. The execution path re-validates all
 * references because data sources and assets can be disabled later.</p>
 *
 * <p>Definition validation does not reserve or inspect the target table. An
 * existing compatible target table is allowed and {@code FULL_OVERWRITE}
 * replaces its data (after column/type validation at run time); collections
 * deliberately do not return 409 for an already-existing target table. The
 * "unknown target ownership" protection belongs to wide-table materialization
 * (<code>governance.wide-table-build</code>), not to data collections.</p>
 *
 * <p>Source and target must not be the same physical relation: a collection
 * from a table onto itself, or from a same-source view onto a table that the
 * view reads, is rejected at create/update time with 400 by
 * {@link CollectionSelfCopyGuard} (and again before execution). Both
 * {@code FULL_OVERWRITE} and {@code APPEND} are covered by the same guard.</p>
 *
 * <p>Deleting a definition whose run history still contains QUEUED/RUNNING
 * rows returns 409. The V7 foreign key cascades completed/failed run history
 * when the definition is deleted, so the history is removed together with
 * the definition.</p>
 */
@Service
public class CollectionService {

    private static final int MAX_ACTOR_LENGTH = 64;
    private static final int MAX_DETAIL_LENGTH = 1024;

    private final CollectionRepository repository;
    private final CollectionRunRepository runRepository;
    private final CollectionSelfCopyGuard selfCopyGuard;
    private final AuditService auditService;

    public CollectionService(
            CollectionRepository repository,
            CollectionRunRepository runRepository,
            CollectionSelfCopyGuard selfCopyGuard,
            AuditService auditService) {
        this.repository = repository;
        this.runRepository = runRepository;
        this.selfCopyGuard = selfCopyGuard;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public PageResult<CollectionView> list(String keyword, Boolean enabled, int page, int size) {
        PageResult.requireValidPage(page, size);
        long total = repository.count(keyword, enabled);
        long offset = (long) (page - 1) * size;
        List<CollectionView> items = repository.findPage(keyword, enabled, size, offset).stream()
                .map(CollectionService::toView)
                .toList();
        return new PageResult<>(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public CollectionView get(UUID id) {
        return toView(requireRow(id));
    }

    @Transactional
    public CollectionView create(CollectionRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String actor = actor(context);
        Definition definition = validate(request, null);
        if (repository.findByCode(definition.code()).isPresent()) {
            throw new ConflictException("collection code already exists: " + definition.code());
        }
        UUID id = UUID.randomUUID();
        repository.insert(
                id,
                definition.code(),
                definition.name(),
                definition.description(),
                definition.sourceAssetId(),
                definition.targetSourceId(),
                definition.targetSchemaName(),
                definition.targetTableName(),
                definition.writeMode(),
                definition.createTarget(),
                definition.enabled(),
                actor);
        auditService.record(context.success(
                "GOV_COLLECTION_CREATE",
                "collection",
                id.toString(),
                detail(definition, "id=" + id)));
        return toView(requireRow(id));
    }

    @Transactional
    public CollectionView update(UUID id, CollectionRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        CollectionRepository.CollectionRow current = requireRow(id);
        if (request.code() != null && !request.code().isBlank()
                && !request.code().trim().equals(current.code())) {
            throw new BadRequestException("code cannot be changed");
        }
        String actor = actor(context);
        Definition definition = validate(request, current);
        repository.update(
                id,
                definition.name(),
                definition.description(),
                definition.sourceAssetId(),
                definition.targetSourceId(),
                definition.targetSchemaName(),
                definition.targetTableName(),
                definition.writeMode(),
                definition.createTarget(),
                definition.enabled(),
                actor);
        auditService.record(context.success(
                "GOV_COLLECTION_UPDATE",
                "collection",
                id.toString(),
                detail(definition, "id=" + id + "; code=" + current.code())));
        return toView(requireRow(id));
    }

    @Transactional
    public void delete(UUID id, AuditContext context) {
        CollectionRepository.CollectionRow current = requireRow(id);
        if (runRepository.hasActiveRun(id)) {
            throw new ConflictException(
                    "collection has QUEUED/RUNNING runs and cannot be deleted: " + id);
        }
        repository.delete(id);
        auditService.record(context.success(
                "GOV_COLLECTION_DELETE",
                "collection",
                id.toString(),
                "code=" + current.code() + "; name=" + current.name()));
    }

    private CollectionRepository.CollectionRow requireRow(UUID id) {
        return repository.findById(id)
                .orElseThrow(() -> new NotFoundException("collection not found: " + id));
    }

    private Definition validate(
            CollectionRequest request, CollectionRepository.CollectionRow current) {
        boolean creating = current == null;
        String code;
        if (creating) {
            code = requireText(request.code(), "code", 128);
        } else {
            code = current.code();
        }
        String name = request.name() == null
                ? (creating ? requireText(null, "name", 256) : current.name())
                : requireText(request.name(), "name", 256);
        String description;
        if (creating) {
            description = optionalText(request.description(), 1024, "description");
        } else if (request.description() == null) {
            description = current.description();
        } else {
            description = optionalText(request.description(), 1024, "description");
        }
        UUID sourceAssetId = request.sourceAssetId() == null
                ? (creating ? requireReference(null, "sourceAssetId") : current.sourceAssetId())
                : request.sourceAssetId();
        Long targetSourceId = request.targetSourceId() == null
                ? (creating ? requireReference(null, "targetSourceId") : current.targetSourceId())
                : request.targetSourceId();
        if (targetSourceId == null) {
            throw new BadRequestException("targetSourceId is required");
        }
        String targetSchemaName = request.targetSchemaName() == null
                ? (creating ? requireText(null, "targetSchemaName", 128) : current.targetSchemaName())
                : requireText(request.targetSchemaName(), "targetSchemaName", 128);
        String targetTableName = request.targetTableName() == null
                ? (creating ? requireText(null, "targetTableName", 256) : current.targetTableName())
                : requireText(request.targetTableName(), "targetTableName", 256);
        CollectionWriteMode writeMode;
        if (request.writeMode() == null) {
            writeMode = creating
                    ? CollectionWriteMode.parse(null)
                    : CollectionWriteMode.parse(current.writeMode());
        } else {
            writeMode = CollectionWriteMode.parse(request.writeMode());
        }
        boolean createTarget = request.createTarget() == null
                ? (creating || current.createTarget())
                : request.createTarget();
        boolean enabled = request.enabled() == null
                ? (creating || current.enabled())
                : request.enabled();

        CollectionRepository.AssetRef asset = repository.findAsset(sourceAssetId)
                .orElseThrow(() -> new BadRequestException("unknown sourceAssetId: " + sourceAssetId));
        if (!"PHYSICAL_TABLE".equals(asset.assetType())
                && !"PHYSICAL_VIEW".equals(asset.assetType())) {
            throw new BadRequestException(
                    "sourceAssetId must reference a PHYSICAL_TABLE or PHYSICAL_VIEW: " + sourceAssetId);
        }
        if (!asset.enabled()) {
            throw new BadRequestException("source asset is disabled: " + sourceAssetId);
        }
        if (!asset.active()) {
            throw new BadRequestException("source asset is not active: " + sourceAssetId);
        }
        if (asset.sourceId() == null) {
            throw new BadRequestException("source asset has no data source: " + sourceAssetId);
        }
        CollectionRepository.DataSourceRef sourceSource = repository.findDataSource(asset.sourceId())
                .orElseThrow(() -> new BadRequestException(
                        "source data source not found: " + asset.sourceId()));
        if (!sourceSource.enabled()) {
            throw new BadRequestException("source data source is disabled: " + sourceSource.id());
        }
        if (!CollectionSqlSupport.isSupportedType(sourceSource.sourceType())) {
            throw new BadRequestException("source data source type is not supported"
                    + " (PostgreSQL/MySQL): " + sourceSource.sourceType());
        }

        CollectionRepository.DataSourceRef targetSource = repository.findDataSource(targetSourceId)
                .orElseThrow(() -> new BadRequestException("unknown targetSourceId: " + targetSourceId));
        if (!targetSource.enabled()) {
            throw new BadRequestException("target data source is disabled: " + targetSourceId);
        }
        if (!CollectionSqlSupport.isSupportedType(targetSource.sourceType())) {
            throw new BadRequestException("target data source type is not supported"
                    + " (PostgreSQL/MySQL): " + targetSource.sourceType());
        }
        if (CollectionSqlSupport.identifierTooLong(targetSource.sourceType(), targetSchemaName)) {
            throw new BadRequestException(
                    "targetSchemaName is too long for " + targetSource.sourceType() + " identifiers");
        }
        if (CollectionSqlSupport.identifierTooLong(targetSource.sourceType(), targetTableName)) {
            throw new BadRequestException(
                    "targetTableName is too long for " + targetSource.sourceType() + " identifiers");
        }
        String selfCopyRejection = selfCopyGuard.selfCopyViolation(
                asset, sourceSource, targetSource, targetSchemaName, targetTableName);
        if (selfCopyRejection != null) {
            throw new BadRequestException(selfCopyRejection);
        }
        return new Definition(
                code,
                name,
                description,
                sourceAssetId,
                targetSourceId,
                targetSchemaName,
                targetTableName,
                writeMode.name(),
                createTarget,
                enabled);
    }

    private static String detail(Definition definition, String prefix) {
        String detail = prefix
                + "; code=" + definition.code()
                + "; name=" + definition.name()
                + "; sourceAssetId=" + definition.sourceAssetId()
                + "; targetSourceId=" + definition.targetSourceId()
                + "; targetSchemaName=" + definition.targetSchemaName()
                + "; targetTableName=" + definition.targetTableName()
                + "; writeMode=" + definition.writeMode()
                + "; createTarget=" + definition.createTarget()
                + "; enabled=" + definition.enabled();
        return detail.length() <= MAX_DETAIL_LENGTH ? detail : detail.substring(0, MAX_DETAIL_LENGTH);
    }

    private static String actor(AuditContext context) {
        String actor = context == null || context.actor() == null || context.actor().isBlank()
                ? "system"
                : context.actor().trim();
        return actor.length() <= MAX_ACTOR_LENGTH ? actor : actor.substring(0, MAX_ACTOR_LENGTH);
    }

    private static String requireText(String raw, String field, int maxLength) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new BadRequestException(field + " is required");
        }
        if (value.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return value;
    }

    private static String optionalText(String raw, int maxLength, String field) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return value;
    }

    private static <T> T requireReference(T value, String field) {
        if (value == null) {
            throw new BadRequestException(field + " is required");
        }
        return value;
    }

    static CollectionView toView(CollectionRepository.CollectionRow row) {
        return new CollectionView(
                row.id(),
                row.code(),
                row.name(),
                row.description(),
                row.sourceAssetId(),
                row.sourceAssetName(),
                row.targetSourceId(),
                row.targetSourceName(),
                row.targetSchemaName(),
                row.targetTableName(),
                row.writeMode(),
                row.createTarget(),
                row.enabled(),
                row.createdAt(),
                row.updatedAt());
    }

    private record Definition(
            String code,
            String name,
            String description,
            UUID sourceAssetId,
            long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            String writeMode,
            boolean createTarget,
            boolean enabled) {
    }
}
