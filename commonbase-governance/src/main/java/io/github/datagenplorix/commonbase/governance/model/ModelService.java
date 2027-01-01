package io.github.datagenplorix.commonbase.governance.model;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.governance.lineage.LineageOrigin;
import io.github.datagenplorix.commonbase.governance.lineage.LineageRepository;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Logical models and wide tables stored as governance assets
 * ({@code gov_asset.asset_type} = LOGICAL_MODEL/WIDE_TABLE) with fields stored
 * as {@code gov_column} rows. Fields keep their UUID across updates and their
 * {@code sourceColumnIds} are materialized as COLUMN-to-COLUMN lineage edges.
 *
 * <p><strong>Trusted modeling capability.</strong> {@code definitionSql}, the
 * logical-model {@code executionSourceId} binding and the wide-table target
 * configuration are authored by trusted users holding
 * {@code governance:model:create}/{@code governance:model:update}. They decide
 * which SQL runs for datasets based on the model and which physical tables a
 * wide table materializes into; they are not end-user input. To keep the
 * physical column data policies enforceable, {@code sourceColumnIds} may only
 * reference columns of PHYSICAL_TABLE/PHYSICAL_VIEW assets (model and
 * wide-table fields are not physical sources); analytics expands those
 * physical source columns into the query permission path (and fails closed
 * when no physical source is recorded).</p>
 *
 * <p>Deleting a model/wide table is refused with 409 while a wide-table build
 * for it is QUEUED or RUNNING. The model row is locked for the delete
 * transaction so a concurrent build-row insert cannot race the guard; the
 * build handler additionally re-validates that the model still exists and
 * still points at the same target immediately before switching the target
 * table, covering a deletion that bypasses this API.</p>
 */
@Service
public class ModelService {

    private static final Set<String> PHYSICAL_SOURCE_TYPES = Set.of("PHYSICAL_TABLE", "PHYSICAL_VIEW");

    private final ModelRepository repository;
    private final LineageRepository lineageRepository;
    private final AuditService auditService;

    public ModelService(
            ModelRepository repository,
            LineageRepository lineageRepository,
            AuditService auditService) {
        this.repository = repository;
        this.lineageRepository = lineageRepository;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public PageResult<ModelView> list(
            String keyword, String assetTypeRaw, Boolean enabled, int page, int size) {
        PageResult.requireValidPage(page, size);
        ModelAssetType assetType = assetTypeRaw == null || assetTypeRaw.isBlank()
                ? null
                : ModelAssetType.parse(assetTypeRaw);
        long total = repository.countModels(keyword, assetType, enabled);
        long offset = (long) (page - 1) * size;
        List<ModelView> items = repository.findModels(keyword, assetType, enabled, size, offset).stream()
                .map(ModelService::toView)
                .toList();
        return new PageResult<>(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public ModelDetailView get(UUID id) {
        ModelRepository.ModelRow model = requireModel(id);
        return toDetail(model);
    }

    @Transactional
    public ModelDetailView create(CreateModelRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String code = requireText(request.code(), "code", 256);
        String name = requireText(request.name(), "name", 256);
        ModelAssetType assetType = ModelAssetType.parse(request.assetType());
        String description = optionalText(request.description(), 1024, "description");
        boolean enabled = request.enabled() == null || request.enabled();
        String definitionSql = normalizeExpression(request.definitionSql());
        String targetTableName = optionalText(request.targetTableName(), 256, "targetTableName");
        Long targetSourceId = request.targetSourceId();
        Long executionSourceId = request.executionSourceId();
        String targetSchemaName = optionalText(request.targetSchemaName(), 128, "targetSchemaName");
        validateBinding(assetType, targetSourceId, targetTableName, targetSchemaName, executionSourceId);
        repository.findAssetTypeByCode(code).ifPresent(existingType -> {
            throw new ConflictException(
                    "asset code already exists: " + code + " (existing assetType: " + existingType + ")");
        });

        List<ModelFieldRequest> fieldRequests = request.fields() == null ? List.of() : request.fields();
        List<FieldDraft> drafts = new ArrayList<>();
        Set<String> fieldNames = new HashSet<>();
        for (int index = 0; index < fieldRequests.size(); index++) {
            ModelFieldRequest fieldRequest = fieldRequests.get(index);
            if (fieldRequest == null) {
                throw new BadRequestException("fields must not contain null");
            }
            String fieldName = requireText(fieldRequest.name(), "field name", 256);
            if (!fieldNames.add(fieldName)) {
                throw new ConflictException("duplicate field name: " + fieldName);
            }
            String dataType = optionalText(fieldRequest.dataType(), 128, "dataType");
            String expression = normalizeExpression(fieldRequest.expression());
            String fieldDescription = optionalText(fieldRequest.description(), 1024, "description");
            int ordinalPosition = fieldRequest.ordinalPosition() == null
                    ? index + 1
                    : requireNonNegative(fieldRequest.ordinalPosition(), "ordinalPosition");
            UUID fieldId = UUID.randomUUID();
            List<UUID> sourceColumnIds = normalizeSourceColumnIds(fieldRequest.sourceColumnIds(), fieldId);
            drafts.add(new FieldDraft(
                    fieldId, fieldName, dataType, expression, fieldDescription, ordinalPosition, sourceColumnIds));
        }

        UUID assetId = UUID.randomUUID();
        repository.insertModel(
                assetId, assetType, code, name, description, enabled, definitionSql,
                targetSourceId, targetTableName, executionSourceId, targetSchemaName, context.actor());
        LineageOrigin origin = originFor(assetType);
        for (FieldDraft draft : drafts) {
            repository.insertField(
                    draft.id(), assetId, draft.name(), draft.ordinalPosition(),
                    draft.dataType(), draft.expression(), draft.description());
            lineageRepository.replaceGeneratedColumnEdges(
                    draft.id(), origin, draft.sourceColumnIds(), context.actor());
        }
        auditService.record(context.success(
                "GOV_MODEL_CREATE",
                "model",
                assetId.toString(),
                "code=" + code + "; assetType=" + assetType + "; fieldCount=" + drafts.size()));
        return toDetail(requireModel(assetId));
    }

    @Transactional
    public ModelView update(UUID id, UpdateModelRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        ModelRepository.ModelRow current = requireModel(id);
        ModelAssetType assetType = ModelAssetType.parse(current.assetType());
        String name = request.name() == null
                ? current.name()
                : requireText(request.name(), "name", 256);
        String description = request.description() == null
                ? current.description()
                : optionalText(request.description(), 1024, "description");
        boolean enabled = request.enabled() == null ? current.enabled() : request.enabled();
        String definitionSql = request.definitionSql() == null
                ? current.definitionSql()
                : normalizeExpression(request.definitionSql());
        // Target fields distinguish "omitted" (keep) from an explicit null
        // (clear) so a wide table can drop its future target.
        String targetTableName = request.targetTableNamePresent()
                ? optionalText(request.targetTableName(), 256, "targetTableName")
                : current.targetTableName();
        Long targetSourceId = request.targetSourceIdPresent()
                ? request.targetSourceId()
                : current.targetSourceId();
        Long executionSourceId = request.executionSourceIdPresent()
                ? request.executionSourceId()
                : current.executionSourceId();
        String targetSchemaName = request.targetSchemaNamePresent()
                ? optionalText(request.targetSchemaName(), 128, "targetSchemaName")
                : current.targetSchemaName();
        validateBinding(assetType, targetSourceId, targetTableName, targetSchemaName, executionSourceId);

        repository.updateModel(
                id, name, description, enabled, definitionSql, targetSourceId, targetTableName,
                executionSourceId, targetSchemaName, context.actor());
        auditService.record(context.success(
                "GOV_MODEL_UPDATE",
                "model",
                id.toString(),
                "code=" + current.code() + "; name=" + name + "; enabled=" + enabled
                        + "; executionSourceId=" + executionSourceId
                        + "; targetSourceId=" + targetSourceId
                        + "; targetSchemaName=" + targetSchemaName
                        + "; targetTableName=" + targetTableName));
        return toView(requireModel(id));
    }

    @Transactional
    public void delete(UUID id, AuditContext context) {
        // Lock the model row first so a concurrent build-row insert (FK to
        // gov_asset) is serialized with this delete: either the committed
        // QUEUED/RUNNING row is visible to the guard below, or the insert
        // waits and then fails its foreign key after the delete wins.
        ModelRepository.ModelRow model = repository.findModelForUpdate(id)
                .orElseThrow(() -> new NotFoundException("model not found: " + id));
        if (repository.hasActiveWideTableBuild(id)) {
            throw new ConflictException(
                    "model has QUEUED/RUNNING wide-table builds and cannot be deleted: " + model.code());
        }
        if (repository.hasQualityRulesForAsset(id)) {
            throw new ConflictException("model has quality rules and cannot be deleted: " + model.code());
        }
        List<ModelRepository.ColumnRow> fields = repository.findFields(id);
        lineageRepository.deleteEdgesTouchingAsset(id);
        repository.deleteClassificationAssignmentsForAsset(id);
        repository.deleteFieldsByAsset(id);
        repository.deleteModel(id);
        auditService.record(context.success(
                "GOV_MODEL_DELETE",
                "model",
                id.toString(),
                "code=" + model.code() + "; fieldCount=" + fields.size()));
    }

    @Transactional
    public ModelFieldView createField(UUID modelId, ModelFieldRequest request, AuditContext context) {
        ModelRepository.ModelRow model = requireModel(modelId);
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        LineageOrigin origin = originFor(ModelAssetType.parse(model.assetType()));
        String name = requireText(request.name(), "name", 256);
        if (repository.fieldNameExists(modelId, name, null)) {
            throw new ConflictException("field name already exists: " + name);
        }
        String dataType = optionalText(request.dataType(), 128, "dataType");
        String expression = normalizeExpression(request.expression());
        String description = optionalText(request.description(), 1024, "description");
        int ordinalPosition = request.ordinalPosition() == null
                ? repository.nextOrdinal(modelId)
                : requireNonNegative(request.ordinalPosition(), "ordinalPosition");
        UUID fieldId = UUID.randomUUID();
        List<UUID> sourceColumnIds = normalizeSourceColumnIds(request.sourceColumnIds(), fieldId);

        repository.insertField(
                fieldId, modelId, name, ordinalPosition, dataType, expression, description);
        lineageRepository.replaceGeneratedColumnEdges(fieldId, origin, sourceColumnIds, context.actor());
        auditService.record(context.success(
                "GOV_MODEL_FIELD_CREATE",
                "model",
                modelId.toString(),
                "fieldId=" + fieldId + "; name=" + name));
        return toFieldView(
                repository.findField(modelId, fieldId)
                        .orElseThrow(() -> new IllegalStateException("field " + fieldId + " was not persisted")));
    }

    @Transactional
    public ModelFieldView updateField(
            UUID modelId, UUID fieldId, ModelFieldRequest request, AuditContext context) {
        ModelRepository.ModelRow model = requireModel(modelId);
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        ModelRepository.ColumnRow current = repository.findField(modelId, fieldId)
                .orElseThrow(() -> new NotFoundException("field not found: " + fieldId));
        LineageOrigin origin = originFor(ModelAssetType.parse(model.assetType()));
        String name = request.name() == null
                ? current.name()
                : requireText(request.name(), "name", 256);
        if (!name.equals(current.name()) && repository.fieldNameExists(modelId, name, fieldId)) {
            throw new ConflictException("field name already exists: " + name);
        }
        String dataType = request.dataType() == null
                ? current.dataType()
                : optionalText(request.dataType(), 128, "dataType");
        String expression = request.expression() == null
                ? current.expression()
                : normalizeExpression(request.expression());
        String description = request.description() == null
                ? current.description()
                : optionalText(request.description(), 1024, "description");
        int ordinalPosition = request.ordinalPosition() == null
                ? current.ordinalPosition()
                : requireNonNegative(request.ordinalPosition(), "ordinalPosition");
        repository.updateField(
                fieldId, modelId, name, ordinalPosition, dataType, expression, description);
        if (request.sourceColumnIds() != null) {
            List<UUID> sourceColumnIds = normalizeSourceColumnIds(request.sourceColumnIds(), fieldId);
            lineageRepository.replaceGeneratedColumnEdges(fieldId, origin, sourceColumnIds, context.actor());
        }
        auditService.record(context.success(
                "GOV_MODEL_FIELD_UPDATE",
                "model",
                modelId.toString(),
                "fieldId=" + fieldId + "; name=" + name));
        return toFieldView(
                repository.findField(modelId, fieldId)
                        .orElseThrow(() -> new IllegalStateException("field " + fieldId + " was not persisted")));
    }

    @Transactional
    public void deleteField(UUID modelId, UUID fieldId, AuditContext context) {
        requireModel(modelId);
        ModelRepository.ColumnRow current = repository.findField(modelId, fieldId)
                .orElseThrow(() -> new NotFoundException("field not found: " + fieldId));
        if (repository.hasQualityRulesForColumn(fieldId)) {
            throw new ConflictException("field has quality rules and cannot be deleted: " + current.name());
        }
        lineageRepository.deleteEdgesTouchingColumn(fieldId);
        repository.deleteClassificationAssignmentsForColumn(fieldId);
        repository.deleteField(modelId, fieldId);
        auditService.record(context.success(
                "GOV_MODEL_FIELD_DELETE",
                "model",
                modelId.toString(),
                "fieldId=" + fieldId + "; name=" + current.name()));
    }

    private ModelRepository.ModelRow requireModel(UUID id) {
        return repository.findModel(id)
                .orElseThrow(() -> new NotFoundException("model not found: " + id));
    }

    private void validateBinding(
            ModelAssetType assetType,
            Long targetSourceId,
            String targetTableName,
            String targetSchemaName,
            Long executionSourceId) {
        if (assetType == ModelAssetType.LOGICAL_MODEL) {
            if (targetSourceId != null
                    || (targetTableName != null && !targetTableName.isBlank())
                    || (targetSchemaName != null && !targetSchemaName.isBlank())) {
                throw new BadRequestException(
                        "targetSourceId, targetTableName and targetSchemaName are only allowed for"
                                + " WIDE_TABLE assets");
            }
            if (executionSourceId != null) {
                if (!repository.dataSourceExists(executionSourceId)) {
                    throw new BadRequestException("unknown executionSourceId: " + executionSourceId);
                }
                if (!repository.dataSourceEnabled(executionSourceId)) {
                    throw new BadRequestException(
                            "executionSourceId must reference an enabled data source: " + executionSourceId);
                }
            }
            return;
        }
        if (executionSourceId != null) {
            throw new BadRequestException(
                    "executionSourceId is only allowed for LOGICAL_MODEL assets");
        }
        if (targetSourceId != null && !repository.dataSourceExists(targetSourceId)) {
            throw new BadRequestException("unknown targetSourceId: " + targetSourceId);
        }
    }

    private List<UUID> normalizeSourceColumnIds(List<UUID> raw, UUID selfFieldId) {
        LinkedHashSet<UUID> result = new LinkedHashSet<>();
        if (raw != null) {
            for (UUID sourceId : raw) {
                if (sourceId == null) {
                    throw new BadRequestException("sourceColumnIds must not contain null");
                }
                if (sourceId.equals(selfFieldId)) {
                    throw new BadRequestException("a field cannot use itself as a source column");
                }
                String sourceAssetType = repository.findColumnAssetType(sourceId);
                if (sourceAssetType == null) {
                    throw new BadRequestException("unknown sourceColumnId: " + sourceId);
                }
                if (!PHYSICAL_SOURCE_TYPES.contains(sourceAssetType)) {
                    throw new BadRequestException(
                            "sourceColumnIds must reference PHYSICAL_TABLE or PHYSICAL_VIEW columns;"
                                    + " column " + sourceId + " belongs to a " + sourceAssetType
                                    + " asset and cannot be used as a physical source");
                }
                result.add(sourceId);
            }
        }
        return List.copyOf(result);
    }

    private static LineageOrigin originFor(ModelAssetType assetType) {
        return assetType == ModelAssetType.WIDE_TABLE
                ? LineageOrigin.WIDE_TABLE
                : LineageOrigin.MODEL_MAPPING;
    }

    private ModelDetailView toDetail(ModelRepository.ModelRow model) {
        List<ModelFieldView> fields = repository.findFields(model.id()).stream()
                .map(this::toFieldView)
                .toList();
        return new ModelDetailView(
                model.id(),
                model.assetType(),
                model.code(),
                model.name(),
                model.description(),
                model.enabled(),
                model.definitionSql(),
                model.targetSourceId(),
                model.targetTableName(),
                model.executionSourceId(),
                model.targetSchemaName(),
                model.materializedAssetId(),
                model.materializedAt(),
                model.createdAt(),
                model.updatedAt(),
                fields);
    }

    private ModelFieldView toFieldView(ModelRepository.ColumnRow field) {
        return new ModelFieldView(
                field.id(),
                field.assetId(),
                field.name(),
                field.dataType(),
                field.expression(),
                field.description(),
                field.ordinalPosition(),
                field.active(),
                repository.findSourceColumnIds(field.id()),
                field.createdAt(),
                field.updatedAt());
    }

    private static ModelView toView(ModelRepository.ModelRow model) {
        return new ModelView(
                model.id(),
                model.assetType(),
                model.code(),
                model.name(),
                model.description(),
                model.enabled(),
                model.definitionSql(),
                model.targetSourceId(),
                model.targetTableName(),
                model.executionSourceId(),
                model.targetSchemaName(),
                model.materializedAssetId(),
                model.materializedAt(),
                model.createdAt(),
                model.updatedAt());
    }

    private static String requireText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException(field + " is required");
        }
        String cleaned = value.trim();
        if (cleaned.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return cleaned;
    }

    private static String optionalText(String value, int maxLength, String field) {
        if (value == null) {
            return null;
        }
        String cleaned = value.trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return cleaned;
    }

    private static String normalizeExpression(String value) {
        if (value == null) {
            return null;
        }
        String cleaned = value.trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static int requireNonNegative(Integer value, String field) {
        if (value < 0) {
            throw new BadRequestException(field + " must be greater than or equal to 0");
        }
        return value;
    }

    private record FieldDraft(
            UUID id,
            String name,
            String dataType,
            String expression,
            String description,
            int ordinalPosition,
            List<UUID> sourceColumnIds) {
    }
}
