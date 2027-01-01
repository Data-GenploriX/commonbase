package io.github.datagenplorix.commonbase.analytics.dashboard;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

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

import io.github.datagenplorix.commonbase.analytics.common.AnalyticsText;
import io.github.datagenplorix.commonbase.analytics.cube.Cube;
import io.github.datagenplorix.commonbase.analytics.cube.CubeDimension;
import io.github.datagenplorix.commonbase.analytics.cube.CubeDimensionRepository;
import io.github.datagenplorix.commonbase.analytics.cube.CubeMeasure;
import io.github.datagenplorix.commonbase.analytics.cube.CubeMeasureRepository;
import io.github.datagenplorix.commonbase.analytics.cube.CubeRepository;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Dashboard CRUD with embedded widget management.
 *
 * <p>Widgets belong to exactly one dashboard. On update, entries with an id
 * keep/update that widget (stable UUID), entries without an id are added and
 * existing widgets missing from a provided {@code widgets} array are deleted;
 * an absent {@code widgets} property keeps all existing widgets. Every widget
 * is validated against its cube: the cube must exist and be enabled and the
 * selected dimension/measure ids must belong to that cube. The grid position
 * is validated against the 12-column / 24-row front-end grid.</p>
 *
 * <p>The dashboard itself has no query endpoint: previews call the cube query
 * API, so permissions, masking and audit stay with the Phase 5 engine.</p>
 */
@Service
public class DashboardService {

    private static final Pattern CODE_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*");
    private static final int MAX_WIDGETS = 100;
    private static final int GRID_COLUMNS = 12;
    private static final int MAX_GRID_ROW = 24;

    private final DashboardRepository dashboardRepository;
    private final DashboardWidgetRepository widgetRepository;
    private final CubeRepository cubeRepository;
    private final CubeDimensionRepository cubeDimensionRepository;
    private final CubeMeasureRepository cubeMeasureRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public DashboardService(
            DashboardRepository dashboardRepository,
            DashboardWidgetRepository widgetRepository,
            CubeRepository cubeRepository,
            CubeDimensionRepository cubeDimensionRepository,
            CubeMeasureRepository cubeMeasureRepository,
            AuditService auditService,
            ObjectMapper objectMapper) {
        this.dashboardRepository = dashboardRepository;
        this.widgetRepository = widgetRepository;
        this.cubeRepository = cubeRepository;
        this.cubeDimensionRepository = cubeDimensionRepository;
        this.cubeMeasureRepository = cubeMeasureRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public PageResult<DashboardView> list(String keyword, Boolean enabled, int page, int size) {
        PageResult.requireValidPage(page, size);
        String trimmedKeyword = keyword == null ? "" : keyword.trim();
        Specification<Dashboard> specification = (root, query, builder) -> {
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
        Page<Dashboard> result = dashboardRepository.findAll(
                specification,
                PageRequest.of(page - 1, size, Sort.by(Sort.Order.asc("code"), Sort.Order.asc("id"))));
        List<DashboardView> items = new ArrayList<>();
        for (Dashboard dashboard : result.getContent()) {
            items.add(new DashboardView(
                    dashboard.getId(),
                    dashboard.getCode(),
                    dashboard.getName(),
                    dashboard.getDescription(),
                    dashboard.isEnabled(),
                    widgetRepository.countByDashboardId(dashboard.getId()),
                    dashboard.getCreatedAt(),
                    dashboard.getUpdatedAt()));
        }
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    @Transactional(readOnly = true)
    public DashboardDetailView get(UUID id) {
        Dashboard dashboard = requireDashboard(id);
        List<DashboardWidget> widgets =
                widgetRepository.findByDashboardIdOrderByPositionYAscPositionXAscIdAsc(id);
        Set<UUID> cubeIds = new LinkedHashSet<>();
        for (DashboardWidget widget : widgets) {
            cubeIds.add(widget.getCubeId());
        }
        Map<UUID, String> cubeNames = new LinkedHashMap<>();
        for (Cube cube : cubeRepository.findAllById(cubeIds)) {
            cubeNames.put(cube.getId(), cube.getName());
        }
        List<DashboardWidgetView> widgetViews = new ArrayList<>(widgets.size());
        for (DashboardWidget widget : widgets) {
            widgetViews.add(new DashboardWidgetView(
                    widget.getId(),
                    widget.getTitle(),
                    widget.getChartType(),
                    widget.getCubeId(),
                    cubeNames.get(widget.getCubeId()),
                    readIds(widget.getDimensionIds(), widget.getId()),
                    readIds(widget.getMeasureIds(), widget.getId()),
                    widget.getPositionX(),
                    widget.getPositionY(),
                    widget.getWidth(),
                    widget.getHeight()));
        }
        return new DashboardDetailView(
                dashboard.getId(),
                dashboard.getCode(),
                dashboard.getName(),
                dashboard.getDescription(),
                dashboard.isEnabled(),
                widgetViews.size(),
                dashboard.getCreatedAt(),
                dashboard.getUpdatedAt(),
                widgetViews);
    }

    @Transactional
    public DashboardDetailView create(CreateDashboardRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String code = AnalyticsText.requireText(request.code(), "code", 128);
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new BadRequestException(
                    "code must start with a letter or digit and contain only letters, digits, '.', '_' or '-'");
        }
        String name = AnalyticsText.requireText(request.name(), "name", 256);
        String description = AnalyticsText.optionalText(request.description(), "description", 1024);
        boolean enabled = request.enabled() == null || request.enabled();
        List<DashboardWidgetRequest> widgetRequests = request.widgets();
        List<ValidatedWidget> widgets = new ArrayList<>();
        if (widgetRequests != null) {
            if (widgetRequests.size() > MAX_WIDGETS) {
                throw new BadRequestException(
                        "widgets must contain at most " + MAX_WIDGETS + " entries");
            }
            for (DashboardWidgetRequest widgetRequest : widgetRequests) {
                if (widgetRequest == null) {
                    throw new BadRequestException("widgets must not contain null");
                }
                if (widgetRequest.id() != null) {
                    throw new BadRequestException(
                            "widget id is not allowed when creating a dashboard");
                }
                WidgetValues values = valuesOf(widgetRequest, null);
                widgets.add(validateWidget(UUID.randomUUID(), values));
            }
        }
        if (dashboardRepository.existsByCode(code)) {
            throw new ConflictException("dashboard code already exists: " + code);
        }
        String actor = AnalyticsText.actor(context == null ? null : context.actor(), 64);
        UUID id = UUID.randomUUID();
        Dashboard dashboard = new Dashboard(id, code, name, description, enabled, actor);
        dashboardRepository.save(dashboard);
        for (ValidatedWidget widget : widgets) {
            widgetRepository.save(new DashboardWidget(
                    widget.id(),
                    id,
                    widget.title(),
                    widget.chartType().name(),
                    widget.cubeId(),
                    writeIds(widget.dimensions()),
                    writeIds(widget.measures()),
                    widget.positionX(),
                    widget.positionY(),
                    widget.width(),
                    widget.height()));
        }
        widgetRepository.flush();
        dashboardRepository.flush();
        auditService.record(context.success(
                "ANA_DASHBOARD_CREATE",
                "dashboard",
                id.toString(),
                "code=" + code + "; name=" + name + "; enabled=" + enabled
                        + "; widgetCount=" + widgets.size()));
        return get(id);
    }

    @Transactional
    public DashboardDetailView update(UUID id, UpdateDashboardRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        Dashboard dashboard = requireDashboard(id);
        if (request.name() != null) {
            dashboard.setName(AnalyticsText.requireText(request.name(), "name", 256));
        }
        if (request.description() != null) {
            dashboard.setDescription(AnalyticsText.optionalText(request.description(), "description", 1024));
        }
        if (request.enabled() != null) {
            dashboard.setEnabled(request.enabled());
        }
        List<DashboardWidget> existing =
                widgetRepository.findByDashboardIdOrderByPositionYAscPositionXAscIdAsc(id);
        if (request.widgets() != null) {
            if (request.widgets().size() > MAX_WIDGETS) {
                throw new BadRequestException(
                        "widgets must contain at most " + MAX_WIDGETS + " entries");
            }
            Map<UUID, DashboardWidget> existingById = new LinkedHashMap<>();
            for (DashboardWidget widget : existing) {
                existingById.put(widget.getId(), widget);
            }
            Set<UUID> keptIds = new LinkedHashSet<>();
            List<WidgetUpdate> updates = new ArrayList<>();
            List<ValidatedWidget> additions = new ArrayList<>();
            for (DashboardWidgetRequest widgetRequest : request.widgets()) {
                if (widgetRequest == null) {
                    throw new BadRequestException("widgets must not contain null");
                }
                DashboardWidget current = null;
                if (widgetRequest.id() != null) {
                    current = existingById.get(widgetRequest.id());
                    if (current == null) {
                        throw new BadRequestException(
                                "unknown widget id for dashboard: " + widgetRequest.id());
                    }
                    if (!keptIds.add(widgetRequest.id())) {
                        throw new BadRequestException("duplicate widget id: " + widgetRequest.id());
                    }
                }
                WidgetValues values = valuesOf(widgetRequest, current);
                UUID widgetId = current == null ? UUID.randomUUID() : current.getId();
                ValidatedWidget validated = validateWidget(widgetId, values);
                if (current == null) {
                    additions.add(validated);
                } else {
                    updates.add(new WidgetUpdate(current, validated));
                }
            }
            List<DashboardWidget> deletes = existing.stream()
                    .filter(widget -> !keptIds.contains(widget.getId()))
                    .toList();
            for (DashboardWidget widget : deletes) {
                widgetRepository.delete(widget);
            }
            widgetRepository.flush();
            for (WidgetUpdate update : updates) {
                applyWidget(update.entity(), update.validated());
            }
            widgetRepository.flush();
            for (ValidatedWidget addition : additions) {
                widgetRepository.save(new DashboardWidget(
                        addition.id(),
                        id,
                        addition.title(),
                        addition.chartType().name(),
                        addition.cubeId(),
                        writeIds(addition.dimensions()),
                        writeIds(addition.measures()),
                        addition.positionX(),
                        addition.positionY(),
                        addition.width(),
                        addition.height()));
            }
            widgetRepository.flush();
        }
        String actor = AnalyticsText.actor(context == null ? null : context.actor(), 64);
        dashboard.setUpdatedBy(actor);
        dashboard.setUpdatedAt(Instant.now());
        dashboardRepository.saveAndFlush(dashboard);
        long widgetCount = widgetRepository.countByDashboardId(id);
        auditService.record(context.success(
                "ANA_DASHBOARD_UPDATE",
                "dashboard",
                id.toString(),
                "code=" + dashboard.getCode() + "; name=" + dashboard.getName()
                        + "; enabled=" + dashboard.isEnabled() + "; widgetCount=" + widgetCount));
        return get(id);
    }

    @Transactional
    public void delete(UUID id, AuditContext context) {
        Dashboard dashboard = requireDashboard(id);
        List<DashboardWidget> widgets =
                widgetRepository.findByDashboardIdOrderByPositionYAscPositionXAscIdAsc(id);
        widgetRepository.deleteAll(widgets);
        widgetRepository.flush();
        dashboardRepository.delete(dashboard);
        dashboardRepository.flush();
        auditService.record(context.success(
                "ANA_DASHBOARD_DELETE",
                "dashboard",
                id.toString(),
                "code=" + dashboard.getCode() + "; name=" + dashboard.getName()
                        + "; widgetCount=" + widgets.size()));
    }

    // ------------------------------------------------------------------
    // Widget validation
    // ------------------------------------------------------------------

    private ValidatedWidget validateWidget(UUID widgetId, WidgetValues values) {
        Cube cube = cubeRepository.findById(values.cubeId())
                .orElseThrow(() -> new BadRequestException("unknown cubeId: " + values.cubeId()));
        if (!cube.isEnabled()) {
            throw new BadRequestException("cube is disabled: " + cube.getId());
        }
        Set<UUID> dimensionIds = new LinkedHashSet<>();
        for (CubeDimension dimension :
                cubeDimensionRepository.findByCubeIdOrderByOrdinalPositionAscNameAsc(cube.getId())) {
            dimensionIds.add(dimension.getId());
        }
        Set<UUID> measureIds = new LinkedHashSet<>();
        for (CubeMeasure measure :
                cubeMeasureRepository.findByCubeIdOrderByOrdinalPositionAscNameAsc(cube.getId())) {
            measureIds.add(measure.getId());
        }
        Set<UUID> seenDimensions = new LinkedHashSet<>();
        for (UUID dimensionId : values.dimensions()) {
            if (dimensionId == null) {
                throw new BadRequestException("widget dimensions must not contain null");
            }
            if (!seenDimensions.add(dimensionId)) {
                throw new BadRequestException("duplicate dimension in widget: " + dimensionId);
            }
            if (!dimensionIds.contains(dimensionId)) {
                throw new BadRequestException("dimension does not belong to cube "
                        + cube.getId() + ": " + dimensionId);
            }
        }
        Set<UUID> seenMeasures = new LinkedHashSet<>();
        for (UUID measureId : values.measures()) {
            if (measureId == null) {
                throw new BadRequestException("widget measures must not contain null");
            }
            if (!seenMeasures.add(measureId)) {
                throw new BadRequestException("duplicate measure in widget: " + measureId);
            }
            if (!measureIds.contains(measureId)) {
                throw new BadRequestException("measure does not belong to cube "
                        + cube.getId() + ": " + measureId);
            }
        }
        if (values.dimensions().isEmpty() && values.measures().isEmpty()) {
            throw new BadRequestException(
                    "at least one dimension or measure is required for a widget");
        }
        validatePosition(values);
        return new ValidatedWidget(
                widgetId,
                values.title(),
                values.chartType(),
                values.cubeId(),
                values.dimensions(),
                values.measures(),
                values.positionX(),
                values.positionY(),
                values.width(),
                values.height());
    }

    private static void validatePosition(WidgetValues values) {
        if (values.positionX() < 0 || values.positionX() > GRID_COLUMNS - 1) {
            throw new BadRequestException(
                    "positionX must be between 0 and " + (GRID_COLUMNS - 1));
        }
        if (values.positionY() < 0) {
            throw new BadRequestException("positionY must be greater than or equal to 0");
        }
        if (values.width() < 1 || values.width() > GRID_COLUMNS) {
            throw new BadRequestException("width must be between 1 and " + GRID_COLUMNS);
        }
        if (values.positionX() + values.width() > GRID_COLUMNS) {
            throw new BadRequestException(
                    "positionX + width must not exceed " + GRID_COLUMNS);
        }
        if (values.height() < 1 || values.height() > MAX_GRID_ROW) {
            throw new BadRequestException("height must be between 1 and " + MAX_GRID_ROW);
        }
    }

    /**
     * Merges a widget request over the existing widget values (or defaults for
     * a new widget). Required values are validated here; cube membership and
     * grid bounds are validated by {@link #validateWidget}.
     */
    private WidgetValues valuesOf(DashboardWidgetRequest request, DashboardWidget current) {
        String title;
        if (request.title() == null) {
            title = current == null ? null : current.getTitle();
        } else {
            title = AnalyticsText.requireText(request.title(), "widget title", 256);
        }
        if (title == null) {
            throw new BadRequestException("widget title is required");
        }
        String rawChartType;
        if (request.chartType() == null) {
            rawChartType = current == null ? null : current.getChartType();
        } else {
            rawChartType = request.chartType();
        }
        if (rawChartType == null) {
            throw new BadRequestException("chartType is required");
        }
        ChartType chartType = ChartType.parse(rawChartType);
        UUID cubeId;
        if (request.cubeId() == null) {
            cubeId = current == null ? null : current.getCubeId();
        } else {
            cubeId = request.cubeId();
        }
        if (cubeId == null) {
            throw new BadRequestException("cubeId is required");
        }
        List<UUID> dimensions;
        if (request.dimensions() == null) {
            dimensions = current == null
                    ? List.of()
                    : readIds(current.getDimensionIds(), current.getId());
        } else {
            dimensions = request.dimensions();
        }
        List<UUID> measures;
        if (request.measures() == null) {
            measures = current == null
                    ? List.of()
                    : readIds(current.getMeasureIds(), current.getId());
        } else {
            measures = request.measures();
        }
        int positionX = request.positionX() == null
                ? (current == null ? 0 : current.getPositionX())
                : request.positionX();
        int positionY = request.positionY() == null
                ? (current == null ? 0 : current.getPositionY())
                : request.positionY();
        int width = request.width() == null
                ? (current == null ? 6 : current.getWidth())
                : request.width();
        int height = request.height() == null
                ? (current == null ? 4 : current.getHeight())
                : request.height();
        return new WidgetValues(
                title, chartType, cubeId, dimensions, measures, positionX, positionY, width, height);
    }

    private void applyWidget(DashboardWidget entity, ValidatedWidget values) {
        entity.setTitle(values.title());
        entity.setChartType(values.chartType().name());
        entity.setCubeId(values.cubeId());
        entity.setDimensionIds(writeIds(values.dimensions()));
        entity.setMeasureIds(writeIds(values.measures()));
        entity.setPositionX(values.positionX());
        entity.setPositionY(values.positionY());
        entity.setWidth(values.width());
        entity.setHeight(values.height());
    }

    private String writeIds(List<UUID> ids) {
        try {
            return objectMapper.writeValueAsString(ids == null ? List.of() : ids);
        } catch (JacksonException exception) {
            throw new IllegalStateException("failed to serialize widget id selection", exception);
        }
    }

    private List<UUID> readIds(String json, UUID widgetId) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<UUID> ids = objectMapper.readValue(json, new TypeReference<List<UUID>>() {
            });
            return ids == null ? List.of() : List.copyOf(ids);
        } catch (JacksonException | IllegalArgumentException exception) {
            throw new IllegalStateException(
                    "widget " + widgetId + " has a malformed dimension/measure selection", exception);
        }
    }

    private Dashboard requireDashboard(UUID id) {
        if (id == null) {
            throw new BadRequestException("dashboard id is required");
        }
        return dashboardRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("dashboard not found: " + id));
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private record WidgetValues(
            String title,
            ChartType chartType,
            UUID cubeId,
            List<UUID> dimensions,
            List<UUID> measures,
            int positionX,
            int positionY,
            int width,
            int height) {
    }

    private record ValidatedWidget(
            UUID id,
            String title,
            ChartType chartType,
            UUID cubeId,
            List<UUID> dimensions,
            List<UUID> measures,
            int positionX,
            int positionY,
            int width,
            int height) {
    }

    private record WidgetUpdate(DashboardWidget entity, ValidatedWidget validated) {
    }
}
