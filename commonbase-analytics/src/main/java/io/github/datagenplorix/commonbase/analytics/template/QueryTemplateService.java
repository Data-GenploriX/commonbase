package io.github.datagenplorix.commonbase.analytics.template;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.analytics.common.AnalyticsText;
import io.github.datagenplorix.commonbase.analytics.dataset.Dataset;
import io.github.datagenplorix.commonbase.analytics.dataset.DatasetRepository;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinition;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinitionLoader;
import io.github.datagenplorix.commonbase.analytics.query.DatasetFieldBinding;
import io.github.datagenplorix.commonbase.analytics.query.FilterRequest;
import io.github.datagenplorix.commonbase.analytics.query.QueryDefinition;
import io.github.datagenplorix.commonbase.analytics.query.QueryBindings;
import io.github.datagenplorix.commonbase.analytics.query.QueryPlanBuilder;
import io.github.datagenplorix.commonbase.analytics.query.SortRequest;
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
 * Query template CRUD. A template stores only a query plan (fields, filters,
 * sort) for one dataset; it never executes SQL and never changes data
 * permissions. Definitions are validated against the dataset's fields with the
 * same {@link QueryPlanBuilder} used by real queries (whitelisted operators,
 * field ownership, value shapes, directions).
 *
 * <p>Hidden-field boundary: the stored definition is not changed, but every
 * template returned to a caller (list/get/create/update response) is filtered
 * for that caller's QUERY data policies: fields denied on the frozen
 * {@code [DATASET, TABLE, COLUMN]} path are removed from {@code fields}, and
 * filter/sort entries referencing them are removed as well. Masked fields are
 * retained (they are visible with {@code masked=true} in the dataset detail);
 * stale field ids that no longer belong to the dataset are also omitted. The
 * endpoint authority stays {@code analytics:template:read/manage}.</p>
 */
@Service
public class QueryTemplateService {

    private static final Set<String> DEFINITION_KEYS = Set.of("fields", "filters", "sort");
    private static final Set<String> FILTER_KEYS = Set.of("fieldId", "operator", "value");
    private static final Set<String> SORT_KEYS = Set.of("fieldId", "direction");
    private static final int MAX_DEFINITION_LENGTH = 65536;

    private final QueryTemplateRepository templateRepository;
    private final DatasetRepository datasetRepository;
    private final DatasetDefinitionLoader definitionLoader;
    private final QueryPlanBuilder planBuilder;
    private final PermissionEvaluator permissionEvaluator;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public QueryTemplateService(
            QueryTemplateRepository templateRepository,
            DatasetRepository datasetRepository,
            DatasetDefinitionLoader definitionLoader,
            QueryPlanBuilder planBuilder,
            PermissionEvaluator permissionEvaluator,
            AuditService auditService,
            ObjectMapper objectMapper) {
        this.templateRepository = templateRepository;
        this.datasetRepository = datasetRepository;
        this.definitionLoader = definitionLoader;
        this.planBuilder = planBuilder;
        this.permissionEvaluator = permissionEvaluator;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public PageResult<QueryTemplateView> list(
            UUID datasetId, String keyword, int page, int size, String username) {
        PageResult.requireValidPage(page, size);
        String trimmedKeyword = keyword == null ? "" : keyword.trim();
        Specification<QueryTemplate> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (datasetId != null) {
                predicates.add(builder.equal(root.get("datasetId"), datasetId));
            }
            if (!trimmedKeyword.isEmpty()) {
                String pattern = "%" + escapeLike(trimmedKeyword.toLowerCase(java.util.Locale.ROOT)) + "%";
                predicates.add(builder.or(
                        builder.like(builder.lower(root.get("name")), pattern, '\\'),
                        builder.like(builder.lower(root.get("description")), pattern, '\\')));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        Page<QueryTemplate> result = templateRepository.findAll(
                specification,
                PageRequest.of(page - 1, size, Sort.by(Sort.Order.asc("name"), Sort.Order.asc("id"))));
        Map<UUID, DatasetDefinition> definitions = new HashMap<>();
        List<QueryTemplateView> items = new ArrayList<>();
        for (QueryTemplate template : result.getContent()) {
            DatasetDefinition definition = definitions.computeIfAbsent(
                    template.getDatasetId(), definitionLoader::load);
            items.add(toView(template, definition, username));
        }
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    @Transactional(readOnly = true)
    public QueryTemplateView get(UUID id, String username) {
        QueryTemplate template = requireTemplate(id);
        DatasetDefinition definition = definitionLoader.load(template.getDatasetId());
        return toView(template, definition, username);
    }

    @Transactional
    public QueryTemplateView create(QueryTemplateRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        if (request.datasetId() == null) {
            throw new BadRequestException("datasetId is required");
        }
        Dataset dataset = requireDataset(request.datasetId());
        DatasetDefinition datasetDefinition = definitionLoader.load(dataset.getId());
        String name = AnalyticsText.requireText(request.name(), "name", 256);
        String description = AnalyticsText.optionalText(request.description(), "description", 1024);
        QueryDefinition definition = validateDefinition(request.definition(), datasetDefinition);
        if (templateRepository.existsByDatasetIdAndName(dataset.getId(), name)) {
            throw new ConflictException(
                    "template name already exists for dataset " + dataset.getId() + ": " + name);
        }
        String actor = AnalyticsText.actor(context == null ? null : context.actor(), 64);
        UUID id = UUID.randomUUID();
        QueryTemplate template = new QueryTemplate(
                id, dataset.getId(), name, description, canonicalJson(definition), actor);
        templateRepository.saveAndFlush(template);
        auditService.record(context.success(
                "ANA_TEMPLATE_CREATE",
                "query_template",
                id.toString(),
                "datasetId=" + dataset.getId() + "; name=" + name
                        + "; fields=" + definition.fields().size()
                        + "; filters=" + definition.filters().size()
                        + "; sort=" + definition.sort().size()));
        return toView(template, datasetDefinition, effectiveUsername(context));
    }

    @Transactional
    public QueryTemplateView update(UUID id, QueryTemplateRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        QueryTemplate template = requireTemplate(id);
        if (request.datasetId() != null && !request.datasetId().equals(template.getDatasetId())) {
            throw new BadRequestException("datasetId cannot be changed for template " + id);
        }
        Dataset dataset = requireDataset(template.getDatasetId());
        DatasetDefinition datasetDefinition = definitionLoader.load(dataset.getId());
        if (request.name() != null) {
            String name = AnalyticsText.requireText(request.name(), "name", 256);
            if (!name.equals(template.getName())
                    && templateRepository.existsByDatasetIdAndNameAndIdNot(
                            template.getDatasetId(), name, id)) {
                throw new ConflictException(
                        "template name already exists for dataset " + dataset.getId() + ": " + name);
            }
            template.setName(name);
        }
        if (request.description() != null) {
            template.setDescription(
                    AnalyticsText.optionalText(request.description(), "description", 1024));
        }
        if (request.definition() != null && !request.definition().isNull()) {
            QueryDefinition definition = validateDefinition(request.definition(), datasetDefinition);
            template.setDefinition(canonicalJson(definition));
        }
        String actor = AnalyticsText.actor(context == null ? null : context.actor(), 64);
        template.setUpdatedBy(actor);
        template.setUpdatedAt(Instant.now());
        templateRepository.saveAndFlush(template);
        auditService.record(context.success(
                "ANA_TEMPLATE_UPDATE",
                "query_template",
                id.toString(),
                "datasetId=" + dataset.getId() + "; name=" + template.getName()));
        return toView(template, datasetDefinition, effectiveUsername(context));
    }

    @Transactional
    public void delete(UUID id, AuditContext context) {
        QueryTemplate template = requireTemplate(id);
        templateRepository.delete(template);
        templateRepository.flush();
        auditService.record(context.success(
                "ANA_TEMPLATE_DELETE",
                "query_template",
                id.toString(),
                "datasetId=" + template.getDatasetId() + "; name=" + template.getName()));
    }

    // ------------------------------------------------------------------

    private QueryDefinition validateDefinition(JsonNode node, DatasetDefinition definition) {
        if (node == null || node.isNull() || !node.isObject()) {
            throw new BadRequestException(
                    "definition must be a JSON object with fields, filters and sort");
        }
        rejectUnknownProperties(node, DEFINITION_KEYS, "definition");
        JsonNode filtersNode = node.get("filters");
        if (filtersNode != null && !filtersNode.isNull()) {
            if (!filtersNode.isArray()) {
                throw new BadRequestException("definition.filters must be an array");
            }
            for (JsonNode filterNode : filtersNode) {
                if (filterNode == null || !filterNode.isObject()) {
                    throw new BadRequestException("definition.filters entries must be objects");
                }
                rejectUnknownProperties(filterNode, FILTER_KEYS, "definition.filters");
            }
        }
        JsonNode sortNode = node.get("sort");
        if (sortNode != null && !sortNode.isNull()) {
            if (!sortNode.isArray()) {
                throw new BadRequestException("definition.sort must be an array");
            }
            for (JsonNode sortEntry : sortNode) {
                if (sortEntry == null || !sortEntry.isObject()) {
                    throw new BadRequestException("definition.sort entries must be objects");
                }
                rejectUnknownProperties(sortEntry, SORT_KEYS, "definition.sort");
            }
        }
        if (node.toString().length() > MAX_DEFINITION_LENGTH) {
            throw new BadRequestException(
                    "definition must be at most " + MAX_DEFINITION_LENGTH + " characters");
        }
        QueryDefinition parsed;
        try {
            parsed = objectMapper.treeToValue(node, QueryDefinition.class);
        } catch (JacksonException exception) {
            throw new BadRequestException("definition is malformed: " + exception.getOriginalMessage());
        }
        QueryDefinition normalized = new QueryDefinition(
                parsed.fields() == null ? List.of() : parsed.fields(),
                parsed.filters() == null ? List.of() : parsed.filters(),
                parsed.sort() == null ? List.of() : parsed.sort());
        // Builds (but does not execute) the same plan a real query would use:
        // validates field ownership, operator whitelist, value shape, sort
        // direction and active governance columns.
        planBuilder.buildDatasetQuery(
                definition,
                normalized.fields(),
                normalized.filters(),
                normalized.sort(),
                1,
                1,
                false);
        return normalized;
    }

    private static void rejectUnknownProperties(JsonNode node, Set<String> allowed, String location) {
        Iterator<String> names = node.propertyNames().iterator();
        while (names.hasNext()) {
            String name = names.next();
            if (!allowed.contains(name)) {
                throw new BadRequestException(location + " contains unsupported property: " + name);
            }
        }
    }

    private String canonicalJson(QueryDefinition definition) {
        try {
            return objectMapper.writeValueAsString(definition);
        } catch (JacksonException exception) {
            throw new IllegalStateException("failed to serialize query template definition", exception);
        }
    }

    private QueryDefinition readDefinition(QueryTemplate template) {
        try {
            QueryDefinition definition = objectMapper.readValue(template.getDefinition(), QueryDefinition.class);
            return new QueryDefinition(
                    definition.fields() == null ? List.of() : definition.fields(),
                    definition.filters() == null ? List.of() : definition.filters(),
                    definition.sort() == null ? List.of() : definition.sort());
        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "stored definition of template " + template.getId() + " is not valid JSON", exception);
        }
    }

    private QueryTemplateView toView(
            QueryTemplate template, DatasetDefinition definition, String username) {
        QueryDefinition visibleDefinition = filterHiddenFields(
                readDefinition(template), definition, username);
        return new QueryTemplateView(
                template.getId(),
                template.getDatasetId(),
                definition.name(),
                template.getName(),
                template.getDescription(),
                visibleDefinition,
                template.getCreatedBy(),
                template.getUpdatedBy(),
                template.getCreatedAt(),
                template.getUpdatedAt());
    }

    /**
     * Removes fields (and filters/sort entries referencing them) that the
     * caller cannot QUERY on the frozen dataset path. Masked fields and
     * ALLOW fields stay visible; stale field ids no longer present on the
     * dataset are omitted as well. The stored template is never modified.
     */
    private QueryDefinition filterHiddenFields(
            QueryDefinition stored, DatasetDefinition definition, String username) {
        String user = username == null || username.isBlank() ? "anonymous" : username;
        java.util.Set<UUID> visibleFieldIds = new java.util.HashSet<>();
        for (DatasetFieldBinding binding : definition.fields()) {
            PermissionDecision decision = permissionEvaluator.evaluate(
                    user, "QUERY", QueryBindings.columnPath(definition, binding));
            if (decision.effect() != PolicyEffect.DENY) {
                visibleFieldIds.add(binding.fieldId());
            }
        }
        List<UUID> fields = stored.fields().stream()
                .filter(visibleFieldIds::contains)
                .toList();
        List<FilterRequest> filters = stored.filters().stream()
                .filter(filter -> filter != null
                        && filter.fieldId() != null
                        && visibleFieldIds.contains(filter.fieldId()))
                .toList();
        List<SortRequest> sort = stored.sort().stream()
                .filter(entry -> entry != null
                        && entry.fieldId() != null
                        && visibleFieldIds.contains(entry.fieldId()))
                .toList();
        return new QueryDefinition(fields, filters, sort);
    }

    private static String effectiveUsername(AuditContext context) {
        if (context != null && context.actor() != null && !context.actor().isBlank()) {
            return context.actor();
        }
        return "system";
    }

    private QueryTemplate requireTemplate(UUID id) {
        if (id == null) {
            throw new BadRequestException("template id is required");
        }
        return templateRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("query template not found: " + id));
    }

    private Dataset requireDataset(UUID id) {
        return datasetRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("dataset not found: " + id));
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
