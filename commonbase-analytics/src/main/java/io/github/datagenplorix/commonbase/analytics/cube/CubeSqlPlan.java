package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.github.datagenplorix.commonbase.engine.QueryColumnBinding;

/**
 * Server-generated plan of one cube query: SQL text with positional
 * parameters, the column permission bindings for every governance column the
 * SQL touches.
 */
public record CubeSqlPlan(
        String sql,
        List<Object> parameters,
        List<QueryColumnBinding> bindings) {

    public CubeSqlPlan {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("sql must not be blank");
        }
        parameters = parameters == null
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(parameters));
        bindings = bindings == null ? List.of() : List.copyOf(bindings);
    }
}
