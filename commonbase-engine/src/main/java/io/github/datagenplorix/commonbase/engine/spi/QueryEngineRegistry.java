package io.github.datagenplorix.commonbase.engine.spi;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;

/**
 * Dispatches query execution by data source type to the registered
 * {@link QueryEngine} adapters. Duplicate adapters for one source type are a
 * configuration error.
 */
@Component
public class QueryEngineRegistry {

    private final Map<String, QueryEngine> engines;

    public QueryEngineRegistry(List<QueryEngine> engines) {
        Map<String, QueryEngine> sorted = new TreeMap<>();
        for (QueryEngine engine : engines) {
            String type = normalize(engine.sourceType());
            if (type.isEmpty()) {
                throw new IllegalStateException(
                        "QueryEngine " + engine.getClass().getName() + " must declare sourceType()");
            }
            QueryEngine previous = sorted.putIfAbsent(type, engine);
            if (previous != null) {
                throw new IllegalStateException("Duplicate QueryEngine sourceType '" + type + "': "
                        + previous.getClass().getName() + " and " + engine.getClass().getName());
            }
        }
        this.engines = Collections.unmodifiableMap(sorted);
    }

    /**
     * @throws QueryException with {@link QueryError#UNSUPPORTED_ENGINE} when no
     *                        adapter is registered for the type
     */
    public QueryEngine require(String sourceType) {
        String normalized = normalize(sourceType);
        QueryEngine engine = engines.get(normalized);
        if (engine == null) {
            throw new QueryException(
                    QueryError.UNSUPPORTED_ENGINE, "unsupported query source type: " + normalized);
        }
        return engine;
    }

    public boolean supports(String sourceType) {
        return engines.containsKey(normalize(sourceType));
    }

    public Set<String> sourceTypes() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(engines.keySet()));
    }

    public static String normalize(String sourceType) {
        return sourceType == null ? "" : sourceType.trim().toUpperCase(Locale.ROOT);
    }
}
