package io.github.datagenplorix.commonbase.analytics.query;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Turns the whitelisted {@link FilterRequest} list into a parameterized
 * {@code WHERE} clause. Column names come only from the resolved dataset
 * fields and are dialect-quoted; every value is appended to the parameter list
 * for JDBC binding. Also reused by cube queries.
 */
@Component
public class FilterSqlBuilder {

    public static final int MAX_FILTERS = 50;
    public static final int MAX_IN_VALUES = 1000;

    /**
     * @param parameters receives the positional JDBC parameters in SQL order
     * @return empty string when there is no filter, otherwise
     *         {@code " WHERE <conditions>"}; conditions are AND-combined
     */
    public String whereClause(
            DatasetDefinition definition, List<FilterRequest> filters, List<Object> parameters) {
        if (filters == null || filters.isEmpty()) {
            return "";
        }
        if (filters.size() > MAX_FILTERS) {
            throw new BadRequestException("filters must contain at most " + MAX_FILTERS + " entries");
        }
        List<String> conditions = new ArrayList<>(filters.size());
        for (FilterRequest filter : filters) {
            if (filter == null) {
                throw new BadRequestException("filters must not contain null");
            }
            if (filter.fieldId() == null) {
                throw new BadRequestException("filter fieldId is required");
            }
            DatasetFieldBinding field = definition.requireField(filter.fieldId());
            QueryBindings.requireUsableColumn(field);
            FilterOperator operator = FilterOperator.parse(filter.operator());
            String column = SqlIdentifiers.quote(field.sourceColumnPhysicalName(), definition.sourceType());
            Object value = filter.value();
            switch (operator) {
                case IS_NULL, IS_NOT_NULL -> {
                    if (value != null) {
                        throw new BadRequestException(
                                "operator " + operator + " does not accept a value: " + field.name());
                    }
                    conditions.add(operator.sql(column));
                }
                case IN -> conditions.add(inCondition(column, value, field, parameters));
                case LIKE -> {
                    parameters.add(FilterValueCoercer.coerceLike(value, field.name()));
                    conditions.add(operator.sql(column));
                }
                default -> {
                    parameters.add(FilterValueCoercer.coerce(value, field.sourceDataType(), field.name()));
                    conditions.add(operator.sql(column));
                }
            }
        }
        return " WHERE " + String.join(" AND ", conditions);
    }

    private static String inCondition(
            String column, Object value, DatasetFieldBinding field, List<Object> parameters) {
        if (!(value instanceof List<?> values)) {
            throw new BadRequestException("operator IN requires a list value: " + field.name());
        }
        if (values.isEmpty()) {
            throw new BadRequestException("operator IN requires at least one value: " + field.name());
        }
        if (values.size() > MAX_IN_VALUES) {
            throw new BadRequestException(
                    "operator IN accepts at most " + MAX_IN_VALUES + " values: " + field.name());
        }
        List<String> placeholders = new ArrayList<>(values.size());
        for (Object element : values) {
            if (element == null) {
                throw new BadRequestException("operator IN does not accept null values: " + field.name());
            }
            if (FilterValueCoercer.isCollection(element)) {
                throw new BadRequestException("operator IN accepts only scalar values: " + field.name());
            }
            parameters.add(FilterValueCoercer.coerce(element, field.sourceDataType(), field.name()));
            placeholders.add("?");
        }
        return column + " IN (" + String.join(", ", placeholders) + ")";
    }
}
