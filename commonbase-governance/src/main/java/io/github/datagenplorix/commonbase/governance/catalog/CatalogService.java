package io.github.datagenplorix.commonbase.governance.catalog;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.governance.classification.ClassificationView;
import io.github.datagenplorix.commonbase.governance.classification.GovClassification;
import io.github.datagenplorix.commonbase.governance.classification.GovClassificationAssignment;
import io.github.datagenplorix.commonbase.governance.classification.GovClassificationAssignmentRepository;
import io.github.datagenplorix.commonbase.governance.classification.GovClassificationRepository;
import io.github.datagenplorix.commonbase.governance.source.GovDataSource;
import io.github.datagenplorix.commonbase.governance.source.GovDataSourceRepository;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Read/update services for the governance asset catalog. 4A owns physical
 * assets (synced metadata) and their columns/indexes; 4B writes logical
 * models/wide tables into the same tables through JDBC.
 */
@Service
public class CatalogService {

    private static final Set<String> ASSET_TYPES = Set.of(
            "PHYSICAL_TABLE", "PHYSICAL_VIEW", "LOGICAL_MODEL", "WIDE_TABLE");
    private static final Comparator<GovClassification> CLASSIFICATION_ORDER = Comparator
            .comparing(GovClassification::getKind)
            .thenComparingInt(GovClassification::getRank)
            .thenComparing(GovClassification::getId);
    private static final int MAX_ACTOR_LENGTH = 64;

    private final GovAssetRepository assetRepository;
    private final GovColumnRepository columnRepository;
    private final GovAssetIndexRepository indexRepository;
    private final GovDataSourceRepository sourceRepository;
    private final GovClassificationAssignmentRepository assignmentRepository;
    private final GovClassificationRepository classificationRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public CatalogService(
            GovAssetRepository assetRepository,
            GovColumnRepository columnRepository,
            GovAssetIndexRepository indexRepository,
            GovDataSourceRepository sourceRepository,
            GovClassificationAssignmentRepository assignmentRepository,
            GovClassificationRepository classificationRepository,
            AuditService auditService,
            ObjectMapper objectMapper) {
        this.assetRepository = assetRepository;
        this.columnRepository = columnRepository;
        this.indexRepository = indexRepository;
        this.sourceRepository = sourceRepository;
        this.assignmentRepository = assignmentRepository;
        this.classificationRepository = classificationRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public PageResult<AssetView> list(
            String keyword,
            String assetType,
            Long sourceId,
            Boolean active,
            Boolean enabled,
            Long classificationId,
            int page,
            int size) {
        PageResult.requireValidPage(page, size);
        String normalizedType = assetType == null || assetType.isBlank()
                ? null
                : assetType.trim().toUpperCase(Locale.ROOT);
        if (normalizedType != null && !ASSET_TYPES.contains(normalizedType)) {
            throw new BadRequestException("unknown assetType: " + assetType);
        }
        List<UUID> classificationTargets = null;
        if (classificationId != null) {
            classificationTargets = assignmentRepository.findTargetIds(
                    GovClassificationAssignment.TARGET_ASSET, classificationId);
            if (classificationTargets.isEmpty()) {
                return new PageResult<>(List.of(), 0, page, size);
            }
        }
        String trimmedKeyword = keyword == null ? "" : keyword.trim();
        String typeFilter = normalizedType;
        List<UUID> targetFilter = classificationTargets;
        Specification<GovAsset> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (!trimmedKeyword.isEmpty()) {
                String pattern = "%" + escapeLike(trimmedKeyword.toLowerCase(Locale.ROOT)) + "%";
                predicates.add(builder.or(
                        builder.like(builder.lower(root.get("code")), pattern, '\\'),
                        builder.like(builder.lower(root.get("name")), pattern, '\\'),
                        builder.like(builder.lower(root.get("physicalName")), pattern, '\\'),
                        builder.like(builder.lower(root.get("sourceComment")), pattern, '\\')));
            }
            if (typeFilter != null) {
                predicates.add(builder.equal(root.get("assetType"), typeFilter));
            }
            if (sourceId != null) {
                predicates.add(builder.equal(root.get("sourceId"), sourceId));
            }
            if (active != null) {
                predicates.add(builder.equal(root.get("active"), active));
            }
            if (enabled != null) {
                predicates.add(builder.equal(root.get("enabled"), enabled));
            }
            if (targetFilter != null) {
                predicates.add(root.get("id").in(targetFilter));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        Page<GovAsset> result = assetRepository.findAll(
                specification,
                PageRequest.of(page - 1, size, Sort.by(Sort.Order.asc("code"), Sort.Order.asc("id"))));
        return new PageResult<>(toViews(result.getContent()), result.getTotalElements(), page, size);
    }

    @Transactional(readOnly = true)
    public AssetDetailView get(UUID id) {
        GovAsset asset = findAsset(id);
        AssetView view = toViews(List.of(asset)).get(0);
        List<GovColumn> columns = columnRepository.findByAssetIdOrderByOrdinalPositionAscNameAsc(id);
        List<UUID> columnIds = columns.stream().map(GovColumn::getId).toList();
        Map<UUID, List<ClassificationView>> columnClassifications =
                loadClassifications(GovClassificationAssignment.TARGET_COLUMN, columnIds);
        List<ColumnView> columnViews = columns.stream()
                .map(column -> toColumnView(
                        column, columnClassifications.getOrDefault(column.getId(), List.of())))
                .toList();
        List<AssetIndexView> indexes = indexRepository.findByAssetIdOrderByPrimaryKeyDescNameAsc(id).stream()
                .map(this::toIndexView)
                .toList();
        return new AssetDetailView(
                view.id(),
                view.assetType(),
                view.code(),
                view.name(),
                view.description(),
                view.sourceId(),
                view.sourceCode(),
                view.sourceType(),
                view.sourceName(),
                view.schemaName(),
                view.physicalName(),
                view.definitionSql(),
                view.targetSourceId(),
                view.targetTableName(),
                view.sourceComment(),
                view.enabled(),
                view.active(),
                view.lastSeenAt(),
                view.columnCount(),
                view.classifications(),
                view.createdAt(),
                view.updatedAt(),
                columnViews,
                indexes);
    }

    @Transactional
    public AssetView update(UUID id, UpdateAssetRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        GovAsset asset = findAsset(id);
        String name = requireText(request.name(), "name", 256);
        String description = optionalText(request.description(), "description", 1024);
        asset.setName(name);
        asset.setDescription(description);
        if (request.enabled() != null) {
            asset.setEnabled(request.enabled());
        }
        asset.setUpdatedBy(actor(context));
        asset.setUpdatedAt(Instant.now());
        GovAsset saved = assetRepository.saveAndFlush(asset);
        auditService.record(context.success(
                "GOV_ASSET_UPDATE",
                "asset",
                saved.getId().toString(),
                "code=" + saved.getCode() + "; name=" + saved.getName() + "; enabled=" + saved.isEnabled()));
        return toViews(List.of(saved)).get(0);
    }

    private GovAsset findAsset(UUID id) {
        return assetRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("asset not found: " + id));
    }

    private List<AssetView> toViews(List<GovAsset> assets) {
        if (assets.isEmpty()) {
            return List.of();
        }
        List<UUID> assetIds = assets.stream().map(GovAsset::getId).toList();
        Map<UUID, Long> columnCounts = new HashMap<>();
        for (GovColumnRepository.AssetColumnCount count : columnRepository.countByAssetIds(assetIds)) {
            columnCounts.put(count.getAssetId(), count.getTotal());
        }
        Map<UUID, List<ClassificationView>> classifications =
                loadClassifications(GovClassificationAssignment.TARGET_ASSET, assetIds);
        Map<Long, GovDataSource> sources = new HashMap<>();
        List<Long> sourceIds = assets.stream()
                .map(GovAsset::getSourceId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (!sourceIds.isEmpty()) {
            sourceRepository.findAllById(sourceIds).forEach(source -> sources.put(source.getId(), source));
        }
        return assets.stream()
                .map(asset -> toView(
                        asset,
                        columnCounts.getOrDefault(asset.getId(), 0L),
                        classifications.getOrDefault(asset.getId(), List.of()),
                        asset.getSourceId() == null ? null : sources.get(asset.getSourceId())))
                .toList();
    }

    private AssetView toView(
            GovAsset asset, long columnCount, List<ClassificationView> classifications, GovDataSource source) {
        return new AssetView(
                asset.getId().toString(),
                asset.getAssetType(),
                asset.getCode(),
                asset.getName(),
                asset.getDescription(),
                asset.getSourceId(),
                source == null ? null : source.getCode(),
                source == null ? null : source.getSourceType(),
                source == null ? null : source.getName(),
                asset.getSchemaName(),
                asset.getPhysicalName(),
                asset.getDefinitionSql(),
                asset.getTargetSourceId(),
                asset.getTargetTableName(),
                asset.getSourceComment(),
                asset.isEnabled(),
                asset.isActive(),
                asset.getLastSeenAt(),
                columnCount,
                classifications,
                asset.getCreatedAt(),
                asset.getUpdatedAt());
    }

    private ColumnView toColumnView(GovColumn column, List<ClassificationView> classifications) {
        return new ColumnView(
                column.getId().toString(),
                column.getAssetId().toString(),
                column.getName(),
                column.getPhysicalName(),
                column.getOrdinalPosition(),
                column.getDataType(),
                column.getNullable(),
                column.getDefaultValue(),
                column.getExpression(),
                column.getSourceComment(),
                column.getDescription(),
                column.isActive(),
                column.getLastSeenAt(),
                classifications,
                column.getCreatedAt(),
                column.getUpdatedAt());
    }

    private AssetIndexView toIndexView(GovAssetIndex index) {
        return new AssetIndexView(
                index.getName(),
                index.isPrimaryKey(),
                index.isUniqueIndex(),
                readStringList(index.getColumnNames()));
    }

    private Map<UUID, List<ClassificationView>> loadClassifications(String targetType, List<UUID> targetIds) {
        Map<UUID, List<ClassificationView>> result = new HashMap<>();
        if (targetIds == null || targetIds.isEmpty()) {
            return result;
        }
        List<GovClassificationAssignment> assignments =
                assignmentRepository.findByTargetTypeAndTargetIdIn(targetType, targetIds);
        if (assignments.isEmpty()) {
            return result;
        }
        Set<Long> classificationIds = assignments.stream()
                .map(GovClassificationAssignment::getClassificationId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, GovClassification> byId = classificationRepository.findAllById(classificationIds).stream()
                .collect(Collectors.toMap(GovClassification::getId, Function.identity()));
        Map<UUID, List<GovClassification>> grouped = new HashMap<>();
        for (GovClassificationAssignment assignment : assignments) {
            GovClassification classification = byId.get(assignment.getClassificationId());
            if (classification != null) {
                grouped.computeIfAbsent(assignment.getTargetId(), key -> new ArrayList<>())
                        .add(classification);
            }
        }
        for (Map.Entry<UUID, List<GovClassification>> entry : grouped.entrySet()) {
            result.put(
                    entry.getKey(),
                    entry.getValue().stream()
                            .sorted(CLASSIFICATION_ORDER)
                            .map(ClassificationView::from)
                            .toList());
        }
        return result;
    }

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (JacksonException exception) {
            return List.of();
        }
    }

    private static String actor(AuditContext context) {
        String actor = context == null || context.actor() == null ? "system" : context.actor();
        return actor.length() <= MAX_ACTOR_LENGTH ? actor : actor.substring(0, MAX_ACTOR_LENGTH);
    }

    private static String requireText(String raw, String field, int maxLength) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new BadRequestException(field + " must not be blank");
        }
        if (value.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return value;
    }

    private static String optionalText(String raw, String field, int maxLength) {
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

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
