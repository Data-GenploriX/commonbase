package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinition;
import io.github.datagenplorix.commonbase.analytics.query.DatasetFieldBinding;
import io.github.datagenplorix.commonbase.analytics.query.FilterRequest;
import io.github.datagenplorix.commonbase.analytics.query.FilterSqlBuilder;
import io.github.datagenplorix.commonbase.analytics.query.QueryBindings;
import io.github.datagenplorix.commonbase.analytics.query.QueryPlanBuilder;
import io.github.datagenplorix.commonbase.analytics.query.SqlIdentifiers;
import io.github.datagenplorix.commonbase.engine.QueryColumnBinding;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Builds server-side aggregation SQL for a cube query from the resolved
 * dataset definition and the cube's dimensions/measures.
 *
 * <ul>
 *   <li>every selected dimension is grouped ({@code GROUP BY}) and every
 *       selected measure is aggregated with its whitelisted aggregation;</li>
 *   <li>result column aliases are the dimension/measure names, quoted per
 *       dialect;</li>
 *   <li>filters reuse {@link FilterSqlBuilder}: only dataset fields and
 *       whitelisted operators are emitted and values are bound as JDBC
 *       parameters;</li>
 *   <li>ordering is deterministic: selected dimensions in selection order
 *       (ASC), so paging is stable; paging uses the shared
 *       {@link QueryPlanBuilder#pagination} probe ({@code size + 1});</li>
 *   <li>column bindings use the frozen
 *       {@code [DATASET, TABLE, COLUMN]} path via {@link QueryBindings}, with
 *       {@code outputName} set to the dimension/measure name so the engine can
 *       mask the right result columns; filter-only fields get
 *       {@code outputName = null} bindings so DENY still rejects them.</li>
 * </ul>
 */
@Component
public class CubeQueryPlanBuilder {

    private final FilterSqlBuilder filterSqlBuilder;
    private final QueryPlanBuilder queryPlanBuilder;

    public CubeQueryPlanBuilder(
            FilterSqlBuilder filterSqlBuilder, QueryPlanBuilder queryPlanBuilder) {
        this.filterSqlBuilder = filterSqlBuilder;
        this.queryPlanBuilder = queryPlanBuilder;
    }

    public CubeSqlPlan build(
            DatasetDefinition definition,
            List<CubeDimension> cubeDimensions,
            List<CubeMeasure> cubeMeasures,
            List<UUID> requestedDimensions,
            List<UUID> requestedMeasures,
            List<FilterRequest> filters,
            int page,
            int size) {
        if (definition == null) {
            throw new IllegalArgumentException("definition must not be null");
        }
        PageResult.requireValidPage(page, size);
        boolean noDimensions = requestedDimensions == null || requestedDimensions.isEmpty();
        boolean noMeasures = requestedMeasures == null || requestedMeasures.isEmpty();
        if (noDimensions && noMeasures) {
            throw new BadRequestException("at least one dimension or measure is required");
        }

        Map<UUID, CubeDimension> dimensionsById = new LinkedHashMap<>();
        for (CubeDimension dimension : cubeDimensions) {
            dimensionsById.put(dimension.getId(), dimension);
        }
        Map<UUID, CubeMeasure> measuresById = new LinkedHashMap<>();
        for (CubeMeasure measure : cubeMeasures) {
            measuresById.put(measure.getId(), measure);
        }

        List<SelectedDimension> selectedDimensions = new ArrayList<>();
        if (requestedDimensions != null) {
            Set<UUID> seen = new LinkedHashSet<>();
            for (UUID dimensionId : requestedDimensions) {
                if (dimensionId == null) {
                    throw new BadRequestException("dimensions must not contain null");
                }
                if (!seen.add(dimensionId)) {
                    throw new BadRequestException("duplicate dimension: " + dimensionId);
                }
                CubeDimension dimension = dimensionsById.get(dimensionId);
                if (dimension == null) {
                    throw new BadRequestException("dimension does not belong to cube: " + dimensionId);
                }
                DatasetFieldBinding field = definition.requireField(dimension.getFieldId());
                QueryBindings.requireUsableColumn(field);
                selectedDimensions.add(new SelectedDimension(dimension, field));
            }
        }
        List<SelectedMeasure> selectedMeasures = new ArrayList<>();
        if (requestedMeasures != null) {
            Set<UUID> seen = new LinkedHashSet<>();
            for (UUID measureId : requestedMeasures) {
                if (measureId == null) {
                    throw new BadRequestException("measures must not contain null");
                }
                if (!seen.add(measureId)) {
                    throw new BadRequestException("duplicate measure: " + measureId);
                }
                CubeMeasure measure = measuresById.get(measureId);
                if (measure == null) {
                    throw new BadRequestException("measure does not belong to cube: " + measureId);
                }
                DatasetFieldBinding field = definition.requireField(measure.getFieldId());
                QueryBindings.requireUsableColumn(field);
                CubeAggregation aggregation = CubeAggregation.parse(measure.getAggregation());
                selectedMeasures.add(new SelectedMeasure(measure, field, aggregation));
            }
        }

        List<Object> parameters = new ArrayList<>();
        String where = filterSqlBuilder.whereClause(definition, filters, parameters);
        String sourceType = definition.sourceType();

        StringBuilder sql = new StringBuilder("SELECT ");
        List<String> groupColumns = new ArrayList<>();
        boolean first = true;
        for (SelectedDimension selected : selectedDimensions) {
            String column = SqlIdentifiers.quote(
                    selected.field().sourceColumnPhysicalName(), sourceType);
            if (!first) {
                sql.append(", ");
            }
            first = false;
            sql.append(column)
                    .append(" AS ")
                    .append(SqlIdentifiers.quote(selected.dimension().getName(), sourceType));
            groupColumns.add(column);
        }
        for (SelectedMeasure selected : selectedMeasures) {
            String column = SqlIdentifiers.quote(
                    selected.field().sourceColumnPhysicalName(), sourceType);
            if (!first) {
                sql.append(", ");
            }
            first = false;
            sql.append(selected.aggregation().sqlFunction())
                    .append('(')
                    .append(column)
                    .append(") AS ")
                    .append(SqlIdentifiers.quote(selected.measure().getName(), sourceType));
        }
        sql.append(" FROM ").append(definition.qualifiedTable());
        sql.append(where);
        if (!groupColumns.isEmpty()) {
            sql.append(" GROUP BY ").append(String.join(", ", groupColumns));
            List<String> orderParts = new ArrayList<>(groupColumns.size());
            for (String column : groupColumns) {
                orderParts.add(column + " ASC");
            }
            sql.append(" ORDER BY ").append(String.join(", ", orderParts));
        }
        sql.append(queryPlanBuilder.pagination(sourceType, page, size));

        List<QueryColumnBinding> bindings = new ArrayList<>();
        Set<String> selectedColumns = new HashSet<>();
        for (SelectedDimension selected : selectedDimensions) {
            bindings.add(QueryBindings.binding(
                    definition, selected.field(), selected.dimension().getName()));
            selectedColumns.add(selected.field().sourceColumnId());
        }
        for (SelectedMeasure selected : selectedMeasures) {
            bindings.add(QueryBindings.binding(
                    definition, selected.field(), selected.measure().getName()));
            selectedColumns.add(selected.field().sourceColumnId());
        }
        // Filter-only fields are still bound (outputName=null) so the engine
        // evaluates DENY on them even though no value is returned.
        Set<String> nullBoundColumns = new HashSet<>();
        if (filters != null) {
            for (FilterRequest filter : filters) {
                DatasetFieldBinding field = definition.requireField(filter.fieldId());
                if (!selectedColumns.contains(field.sourceColumnId())
                        && nullBoundColumns.add(field.sourceColumnId())) {
                    bindings.add(QueryBindings.binding(definition, field, null));
                }
            }
        }

        return new CubeSqlPlan(sql.toString(), parameters, bindings);
    }

    private record SelectedDimension(CubeDimension dimension, DatasetFieldBinding field) {
    }

    private record SelectedMeasure(
            CubeMeasure measure, DatasetFieldBinding field, CubeAggregation aggregation) {
    }
}
