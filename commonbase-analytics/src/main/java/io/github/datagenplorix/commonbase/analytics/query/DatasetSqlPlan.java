package io.github.datagenplorix.commonbase.analytics.query;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.github.datagenplorix.commonbase.engine.QueryColumnBinding;

/**
 * Server-generated query plan: SQL text with positional parameters, the full
 * column permission bindings and the selected fields in result order.
 */
public record DatasetSqlPlan(
        String sql,
        List<Object> parameters,
        List<QueryColumnBinding> bindings,
        List<DatasetFieldBinding> selectedFields) {

    public DatasetSqlPlan {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("sql must not be blank");
        }
        parameters = parameters == null
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(parameters));
        bindings = bindings == null ? List.of() : List.copyOf(bindings);
        selectedFields = selectedFields == null ? List.of() : List.copyOf(selectedFields);
    }
}
