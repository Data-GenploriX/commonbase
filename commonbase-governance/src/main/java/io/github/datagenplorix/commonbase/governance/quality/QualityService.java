package io.github.datagenplorix.commonbase.governance.quality;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Quality rule definitions and read-only result queries. Phase 4 only stores
 * rules; executing them and writing {@code gov_quality_result} rows belongs to
 * Phase 5/7.
 */
@Service
public class QualityService {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final QualityRepository repository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public QualityService(
            QualityRepository repository, AuditService auditService, ObjectMapper objectMapper) {
        this.repository = repository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public PageResult<QualityRuleView> listRules(
            UUID assetId, UUID columnId, String ruleTypeRaw, Boolean enabled, int page, int size) {
        PageResult.requireValidPage(page, size);
        QualityRuleType ruleType = ruleTypeRaw == null || ruleTypeRaw.isBlank()
                ? null
                : QualityRuleType.parse(ruleTypeRaw);
        long total = repository.countRules(assetId, columnId, ruleType == null ? null : ruleType.name(), enabled);
        long offset = (long) (page - 1) * size;
        List<QualityRuleView> items = repository
                .findRules(assetId, columnId, ruleType == null ? null : ruleType.name(), enabled, size, offset)
                .stream()
                .map(this::toRuleView)
                .toList();
        return new PageResult<>(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public QualityRuleView getRule(long id) {
        return toRuleView(requireRule(id));
    }

    @Transactional
    public QualityRuleView createRule(QualityRuleRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String name = requireText(request.name(), "name", 256);
        QualityRuleType ruleType = QualityRuleType.parse(request.ruleType());
        if (request.assetId() == null) {
            throw new BadRequestException("assetId is required");
        }
        UUID assetId = request.assetId();
        if (!repository.assetExists(assetId)) {
            throw new BadRequestException("unknown assetId: " + assetId);
        }
        validateColumn(ruleType, assetId, request.columnId());
        QualitySeverity severity = request.severity() == null
                ? QualitySeverity.ERROR
                : QualitySeverity.parse(request.severity());
        boolean enabled = request.enabled() == null || request.enabled();
        String params = normalizeParams(request.params());
        String description = optionalText(request.description(), 1024, "description");

        long id = repository.insertRule(
                assetId,
                request.columnId(),
                name,
                ruleType.name(),
                params,
                severity.name(),
                enabled,
                description,
                context.actor());
        auditService.record(context.success(
                "GOV_QUALITY_RULE_CREATE",
                "quality_rule",
                String.valueOf(id),
                "name=" + name + "; ruleType=" + ruleType + "; assetId=" + assetId
                        + "; columnId=" + request.columnId()));
        return toRuleView(requireRule(id));
    }

    @Transactional
    public QualityRuleView updateRule(long id, QualityRuleRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        QualityRepository.RuleRow current = requireRule(id);
        QualityRuleType currentType = QualityRuleType.parse(current.ruleType());
        QualityRuleType ruleType = request.ruleType() == null
                ? currentType
                : QualityRuleType.parse(request.ruleType());
        UUID assetId = request.assetId() == null ? current.assetId() : request.assetId();
        if (!repository.assetExists(assetId)) {
            throw new BadRequestException("unknown assetId: " + assetId);
        }
        String name = request.name() == null
                ? current.name()
                : requireText(request.name(), "name", 256);
        UUID columnId;
        if (ruleType == QualityRuleType.ROW_COUNT) {
            if (request.columnId() != null) {
                throw new BadRequestException("columnId must be null for ROW_COUNT rules");
            }
            columnId = null;
        } else if (request.columnId() != null) {
            columnId = request.columnId();
        } else if (currentType != QualityRuleType.ROW_COUNT && current.columnId() != null) {
            columnId = current.columnId();
        } else {
            throw new BadRequestException("columnId is required for " + ruleType + " rules");
        }
        validateColumn(ruleType, assetId, columnId);
        QualitySeverity severity = request.severity() == null
                ? QualitySeverity.parse(current.severity())
                : QualitySeverity.parse(request.severity());
        boolean enabled = request.enabled() == null ? current.enabled() : request.enabled();
        String params = request.params() == null
                ? (current.params() == null ? "{}" : current.params())
                : normalizeParams(request.params());
        String description = request.description() == null
                ? current.description()
                : optionalText(request.description(), 1024, "description");

        repository.updateRule(
                id, assetId, columnId, name, ruleType.name(), params, severity.name(), enabled,
                description, context.actor());
        auditService.record(context.success(
                "GOV_QUALITY_RULE_UPDATE",
                "quality_rule",
                String.valueOf(id),
                "name=" + name + "; ruleType=" + ruleType + "; assetId=" + assetId
                        + "; columnId=" + columnId + "; enabled=" + enabled));
        return toRuleView(requireRule(id));
    }

    @Transactional
    public void deleteRule(long id, AuditContext context) {
        QualityRepository.RuleRow current = requireRule(id);
        repository.deleteRule(id);
        auditService.record(context.success(
                "GOV_QUALITY_RULE_DELETE",
                "quality_rule",
                String.valueOf(id),
                "name=" + current.name() + "; ruleType=" + current.ruleType()));
    }

    @Transactional(readOnly = true)
    public PageResult<QualityResultView> listResults(
            Long ruleId, String statusRaw, int page, int size) {
        PageResult.requireValidPage(page, size);
        QualityResultStatus status = QualityResultStatus.parse(statusRaw);
        long total = repository.countResults(ruleId, status == null ? null : status.name());
        long offset = (long) (page - 1) * size;
        List<QualityResultView> items = repository
                .findResults(ruleId, status == null ? null : status.name(), size, offset)
                .stream()
                .map(this::toResultView)
                .toList();
        return new PageResult<>(items, total, page, size);
    }

    private void validateColumn(QualityRuleType ruleType, UUID assetId, UUID columnId) {
        if (ruleType == QualityRuleType.ROW_COUNT) {
            if (columnId != null) {
                throw new BadRequestException("columnId must be null for ROW_COUNT rules");
            }
            return;
        }
        if (columnId == null) {
            throw new BadRequestException("columnId is required for " + ruleType + " rules");
        }
        UUID owner = repository.findColumnAssetId(columnId)
                .orElseThrow(() -> new BadRequestException("unknown columnId: " + columnId));
        if (!owner.equals(assetId)) {
            throw new BadRequestException("columnId does not belong to assetId: " + columnId);
        }
    }

    private QualityRepository.RuleRow requireRule(long id) {
        return repository.findRule(id)
                .orElseThrow(() -> new NotFoundException("quality rule not found: " + id));
    }

    private String normalizeParams(JsonNode raw) {
        if (raw == null || raw.isNull()) {
            return "{}";
        }
        JsonNode node = raw;
        if (node.isString()) {
            String text = node.asString().trim();
            if (text.isEmpty()) {
                return "{}";
            }
            try {
                node = objectMapper.readTree(text);
            } catch (JacksonException exception) {
                throw new BadRequestException("params must be a JSON object");
            }
        }
        if (node == null || !node.isObject()) {
            throw new BadRequestException("params must be a JSON object");
        }
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JacksonException exception) {
            throw new BadRequestException("params must be a JSON object");
        }
    }

    private Map<String, Object> toJsonObject(String text, boolean emptyForMissing) {
        if (text == null || text.isBlank()) {
            return emptyForMissing ? Map.of() : null;
        }
        try {
            JsonNode node = objectMapper.readTree(text);
            if (node != null && node.isObject()) {
                return objectMapper.convertValue(node, MAP_TYPE);
            }
        } catch (JacksonException ignored) {
            // fall through: malformed stored JSON is reported as missing
        }
        return emptyForMissing ? Map.of() : null;
    }

    private QualityRuleView toRuleView(QualityRepository.RuleRow row) {
        return new QualityRuleView(
                row.id(),
                row.assetId(),
                row.columnId(),
                row.name(),
                row.ruleType(),
                toJsonObject(row.params(), true),
                row.severity(),
                row.enabled(),
                row.description(),
                row.createdAt(),
                row.updatedAt());
    }

    private QualityResultView toResultView(QualityRepository.ResultRow row) {
        return new QualityResultView(
                row.id(),
                row.ruleId(),
                row.runId(),
                row.status(),
                row.passed(),
                toJsonObject(row.metrics(), false),
                row.message(),
                row.checkedAt());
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
}
