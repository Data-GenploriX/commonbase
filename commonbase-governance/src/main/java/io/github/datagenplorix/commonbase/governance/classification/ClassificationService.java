package io.github.datagenplorix.commonbase.governance.classification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.governance.catalog.GovAssetRepository;
import io.github.datagenplorix.commonbase.governance.catalog.GovColumnRepository;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * Classification catalog and asset/column assignment. Classifications are
 * metadata only in Phase 4; permission enforcement happens in Phase 6.
 */
@Service
public class ClassificationService {

    private static final Pattern CODE_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*");
    private static final int MAX_ACTOR_LENGTH = 64;
    private static final Comparator<GovClassification> ORDER = Comparator
            .comparing(GovClassification::getKind)
            .thenComparingInt(GovClassification::getRank)
            .thenComparing(GovClassification::getId);

    private final GovClassificationRepository classificationRepository;
    private final GovClassificationAssignmentRepository assignmentRepository;
    private final GovAssetRepository assetRepository;
    private final GovColumnRepository columnRepository;
    private final AuditService auditService;

    public ClassificationService(
            GovClassificationRepository classificationRepository,
            GovClassificationAssignmentRepository assignmentRepository,
            GovAssetRepository assetRepository,
            GovColumnRepository columnRepository,
            AuditService auditService) {
        this.classificationRepository = classificationRepository;
        this.assignmentRepository = assignmentRepository;
        this.assetRepository = assetRepository;
        this.columnRepository = columnRepository;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public ClassificationListResponse list(String kind, Boolean enabled) {
        String normalizedKind = kind == null || kind.isBlank() ? null : normalizeKind(kind);
        Specification<GovClassification> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (normalizedKind != null) {
                predicates.add(builder.equal(root.get("kind"), normalizedKind));
            }
            if (enabled != null) {
                predicates.add(builder.equal(root.get("enabled"), enabled));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        List<ClassificationView> items = classificationRepository
                .findAll(specification, Sort.by(
                        Sort.Order.asc("kind"), Sort.Order.asc("rank"), Sort.Order.asc("id")))
                .stream()
                .map(ClassificationView::from)
                .toList();
        return new ClassificationListResponse(items);
    }

    @Transactional
    public ClassificationView create(ClassificationRequest request, AuditContext context) {
        NormalizedClassification normalized = normalize(request);
        if (classificationRepository.existsByCode(normalized.code())) {
            throw new ConflictException("classification code already exists: " + normalized.code());
        }
        GovClassification classification = new GovClassification();
        apply(classification, normalized);
        GovClassification saved = classificationRepository.saveAndFlush(classification);
        auditService.record(context.success(
                "GOV_CLASSIFICATION_CREATE",
                "classification",
                String.valueOf(saved.getId()),
                "code=" + saved.getCode() + "; kind=" + saved.getKind() + "; rank=" + saved.getRank()));
        return ClassificationView.from(saved);
    }

    @Transactional
    public ClassificationView update(long id, ClassificationRequest request, AuditContext context) {
        GovClassification classification = find(id);
        NormalizedClassification normalized = normalize(request);
        if (classificationRepository.existsByCodeAndIdNot(normalized.code(), id)) {
            throw new ConflictException("classification code already exists: " + normalized.code());
        }
        apply(classification, normalized);
        GovClassification saved = classificationRepository.saveAndFlush(classification);
        auditService.record(context.success(
                "GOV_CLASSIFICATION_UPDATE",
                "classification",
                String.valueOf(saved.getId()),
                "code=" + saved.getCode() + "; kind=" + saved.getKind() + "; enabled=" + saved.isEnabled()));
        return ClassificationView.from(saved);
    }

    @Transactional
    public void delete(long id, AuditContext context) {
        GovClassification classification = find(id);
        if (assignmentRepository.existsByClassificationId(id)) {
            throw new ConflictException(
                    "classification is still assigned to assets or columns and cannot be deleted: " + id);
        }
        String code = classification.getCode();
        classificationRepository.delete(classification);
        classificationRepository.flush();
        auditService.record(context.success(
                "GOV_CLASSIFICATION_DELETE", "classification", String.valueOf(id), "code=" + code));
    }

    @Transactional(readOnly = true)
    public ClassificationListResponse getAssignments(String targetType, String targetId) {
        String normalizedType = normalizeTargetType(targetType);
        UUID target = parseTargetId(targetId);
        requireTargetExists(normalizedType, target);
        List<GovClassificationAssignment> assignments =
                assignmentRepository.findByTargetTypeAndTargetId(normalizedType, target);
        return new ClassificationListResponse(toViews(assignments));
    }

    /**
     * Replaces the complete classification set of one asset or column.
     */
    @Transactional
    public ClassificationListResponse assign(AssignClassificationsRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String targetType = normalizeTargetType(request.targetType());
        UUID targetId = parseTargetId(request.targetId());
        requireTargetExists(targetType, targetId);
        List<Long> requestedIds = request.classificationIds() == null
                ? List.of()
                : request.classificationIds();
        if (requestedIds.stream().anyMatch(java.util.Objects::isNull)) {
            throw new BadRequestException("classificationIds must not contain null");
        }
        List<Long> distinctIds = requestedIds.stream().distinct().sorted().toList();
        List<GovClassification> found = distinctIds.isEmpty()
                ? List.of()
                : classificationRepository.findAllById(distinctIds);
        if (found.size() != distinctIds.size()) {
            Set<Long> foundIds = found.stream().map(GovClassification::getId).collect(Collectors.toSet());
            List<Long> missing = distinctIds.stream().filter(id -> !foundIds.contains(id)).toList();
            throw new BadRequestException("unknown classificationIds: " + missing);
        }
        String actor = truncate(context == null ? null : context.actor(), MAX_ACTOR_LENGTH);
        assignmentRepository.deleteByTarget(targetType, targetId);
        Instant now = Instant.now();
        List<GovClassificationAssignment> rows = new ArrayList<>();
        for (Long classificationId : distinctIds) {
            rows.add(new GovClassificationAssignment(targetType, targetId, classificationId, actor, now));
        }
        if (!rows.isEmpty()) {
            assignmentRepository.saveAll(rows);
            assignmentRepository.flush();
        }
        List<ClassificationView> views = found.stream().sorted(ORDER).map(ClassificationView::from).toList();
        auditService.record(context.success(
                "GOV_CLASSIFICATION_ASSIGN",
                "classification",
                targetId.toString(),
                "targetType=" + targetType + "; classificationIds=" + distinctIds));
        return new ClassificationListResponse(views);
    }

    private List<ClassificationView> toViews(List<GovClassificationAssignment> assignments) {
        if (assignments.isEmpty()) {
            return List.of();
        }
        Set<Long> ids = assignments.stream()
                .map(GovClassificationAssignment::getClassificationId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, GovClassification> byId = classificationRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(GovClassification::getId, Function.identity()));
        return ids.stream()
                .map(byId::get)
                .filter(java.util.Objects::nonNull)
                .sorted(ORDER)
                .map(ClassificationView::from)
                .toList();
    }

    private GovClassification find(long id) {
        return classificationRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("classification not found: " + id));
    }

    private void requireTargetExists(String targetType, UUID targetId) {
        if (GovClassificationAssignment.TARGET_ASSET.equals(targetType)) {
            if (!assetRepository.existsById(targetId)) {
                throw new NotFoundException("asset not found: " + targetId);
            }
        } else if (!columnRepository.existsById(targetId)) {
            throw new NotFoundException("column not found: " + targetId);
        }
    }

    private static String normalizeTargetType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException("targetType must not be blank");
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if (!GovClassificationAssignment.TARGET_ASSET.equals(normalized)
                && !GovClassificationAssignment.TARGET_COLUMN.equals(normalized)) {
            throw new BadRequestException("targetType must be ASSET or COLUMN");
        }
        return normalized;
    }

    private static UUID parseTargetId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException("targetId must not be blank");
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("targetId must be a valid UUID");
        }
    }

    private static String normalizeKind(String raw) {
        String kind = raw.trim().toUpperCase(Locale.ROOT);
        if (!GovClassification.KIND_CATEGORY.equals(kind) && !GovClassification.KIND_LEVEL.equals(kind)) {
            throw new BadRequestException("kind must be CATEGORY or LEVEL");
        }
        return kind;
    }

    private static NormalizedClassification normalize(ClassificationRequest request) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String code = requireText(request.code(), "code", 64);
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new BadRequestException(
                    "code must start with a letter or digit and contain only letters, digits, '.', '_' or '-'");
        }
        String name = requireText(request.name(), "name", 128);
        String kind = normalizeKind(request.kind());
        int rank = request.rank() == null ? 0 : request.rank();
        String description = optionalText(request.description(), "description", 512);
        boolean enabled = request.enabled() == null || request.enabled();
        return new NormalizedClassification(code, name, kind, rank, description, enabled);
    }

    private static void apply(GovClassification classification, NormalizedClassification normalized) {
        classification.setCode(normalized.code());
        classification.setName(normalized.name());
        classification.setKind(normalized.kind());
        classification.setRank(normalized.rank());
        classification.setDescription(normalized.description());
        classification.setEnabled(normalized.enabled());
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

    private static String truncate(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.length() <= maxLength ? value.trim() : value.substring(0, maxLength);
    }

    private record NormalizedClassification(
            String code, String name, String kind, int rank, String description, boolean enabled) {
    }
}
