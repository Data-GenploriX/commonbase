package io.github.datagenplorix.commonbase.analytics.query;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.engine.QueryColumnBinding;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Builds server-side SQL for dataset detail queries from the resolved dataset
 * definition. Only whitelisted {@link FilterOperator}s, dataset fields and
 * dataset field aliases are ever emitted; identifiers are dialect-quoted and
 * filter values are appended as JDBC parameters.
 *
 * <p>The same builder is used to validate template definitions and is reused
 * by cube queries for the field/identifier/filter/pagination pieces.</p>
 */
@Component
public class QueryPlanBuilder {

    public static final int MAX_SELECTED_FIELDS = 200;
    public static final int MAX_SORT = 10;

    private final FilterSqlBuilder filterSqlBuilder;

    public QueryPlanBuilder(FilterSqlBuilder filterSqlBuilder) {
        this.filterSqlBuilder = filterSqlBuilder;
    }

    /**
     * @param includePagination when {@code true} appends a dialect LIMIT/OFFSET
     *                          for {@code page}/{@code size}
     */
    public DatasetSqlPlan buildDatasetQuery(
            DatasetDefinition definition,
            List<UUID> selectedFieldIds,
            List<FilterRequest> filters,
            List<SortRequest> sorts,
            int page,
            int size,
            boolean includePagination) {
        if (definition == null) {
            throw new IllegalArgumentException("definition must not be null");
        }
        if (includePagination) {
            PageResult.requireValidPage(page, size);
        }
        if (selectedFieldIds == null || selectedFieldIds.isEmpty()) {
            throw new BadRequestException("fields is required and must not be empty");
        }
        if (selectedFieldIds.size() > MAX_SELECTED_FIELDS) {
            throw new BadRequestException(
                    "fields must contain at most " + MAX_SELECTED_FIELDS + " entries");
        }
        Set<UUID> seen = new LinkedHashSet<>();
        List<DatasetFieldBinding> selected = new ArrayList<>(selectedFieldIds.size());
        for (UUID fieldId : selectedFieldIds) {
            if (fieldId == null) {
                throw new BadRequestException("fields must not contain null");
            }
            if (!seen.add(fieldId)) {
                throw new BadRequestException("duplicate field: " + fieldId);
            }
            DatasetFieldBinding field = definition.requireField(fieldId);
            QueryBindings.requireUsableColumn(field);
            selected.add(field);
        }

        List<Object> parameters = new ArrayList<>();
        String where = filterSqlBuilder.whereClause(definition, filters, parameters);
        List<SortElement> sortElements = sortElements(definition, sorts);

        StringBuilder sql = new StringBuilder("SELECT ");
        for (int index = 0; index < selected.size(); index++) {
            if (index > 0) {
                sql.append(", ");
            }
            DatasetFieldBinding field = selected.get(index);
            sql.append(SqlIdentifiers.quote(field.sourceColumnPhysicalName(), definition.sourceType()))
                    .append(" AS ")
                    .append(SqlIdentifiers.quote(field.name(), definition.sourceType()));
        }
        sql.append(" FROM ").append(definition.qualifiedTable());
        sql.append(where);
        sql.append(renderOrderBy(definition, sortElements));
        if (includePagination) {
            sql.append(pagination(definition.sourceType(), page, size));
        }

        List<QueryColumnBinding> bindings = new ArrayList<>();
        Set<String> selectedColumns = new HashSet<>();
        for (DatasetFieldBinding field : selected) {
            bindings.add(QueryBindings.binding(definition, field, field.name()));
            selectedColumns.add(field.sourceColumnId());
        }
        // Filter/sort-only fields are still bound (outputName=null) so the
        // engine evaluates DENY/MASK on them even though no value is returned.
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
        for (SortElement element : sortElements) {
            DatasetFieldBinding field = element.field();
            if (!selectedColumns.contains(field.sourceColumnId())
                    && nullBoundColumns.add(field.sourceColumnId())) {
                bindings.add(QueryBindings.binding(definition, field, null));
            }
        }
        return new DatasetSqlPlan(sql.toString(), parameters, bindings, selected);
    }

    /**
     * Builds the {@code ORDER BY} clause for the given sort instructions and
     * validates every sort field and direction.
     */
    public String orderBy(DatasetDefinition definition, List<SortRequest> sorts) {
        return renderOrderBy(definition, sortElements(definition, sorts));
    }

    private List<SortElement> sortElements(DatasetDefinition definition, List<SortRequest> sorts) {
        if (sorts == null || sorts.isEmpty()) {
            return List.of();
        }
        if (sorts.size() > MAX_SORT) {
            throw new BadRequestException("sort must contain at most " + MAX_SORT + " entries");
        }
        List<SortElement> elements = new ArrayList<>(sorts.size());
        for (SortRequest sort : sorts) {
            if (sort == null) {
                throw new BadRequestException("sort must not contain null");
            }
            DatasetFieldBinding field = definition.requireField(sort.fieldId());
            QueryBindings.requireUsableColumn(field);
            String direction = sort.direction() == null
                    ? ""
                    : sort.direction().trim().toUpperCase(Locale.ROOT);
            if (!"ASC".equals(direction) && !"DESC".equals(direction)) {
                throw new BadRequestException(
                        "sort direction must be ASC or DESC: " + sort.direction());
            }
            elements.add(new SortElement(field, direction));
        }
        return elements;
    }

    private static String renderOrderBy(
            DatasetDefinition definition, List<SortElement> elements) {
        if (elements.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>(elements.size());
        for (SortElement element : elements) {
            parts.add(SqlIdentifiers.quote(
                    element.field().sourceColumnPhysicalName(), definition.sourceType())
                    + " " + element.direction());
        }
        return " ORDER BY " + String.join(", ", parts);
    }

    /**
     * Pagination fragment. The database is asked for {@code size + 1} rows so
     * the engine (whose {@code maxRows} is the requested page size) can probe
     * the extra row and report {@code truncated=true} exactly when more rows
     * exist; the extra row is never returned to the caller. The database
     * LIMIT/OFFSET also makes deep pages efficient.
     */
    public String pagination(String sourceType, int page, int size) {
        long offset = (long) (page - 1) * size;
        int fetch = size + 1;
        String type = SqlIdentifiers.normalizeSourceType(sourceType);
        if ("HIVE".equals(type) || "IMPALA".equals(type)) {
            return offset > 0
                    ? " LIMIT " + offset + ", " + fetch
                    : " LIMIT " + fetch;
        }
        return " LIMIT " + fetch + (offset > 0 ? " OFFSET " + offset : "");
    }

    private record SortElement(DatasetFieldBinding field, String direction) {
    }
}
