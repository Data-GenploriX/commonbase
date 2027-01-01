package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinition;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinitionLoader;
import io.github.datagenplorix.commonbase.analytics.query.QueryPageExecutor;
import io.github.datagenplorix.commonbase.analytics.query.QueryPageResult;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Cube query service. Resolves the cube (enabled gate) and its dataset
 * ({@link DatasetDefinitionLoader#requireQueryable}), lets
 * {@link CubeQueryPlanBuilder} generate aggregation SQL + bindings and executes
 * exclusively through the shared {@link QueryPageExecutor} (Phase 5
 * {@code QueryService}, action QUERY). DENY/MASK evaluation and
 * QUERY/POLICY_* auditing are owned by the engine; this service never
 * evaluates permissions itself.
 */
@Service
public class CubeQueryService {

    private final CubeRepository cubeRepository;
    private final CubeDimensionRepository dimensionRepository;
    private final CubeMeasureRepository measureRepository;
    private final DatasetDefinitionLoader definitionLoader;
    private final CubeQueryPlanBuilder planBuilder;
    private final QueryPageExecutor executor;

    public CubeQueryService(
            CubeRepository cubeRepository,
            CubeDimensionRepository dimensionRepository,
            CubeMeasureRepository measureRepository,
            DatasetDefinitionLoader definitionLoader,
            CubeQueryPlanBuilder planBuilder,
            QueryPageExecutor executor) {
        this.cubeRepository = cubeRepository;
        this.dimensionRepository = dimensionRepository;
        this.measureRepository = measureRepository;
        this.definitionLoader = definitionLoader;
        this.planBuilder = planBuilder;
        this.executor = executor;
    }

    /**
     * Runs one page of an aggregated cube query with action QUERY.
     */
    public QueryPageResult query(
            UUID cubeId, CubeQueryRequest request, String username, AuditContext auditContext) {
        if (cubeId == null) {
            throw new BadRequestException("cube id is required");
        }
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        int page = request.page() == null ? 1 : request.page();
        int size = request.size() == null ? 50 : request.size();
        PageResult.requireValidPage(page, size);
        Cube cube = cubeRepository.findById(cubeId)
                .orElseThrow(() -> new NotFoundException("cube not found: " + cubeId));
        if (!cube.isEnabled()) {
            throw new ConflictException("cube is disabled: " + cubeId);
        }
        DatasetDefinition definition = definitionLoader.requireQueryable(cube.getDatasetId());
        List<CubeDimension> dimensions =
                dimensionRepository.findByCubeIdOrderByOrdinalPositionAscNameAsc(cubeId);
        List<CubeMeasure> measures =
                measureRepository.findByCubeIdOrderByOrdinalPositionAscNameAsc(cubeId);
        CubeSqlPlan plan = planBuilder.build(
                definition,
                dimensions,
                measures,
                request.dimensions(),
                request.measures(),
                request.filters(),
                page,
                size);
        return executor.execute(
                definition.sourceId(),
                plan.sql(),
                plan.parameters(),
                plan.bindings(),
                page,
                size,
                username,
                auditContext);
    }
}
