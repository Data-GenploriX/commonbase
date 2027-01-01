package io.github.datagenplorix.commonbase.analytics.query;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Response of a controlled dataset (or cube) query.
 *
 * @param columns   result column metadata, {@code masked} from the engine
 * @param rows      row values in column order (masked values already applied)
 * @param page      requested page (1-based)
 * @param size      requested page size
 * @param truncated whether more rows exist after this page (engine row limit
 *                  was reached inside the page probe)
 */
public record QueryPageResult(
        List<QueryColumnView> columns,
        List<List<Object>> rows,
        int page,
        int size,
        boolean truncated) {

    public QueryPageResult {
        columns = columns == null ? List.of() : List.copyOf(columns);
        if (rows == null) {
            rows = List.of();
        } else {
            List<List<Object>> copied = new ArrayList<>(rows.size());
            for (List<Object> row : rows) {
                copied.add(row == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(row)));
            }
            rows = Collections.unmodifiableList(copied);
        }
    }
}
