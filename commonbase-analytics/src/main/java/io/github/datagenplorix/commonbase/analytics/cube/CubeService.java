package io.github.datagenplorix.commonbase.analytics.cube;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import io.github.datagenplorix.commonbase.analytics.dataset.Dataset;
import io.github.datagenplorix.commonbase.analytics.dataset.DatasetRepository;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinition;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinitionLoader;
import io.github.datagenplorix.commonbase.analytics.query.DatasetFieldBinding;
import io.github.datagenplorix.commonbase.analytics.query.QueryBindings;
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
 * Cube CRUD: a cube binds one dataset and declares named dimensions and
 * measures over that dataset's fields.
 *
 * <p>Rule summary:</p>
 * <ul>
 *   <li>dimension/measure field ids must belong to the cube's dataset;</li>
 *   <li>names are unique across dimensions and measures (case-insensitive);</li>
 *   <li>at least one dimension or measure is required; a measures-only cube is
 *       valid;</li>
 *   <li>aggregations are limited to SUM/COUNT/AVG/MIN/MAX;</li>
 *   <li>dimension/measure UUIDs are stable across updates: entries with an id
 *       are kept, entries without an id are added, existing entries missing
 *       from a provided array are deleted;</li>
 *   <li>deleting a cube still referenced by a dashboard widget is rejected
 *       with 409 (widgets are never cascaded or silently rewritten).</li>
 * </ul>
 *
 * <p>Data permission boundaries for cube definitions:</p>
 * <ul>
 *   <li>Cube detail (and the detail returned by create/update) evaluates every
 *       referenced field for the current user on the complete
 *       {@link QueryBindings#columnPath(DatasetDefinition, DatasetFieldBinding)}
 *       path with action QUERY. For physical bases that is the frozen
 *       {@code [DATASET, TABLE, COLUMN]} path; for logical-model and wide-table
 *       bases it also includes the physical source columns (model mapping /
 *       wide-table lineage and the materialized target column), so a DENY on an
 *       underlying physical column hides the field. A DENY keeps the
 *       dimension/measure id and name (the front-end contract keeps them) but
 *       hides {@code fieldName} (returns {@code null}) so the hidden dataset
 *       field is not disclosed.</li>
 *   <li>Create/update reject with 403 when a requested dimension/measure
 *       references a field whose QUERY evaluation on the same complete path
 *       (including physical source columns) is DENY. Metadata-only updates (no
 *       dimensions/measures arrays) remain allowed and their response still
 *       hides denied field names.</li>
 *   <li>Update and delete lock the cube row ({@code findByIdForUpdate}) so the
 *       cross-dimension/measure name uniqueness checks are serialized per
 *       cube even with concurrent writers.</li>
 * </ul>
 *
 * <p>Removing a dimension/measure that a widget references is allowed; the
 * widget keeps its configuration and a later cube query fails with 400
 * because the selection no longer belongs to the cube.</p>
 */
@Service
public class CubeService {

    private static final Pattern CODE_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*");
    private static final int MAX_ITEMS = 200;
    /**
     * Dimension/measure names become SQL result column aliases; PostgreSQL
     * identifiers are limited to 63 bytes, so the aliases are bounded the same
     * way as dataset field aliases.
     */
    private static final int MAX_OUTPUT_NAME_BYTES = 63;

    private final CubeRepository cubeRepository;
    private final CubeDimensionRepository dimensionRepository;
    private final CubeMeasureRepository measureRepository;
    private final DatasetRepository datasetRepository;
    private final DatasetDefinitionLoader definitionLoader;
    private final PermissionEvaluator permissionEvaluator;
    private final AuditService auditService;
    private final JdbcTemplate jdbcTemplate;

    public CubeService(
            CubeRepository cubeRepository,
            CubeDimensionRepository dimensionRepository,
            CubeMeasureRepository measureRepository,
            DatasetRepository datasetRepository,
            DatasetDefinitionLoader definitionLoader,
            PermissionEvaluator permissionEvaluator,
            AuditService auditService,
            JdbcTemplate jdbcTemplate) {
        this.cubeRepository = cubeRepository;
        this.dimensionRepository = dimensionRepository;
        this.measureRepository = measureRepository;
        this.datasetRepository = datasetRepository;
        this.definitionLoader = definitionLoader;
        this.permissionEvaluator = permissionEvaluator;
        this.auditService = auditService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public PageResult<CubeView> list(String keyword, Boolean enabled, int page, int size) {
        PageResult.requireValidPage(page, size);
        String trimmedKeyword = keyword == null ? "" : keyword.trim();
        Specification<Cube> specification = (root, query, builder) -> {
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
        Page<Cube> result = cubeRepository.findAll(
                specification,
                PageRequest.of(page - 1, size, Sort.by(Sort.Order.asc("code"), Sort.Order.asc("id"))));
        Map<UUID, String> datasetNames = datasetNames(result.getContent());
        List<CubeView> items = new ArrayList<>();
        for (Cube cube : result.getContent()) {
            items.add(new CubeView(
                    cube.getId(),
                    cube.getCode(),
                    cube.getName(),
                    cube.getDescription(),
                    cube.getDatasetId(),
                    datasetNames.get(cube.getDatasetId()),
                    cube.isEnabled(),
                    dimensionRepository.countByCubeId(cube.getId()),
                    measureRepository.countByCubeId(cube.getId()),
                    cube.getCreatedAt(),
                    cube.getUpdatedAt()));
        }
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    /**
     * Cube detail for the current user. Dimension/measure ids and names are
     * always returned, but {@code fieldName} is {@code null} when the current
     * user has a QUERY DENY on the referenced dataset field's complete
     * {@link QueryBindings#columnPath(DatasetDefinition, DatasetFieldBinding)}
     * path (including the physical source columns for logical-model and
     * wide-table bases).
     */
    @Transactional(readOnly = true)
    public CubeDetailView get(UUID id, String username) {
        Cube cube = requireCube(id);
        List<CubeDimension> dimensions =
                dimensionRepository.findByCubeIdOrderByOrdinalPositionAscNameAsc(id);
        List<CubeMeasure> measures =
                measureRepository.findByCubeIdOrderByOrdinalPositionAscNameAsc(id);
        DatasetDefinition definition = definitionLoader.load(cube.getDatasetId());
        String user = username == null || username.isBlank() ? "anonymous" : username.trim();
        List<CubeDimensionView> dimensionViews = new ArrayList<>(dimensions.size());
        for (CubeDimension dimension : dimensions) {
            dimensionViews.add(new CubeDimensionView(
                    dimension.getId(),
                    dimension.getName(),
                    dimension.getFieldId(),
                    visibleFieldName(user, definition, dimension.getFieldId()),
                    dimension.getDescription(),
                    dimension.getOrdinalPosition()));
        }
        List<CubeMeasureView> measureViews = new ArrayList<>(measures.size());
        for (CubeMeasure measure : measures) {
            measureViews.add(new CubeMeasureView(
                    measure.getId(),
                    measure.getName(),
                    measure.getFieldId(),
                    visibleFieldName(user, definition, measure.getFieldId()),
                    measure.getAggregation(),
                    measure.getDescription(),
                    measure.getOrdinalPosition()));
        }
        return new CubeDetailView(
                cube.getId(),
                cube.getCode(),
                cube.getName(),
                cube.getDescription(),
                cube.getDatasetId(),
                definition.name(),
                cube.isEnabled(),
                dimensionViews.size(),
                measureViews.size(),
                cube.getCreatedAt(),
                cube.getUpdatedAt(),
                dimensionViews,
                measureViews);
    }

    @Transactional
    public CubeDetailView create(CreateCubeRequest request, AuditContext context) {
        return create(request, context == null ? null : context.actor(), context);
    }

    /**
     * Create overload used by the controller with the authenticated username.
     * The username is needed for the QUERY data-policy DENY guard on the
     * referenced dataset fields and for hiding denied field names in the
     * response.
     */
    @Transactional
    public CubeDetailView create(CreateCubeRequest request, String username, AuditContext context) {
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
        if (request.datasetId() == null) {
            throw new BadRequestException("datasetId is required");
        }
        Dataset dataset = datasetRepository.findById(request.datasetId())
                .orElseThrow(() -> new BadRequestException("unknown datasetId: " + request.datasetId()));
        DatasetDefinition definition = definitionLoader.load(dataset.getId());
        Map<UUID, DatasetFieldBinding> fields = definition.fieldsById();
        Set<String> names = new LinkedHashSet<>();
        List<DimensionAdd> dimensionAdds = validateNewDimensions(request.dimensions(), fields, names);
        List<MeasureAdd> measureAdds = validateNewMeasures(request.measures(), fields, names);
        if (dimensionAdds.isEmpty() && measureAdds.isEmpty()) {
            throw new BadRequestException("at least one dimension or measure is required");
        }
        if (cubeRepository.existsByCode(code)) {
            throw new ConflictException("cube code already exists: " + code);
        }
        assertFieldsAllowed(definition, referencedFieldIds(dimensionAdds, measureAdds), requester);
        boolean enabled = request.enabled() == null || request.enabled();
        String actor = AnalyticsText.actor(requester, 64);
        UUID id = UUID.randomUUID();
        Cube cube = new Cube(id, code, name, description, dataset.getId(), enabled, actor);
        cubeRepository.save(cube);
        for (DimensionAdd add : dimensionAdds) {
            dimensionRepository.save(new CubeDimension(
                    add.id(), id, add.fieldId(), add.name(), add.description(), add.ordinalPosition()));
        }
        for (MeasureAdd add : measureAdds) {
            measureRepository.save(new CubeMeasure(
                    add.id(),
                    id,
                    add.fieldId(),
                    add.name(),
                    add.aggregation().name(),
                    add.description(),
                    add.ordinalPosition()));
        }
        dimensionRepository.flush();
        measureRepository.flush();
        cubeRepository.flush();
        auditService.record(context.success(
                "ANA_CUBE_CREATE",
                "cube",
                id.toString(),
                "code=" + code + "; name=" + name + "; datasetId=" + dataset.getId()
                        + "; enabled=" + enabled + "; dimensionCount=" + dimensionAdds.size()
                        + "; measureCount=" + measureAdds.size()));
        return get(id, requester);
    }

    @Transactional
    public CubeDetailView update(UUID id, UpdateCubeRequest request, AuditContext context) {
        return update(id, request, context == null ? null : context.actor(), context);
    }

    /**
     * Update overload used by the controller with the authenticated username.
     * The cube row is locked for the whole transaction (serializing name
     * uniqueness checks and child synchronization); provided dimensions/measures
     * may not reference fields the user cannot QUERY (403). Metadata-only
     * updates do not evaluate field policies and stay allowed.
     */
    @Transactional
    public CubeDetailView update(
            UUID id, UpdateCubeRequest request, String username, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String requester = effectiveUsername(username, context);
        Cube cube = requireCubeForUpdate(id);
        if (request.name() != null) {
            cube.setName(AnalyticsText.requireText(request.name(), "name", 256));
        }
        if (request.description() != null) {
            cube.setDescription(AnalyticsText.optionalText(request.description(), "description", 1024));
        }
        if (request.enabled() != null) {
            cube.setEnabled(request.enabled());
        }
        DatasetDefinition definition = definitionLoader.load(cube.getDatasetId());
        Map<UUID, DatasetFieldBinding> fields = definition.fieldsById();
        List<CubeDimension> existingDimensions =
                dimensionRepository.findByCubeIdOrderByOrdinalPositionAscNameAsc(id);
        List<CubeMeasure> existingMeasures =
                measureRepository.findByCubeIdOrderByOrdinalPositionAscNameAsc(id);
        DimensionPlan dimensionPlan = planDimensions(existingDimensions, request.dimensions(), fields);
        MeasurePlan measurePlan = planMeasures(existingMeasures, request.measures(), fields);

        // Names must be unique across dimensions and measures of the final
        // state, so entries kept from an omitted array participate too.
        Set<String> names = new LinkedHashSet<>();
        for (String dimensionName : dimensionPlan.names()) {
            requireUniqueName(names, dimensionName);
        }
        for (String measureName : measurePlan.names()) {
            requireUniqueName(names, measureName);
        }
        long finalDimensions = existingDimensions.size() - dimensionPlan.deletes().size()
                + dimensionPlan.adds().size();
        long finalMeasures = existingMeasures.size() - measurePlan.deletes().size()
                + measurePlan.adds().size();
        if (finalDimensions + finalMeasures == 0) {
            throw new BadRequestException("at least one dimension or measure is required");
        }
        Set<UUID> referencedFieldIds = new LinkedHashSet<>();
        referencedFieldIds.addAll(referencedFieldIds(dimensionPlan));
        referencedFieldIds.addAll(referencedFieldIds(measurePlan));
        assertFieldsAllowed(definition, referencedFieldIds, requester);

        applyDimensionPlan(cube, dimensionPlan);
        applyMeasurePlan(cube, measurePlan);
        String actor = AnalyticsText.actor(requester, 64);
        cube.setUpdatedBy(actor);
        cube.setUpdatedAt(Instant.now());
        cubeRepository.saveAndFlush(cube);
        auditService.record(context.success(
                "ANA_CUBE_UPDATE",
                "cube",
                id.toString(),
                "code=" + cube.getCode() + "; name=" + cube.getName()
                        + "; enabled=" + cube.isEnabled() + "; dimensionCount=" + finalDimensions
                        + "; measureCount=" + finalMeasures));
        return get(id, requester);
    }

    @Transactional
    public void delete(UUID id, AuditContext context) {
        Cube cube = requireCubeForUpdate(id);
        String dashboardCode = dashboardUsingCube(id);
        if (dashboardCode != null) {
            throw new ConflictException(
                    "cube is referenced by dashboard " + dashboardCode + " and cannot be deleted");
        }
        List<CubeDimension> dimensions =
                dimensionRepository.findByCubeIdOrderByOrdinalPositionAscNameAsc(id);
        List<CubeMeasure> measures =
                measureRepository.findByCubeIdOrderByOrdinalPositionAscNameAsc(id);
        dimensionRepository.deleteAll(dimensions);
        measureRepository.deleteAll(measures);
        dimensionRepository.flush();
        measureRepository.flush();
        cubeRepository.delete(cube);
        cubeRepository.flush();
        auditService.record(context.success(
                "ANA_CUBE_DELETE",
                "cube",
                id.toString(),
                "code=" + cube.getCode() + "; name=" + cube.getName()
                        + "; datasetId=" + cube.getDatasetId() + "; dimensionCount=" + dimensions.size()
                        + "; measureCount=" + measures.size()));
    }

    // ------------------------------------------------------------------
    // Dimension / measure validation and synchronization
    // ------------------------------------------------------------------

    private List<DimensionAdd> validateNewDimensions(
            List<CubeDimensionRequest> requests,
            Map<UUID, DatasetFieldBinding> fields,
            Set<String> names) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        if (requests.size() > MAX_ITEMS) {
            throw new BadRequestException(
                    "dimensions must contain at most " + MAX_ITEMS + " entries");
        }
        List<DimensionAdd> adds = new ArrayList<>(requests.size());
        int ordinal = 0;
        for (CubeDimensionRequest request : requests) {
            if (request == null) {
                throw new BadRequestException("dimensions must not contain null");
            }
            if (request.id() != null) {
                throw new BadRequestException("dimension id is not allowed when creating a cube");
            }
            String dimensionName = AnalyticsText.requireIdentifier(
                    request.name(), "dimension name", MAX_OUTPUT_NAME_BYTES);
            requireUniqueName(names, dimensionName);
            if (request.fieldId() == null) {
                throw new BadRequestException("fieldId is required for dimension: " + dimensionName);
            }
            requireDatasetField(fields, request.fieldId());
            adds.add(new DimensionAdd(
                    UUID.randomUUID(),
                    request.fieldId(),
                    dimensionName,
                    AnalyticsText.optionalText(request.description(), "description", 1024),
                    ++ordinal));
        }
        return adds;
    }

    private List<MeasureAdd> validateNewMeasures(
            List<CubeMeasureRequest> requests,
            Map<UUID, DatasetFieldBinding> fields,
            Set<String> names) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        if (requests.size() > MAX_ITEMS) {
            throw new BadRequestException(
                    "measures must contain at most " + MAX_ITEMS + " entries");
        }
        List<MeasureAdd> adds = new ArrayList<>(requests.size());
        int ordinal = 0;
        for (CubeMeasureRequest request : requests) {
            if (request == null) {
                throw new BadRequestException("measures must not contain null");
            }
            if (request.id() != null) {
                throw new BadRequestException("measure id is not allowed when creating a cube");
            }
            String measureName = AnalyticsText.requireIdentifier(
                    request.name(), "measure name", MAX_OUTPUT_NAME_BYTES);
            requireUniqueName(names, measureName);
            if (request.fieldId() == null) {
                throw new BadRequestException("fieldId is required for measure: " + measureName);
            }
            requireDatasetField(fields, request.fieldId());
            CubeAggregation aggregation = CubeAggregation.parse(request.aggregation());
            adds.add(new MeasureAdd(
                    UUID.randomUUID(),
                    request.fieldId(),
                    measureName,
                    aggregation,
                    AnalyticsText.optionalText(request.description(), "description", 1024),
                    ++ordinal));
        }
        return adds;
    }

    private DimensionPlan planDimensions(
            List<CubeDimension> existing,
            List<CubeDimensionRequest> requests,
            Map<UUID, DatasetFieldBinding> fields) {
        if (requests == null) {
            return new DimensionPlan(
                    List.of(),
                    List.of(),
                    List.of(),
                    existing.stream().map(CubeDimension::getName).toList());
        }
        if (requests.size() > MAX_ITEMS) {
            throw new BadRequestException(
                    "dimensions must contain at most " + MAX_ITEMS + " entries");
        }
        Map<UUID, CubeDimension> existingById = new LinkedHashMap<>();
        for (CubeDimension dimension : existing) {
            existingById.put(dimension.getId(), dimension);
        }
        Set<UUID> keptIds = new LinkedHashSet<>();
        List<DimensionUpdate> updates = new ArrayList<>();
        List<DimensionAdd> adds = new ArrayList<>();
        List<String> names = new ArrayList<>(requests.size());
        int ordinal = 0;
        for (CubeDimensionRequest request : requests) {
            if (request == null) {
                throw new BadRequestException("dimensions must not contain null");
            }
            CubeDimension current = null;
            if (request.id() != null) {
                current = existingById.get(request.id());
                if (current == null) {
                    throw new BadRequestException("unknown dimension id for cube: " + request.id());
                }
                if (!keptIds.add(request.id())) {
                    throw new BadRequestException("duplicate dimension id: " + request.id());
                }
            }
            String dimensionName;
            if (request.name() == null) {
                dimensionName = current == null ? null : current.getName();
            } else {
                dimensionName = AnalyticsText.requireIdentifier(
                        request.name(), "dimension name", MAX_OUTPUT_NAME_BYTES);
            }
            if (dimensionName == null) {
                throw new BadRequestException("dimension name is required");
            }
            UUID fieldId = request.fieldId() == null
                    ? (current == null ? null : current.getFieldId())
                    : request.fieldId();
            if (fieldId == null) {
                throw new BadRequestException("fieldId is required for dimension: " + dimensionName);
            }
            requireDatasetField(fields, fieldId);
            String dimensionDescription;
            if (request.description() == null) {
                dimensionDescription = current == null ? null : current.getDescription();
            } else {
                dimensionDescription =
                        AnalyticsText.optionalText(request.description(), "description", 1024);
            }
            ordinal++;
            names.add(dimensionName);
            if (current == null) {
                adds.add(new DimensionAdd(
                        UUID.randomUUID(), fieldId, dimensionName, dimensionDescription, ordinal));
            } else {
                updates.add(new DimensionUpdate(
                        current, dimensionName, fieldId, dimensionDescription, ordinal));
            }
        }
        List<CubeDimension> deletes = existing.stream()
                .filter(dimension -> !keptIds.contains(dimension.getId()))
                .toList();
        return new DimensionPlan(deletes, updates, adds, names);
    }

    private MeasurePlan planMeasures(
            List<CubeMeasure> existing,
            List<CubeMeasureRequest> requests,
            Map<UUID, DatasetFieldBinding> fields) {
        if (requests == null) {
            return new MeasurePlan(
                    List.of(),
                    List.of(),
                    List.of(),
                    existing.stream().map(CubeMeasure::getName).toList());
        }
        if (requests.size() > MAX_ITEMS) {
            throw new BadRequestException("measures must contain at most " + MAX_ITEMS + " entries");
        }
        Map<UUID, CubeMeasure> existingById = new LinkedHashMap<>();
        for (CubeMeasure measure : existing) {
            existingById.put(measure.getId(), measure);
        }
        Set<UUID> keptIds = new LinkedHashSet<>();
        List<MeasureUpdate> updates = new ArrayList<>();
        List<MeasureAdd> adds = new ArrayList<>();
        List<String> names = new ArrayList<>(requests.size());
        int ordinal = 0;
        for (CubeMeasureRequest request : requests) {
            if (request == null) {
                throw new BadRequestException("measures must not contain null");
            }
            CubeMeasure current = null;
            if (request.id() != null) {
                current = existingById.get(request.id());
                if (current == null) {
                    throw new BadRequestException("unknown measure id for cube: " + request.id());
                }
                if (!keptIds.add(request.id())) {
                    throw new BadRequestException("duplicate measure id: " + request.id());
                }
            }
            String measureName;
            if (request.name() == null) {
                measureName = current == null ? null : current.getName();
            } else {
                measureName = AnalyticsText.requireIdentifier(
                        request.name(), "measure name", MAX_OUTPUT_NAME_BYTES);
            }
            if (measureName == null) {
                throw new BadRequestException("measure name is required");
            }
            UUID fieldId = request.fieldId() == null
                    ? (current == null ? null : current.getFieldId())
                    : request.fieldId();
            if (fieldId == null) {
                throw new BadRequestException("fieldId is required for measure: " + measureName);
            }
            requireDatasetField(fields, fieldId);
            CubeAggregation aggregation = request.aggregation() == null
                    ? (current == null ? null : CubeAggregation.parse(current.getAggregation()))
                    : CubeAggregation.parse(request.aggregation());
            if (aggregation == null) {
                throw new BadRequestException("aggregation is required for measure: " + measureName);
            }
            String measureDescription;
            if (request.description() == null) {
                measureDescription = current == null ? null : current.getDescription();
            } else {
                measureDescription =
                        AnalyticsText.optionalText(request.description(), "description", 1024);
            }
            ordinal++;
            names.add(measureName);
            if (current == null) {
                adds.add(new MeasureAdd(
                        UUID.randomUUID(), fieldId, measureName, aggregation, measureDescription, ordinal));
            } else {
                updates.add(new MeasureUpdate(
                        current, measureName, fieldId, aggregation, measureDescription, ordinal));
            }
        }
        List<CubeMeasure> deletes = existing.stream()
                .filter(measure -> !keptIds.contains(measure.getId()))
                .toList();
        return new MeasurePlan(deletes, updates, adds, names);
    }

    private void applyDimensionPlan(Cube cube, DimensionPlan plan) {
        for (CubeDimension dimension : plan.deletes()) {
            dimensionRepository.delete(dimension);
        }
        dimensionRepository.flush();
        // Rename changed entries to temporary names first so swapping names
        // between two dimensions cannot trip the (cube_id, name) unique index.
        for (DimensionUpdate update : plan.updates()) {
            if (!update.entity().getName().equals(update.name())) {
                update.entity().setName("__pending__" + UUID.randomUUID());
            }
        }
        dimensionRepository.flush();
        for (DimensionUpdate update : plan.updates()) {
            CubeDimension dimension = update.entity();
            dimension.setName(update.name());
            dimension.setFieldId(update.fieldId());
            dimension.setDescription(update.description());
            dimension.setOrdinalPosition(update.ordinalPosition());
        }
        dimensionRepository.flush();
        for (DimensionAdd add : plan.adds()) {
            dimensionRepository.save(new CubeDimension(
                    add.id(), cube.getId(), add.fieldId(), add.name(), add.description(),
                    add.ordinalPosition()));
        }
        dimensionRepository.flush();
    }

    private void applyMeasurePlan(Cube cube, MeasurePlan plan) {
        for (CubeMeasure measure : plan.deletes()) {
            measureRepository.delete(measure);
        }
        measureRepository.flush();
        for (MeasureUpdate update : plan.updates()) {
            if (!update.entity().getName().equals(update.name())) {
                update.entity().setName("__pending__" + UUID.randomUUID());
            }
        }
        measureRepository.flush();
        for (MeasureUpdate update : plan.updates()) {
            CubeMeasure measure = update.entity();
            measure.setName(update.name());
            measure.setFieldId(update.fieldId());
            measure.setAggregation(update.aggregation().name());
            measure.setDescription(update.description());
            measure.setOrdinalPosition(update.ordinalPosition());
        }
        measureRepository.flush();
        for (MeasureAdd add : plan.adds()) {
            measureRepository.save(new CubeMeasure(
                    add.id(),
                    cube.getId(),
                    add.fieldId(),
                    add.name(),
                    add.aggregation().name(),
                    add.description(),
                    add.ordinalPosition()));
        }
        measureRepository.flush();
    }

    private static void requireUniqueName(Set<String> names, String name) {
        if (!names.add(name.toLowerCase(Locale.ROOT))) {
            throw new ConflictException("duplicate dimension or measure name: " + name);
        }
    }

    private static void requireDatasetField(Map<UUID, DatasetFieldBinding> fields, UUID fieldId) {
        if (!fields.containsKey(fieldId)) {
            throw new BadRequestException("field does not belong to dataset: " + fieldId);
        }
    }

    /**
     * Dataset field name for the current user, or {@code null} when the
     * field's complete {@link QueryBindings#columnPath(DatasetDefinition,
     * DatasetFieldBinding)} path is denied for action QUERY. The path includes
     * the physical source columns for logical-model and wide-table bases, so a
     * DENY on an underlying physical column hides the field name too.
     * Dimension/measure ids and names are still returned so the front-end
     * keeps its shape, but the hidden field is not disclosed.
     */
    private String visibleFieldName(
            String username, DatasetDefinition definition, UUID fieldId) {
        DatasetFieldBinding field = definition.fieldsById().get(fieldId);
        if (field == null) {
            return null;
        }
        PermissionDecision decision = permissionEvaluator.evaluate(
                username,
                "QUERY",
                QueryBindings.columnPath(definition, field));
        return decision.effect() == PolicyEffect.DENY ? null : field.name();
    }

    /**
     * Write-side data-policy guard: every dataset field referenced by a cube
     * create/update request is evaluated for the requesting user on the
     * complete {@link QueryBindings#columnPath(DatasetDefinition,
     * DatasetFieldBinding)} path with action QUERY. The path includes the
     * physical source columns for logical-model and wide-table bases, so a DENY
     * on an underlying physical column rejects the request with 403 before any
     * cube row is changed.
     */
    private void assertFieldsAllowed(
            DatasetDefinition definition, Collection<UUID> fieldIds, String username) {
        if (fieldIds == null || fieldIds.isEmpty()) {
            return;
        }
        for (UUID fieldId : new LinkedHashSet<>(fieldIds)) {
            DatasetFieldBinding field = definition.fieldsById().get(fieldId);
            if (field == null) {
                continue;
            }
            PermissionDecision decision = permissionEvaluator.evaluate(
                    username,
                    "QUERY",
                    QueryBindings.columnPath(definition, field));
            if (decision.effect() == PolicyEffect.DENY) {
                throw new ForbiddenException("field " + fieldId
                        + " is denied by a data policy (QUERY DENY) and cannot be referenced"
                        + " by a cube for user " + username);
            }
        }
    }

    private static Set<UUID> referencedFieldIds(
            List<DimensionAdd> dimensions, List<MeasureAdd> measures) {
        Set<UUID> fieldIds = new LinkedHashSet<>();
        for (DimensionAdd dimension : dimensions) {
            fieldIds.add(dimension.fieldId());
        }
        for (MeasureAdd measure : measures) {
            fieldIds.add(measure.fieldId());
        }
        return fieldIds;
    }

    private static Set<UUID> referencedFieldIds(DimensionPlan plan) {
        Set<UUID> fieldIds = new LinkedHashSet<>();
        for (DimensionUpdate update : plan.updates()) {
            fieldIds.add(update.fieldId());
        }
        for (DimensionAdd add : plan.adds()) {
            fieldIds.add(add.fieldId());
        }
        return fieldIds;
    }

    private static Set<UUID> referencedFieldIds(MeasurePlan plan) {
        Set<UUID> fieldIds = new LinkedHashSet<>();
        for (MeasureUpdate update : plan.updates()) {
            fieldIds.add(update.fieldId());
        }
        for (MeasureAdd add : plan.adds()) {
            fieldIds.add(add.fieldId());
        }
        return fieldIds;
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

    private Map<UUID, String> datasetNames(List<Cube> cubes) {
        Set<UUID> datasetIds = new LinkedHashSet<>();
        for (Cube cube : cubes) {
            datasetIds.add(cube.getDatasetId());
        }
        Map<UUID, String> names = new LinkedHashMap<>();
        for (Dataset dataset : datasetRepository.findAllById(datasetIds)) {
            names.put(dataset.getId(), dataset.getName());
        }
        return names;
    }

    private String dashboardUsingCube(UUID cubeId) {
        List<String> codes = jdbcTemplate.queryForList(
                "select d.code from ana_widget w join ana_dashboard d on d.id = w.dashboard_id "
                        + "where w.cube_id = ? order by d.code limit 1",
                String.class,
                cubeId);
        return codes.isEmpty() ? null : codes.get(0);
    }

    private Cube requireCube(UUID id) {
        if (id == null) {
            throw new BadRequestException("cube id is required");
        }
        return cubeRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("cube not found: " + id));
    }

    private Cube requireCubeForUpdate(UUID id) {
        if (id == null) {
            throw new BadRequestException("cube id is required");
        }
        return cubeRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("cube not found: " + id));
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private record DimensionAdd(
            UUID id, UUID fieldId, String name, String description, int ordinalPosition) {
    }

    private record DimensionUpdate(
            CubeDimension entity, String name, UUID fieldId, String description, int ordinalPosition) {
    }

    private record DimensionPlan(
            List<CubeDimension> deletes,
            List<DimensionUpdate> updates,
            List<DimensionAdd> adds,
            List<String> names) {
    }

    private record MeasureAdd(
            UUID id,
            UUID fieldId,
            String name,
            CubeAggregation aggregation,
            String description,
            int ordinalPosition) {
    }

    private record MeasureUpdate(
            CubeMeasure entity,
            String name,
            UUID fieldId,
            CubeAggregation aggregation,
            String description,
            int ordinalPosition) {
    }

    private record MeasurePlan(
            List<CubeMeasure> deletes,
            List<MeasureUpdate> updates,
            List<MeasureAdd> adds,
            List<String> names) {
    }
}
