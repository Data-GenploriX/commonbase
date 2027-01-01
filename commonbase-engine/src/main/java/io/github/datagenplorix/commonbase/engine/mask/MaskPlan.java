package io.github.datagenplorix.commonbase.engine.mask;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.engine.ResultColumn;
import io.github.datagenplorix.commonbase.system.policy.MaskType;

/**
 * Resolves the policy masks of column bindings against the result columns of a
 * statement.
 *
 * <p>For every masked output label all matching result columns are masked:
 * first every column whose label equals the mask label exactly, then every
 * column whose label equals it case-insensitively. Duplicate labels (for
 * example a join returning two {@code phone} columns, or aliases that differ
 * only in case) are therefore always masked completely; a column is never left
 * unmasked just because an earlier column with the same label was masked
 * first. If the same column is matched by labels with different mask types,
 * the stronger mask wins ({@code NULL} over {@code PARTIAL}).</p>
 *
 * <p>A mask label that matches no result column fails closed with
 * {@link QueryError#MASKING_FAILED}, so a governed column can never be
 * returned unmasked because of an alias mismatch.</p>
 */
public final class MaskPlan {

    private final List<ResultColumn> columns;
    private final Map<Integer, MaskingStrategy> strategiesByColumn;
    private final int maskedColumnCount;

    private MaskPlan(
            List<ResultColumn> columns,
            Map<Integer, MaskingStrategy> strategiesByColumn,
            int maskedColumnCount) {
        this.columns = List.copyOf(columns);
        this.strategiesByColumn = Map.copyOf(strategiesByColumn);
        this.maskedColumnCount = maskedColumnCount;
    }

    /**
     * @param columns           raw result columns
     * @param masksByOutputName mask per result column label; an empty map means
     *                          nothing is masked
     * @param strategies        masking strategy registry
     * @throws QueryException with {@link QueryError#MASKING_FAILED} when a mask
     *                        cannot be applied
     */
    public static MaskPlan resolve(
            List<ResultColumn> columns,
            Map<String, MaskType> masksByOutputName,
            MaskingStrategies strategies) {
        if (columns == null) {
            throw new IllegalArgumentException("columns must not be null");
        }
        if (masksByOutputName == null || masksByOutputName.isEmpty()) {
            List<ResultColumn> unmasked = columns.stream()
                    .map(column -> column.withMasked(false))
                    .toList();
            return new MaskPlan(unmasked, Map.of(), 0);
        }
        Map<Integer, MaskType> maskByIndex = new TreeMap<>();
        Set<String> missing = new LinkedHashSet<>();
        for (Map.Entry<String, MaskType> entry : masksByOutputName.entrySet()) {
            String label = entry.getKey();
            MaskType maskType = entry.getValue();
            if (label == null || label.isEmpty()) {
                throw new QueryException(QueryError.MASKING_FAILED, "mask label must not be blank");
            }
            if (maskType == null) {
                throw new QueryException(
                        QueryError.MASKING_FAILED, "mask policy has no mask type for column: " + label);
            }
            // Validate the strategy up front so unsupported masks fail explicitly.
            strategies.require(maskType);
            Set<Integer> matched = new LinkedHashSet<>();
            // 1. All exact label matches.
            for (int index = 0; index < columns.size(); index++) {
                if (columns.get(index).name().equals(label)) {
                    matched.add(index);
                }
            }
            // 2. All case-insensitive matches (union with the exact matches), so
            //    duplicate labels and labels differing only by case are all
            //    masked instead of just the first column.
            String lowerLabel = label.toLowerCase(Locale.ROOT);
            for (int index = 0; index < columns.size(); index++) {
                if (columns.get(index).name().toLowerCase(Locale.ROOT).equals(lowerLabel)) {
                    matched.add(index);
                }
            }
            if (matched.isEmpty()) {
                missing.add(label);
                continue;
            }
            for (int index : matched) {
                maskByIndex.merge(index, maskType, MaskingStrategies::stronger);
            }
        }
        if (!missing.isEmpty()) {
            throw new QueryException(
                    QueryError.MASKING_FAILED,
                    "masked column is not present in the query result: " + String.join(", ", missing));
        }
        List<ResultColumn> resolvedColumns = new ArrayList<>(columns.size());
        Map<Integer, MaskingStrategy> strategyByIndex = new LinkedHashMap<>();
        for (int index = 0; index < columns.size(); index++) {
            MaskType maskType = maskByIndex.get(index);
            if (maskType == null) {
                resolvedColumns.add(columns.get(index).withMasked(false));
            } else {
                resolvedColumns.add(columns.get(index).withMasked(true));
                strategyByIndex.put(index, strategies.require(maskType));
            }
        }
        return new MaskPlan(resolvedColumns, strategyByIndex, maskByIndex.size());
    }

    public List<ResultColumn> columns() {
        return columns;
    }

    public Map<Integer, MaskingStrategy> strategiesByColumn() {
        return strategiesByColumn;
    }

    public int maskedColumnCount() {
        return maskedColumnCount;
    }
}
