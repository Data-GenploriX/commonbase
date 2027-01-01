package io.github.datagenplorix.commonbase.engine.mask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.engine.ResultColumn;
import io.github.datagenplorix.commonbase.engine.RowStream;
import io.github.datagenplorix.commonbase.system.policy.MaskType;

/**
 * Unit coverage of the masking strategies, the strategy registry (explicit
 * failure for unsupported mask types, replaceable strategies) and the
 * fail-closed mask plan resolution.
 */
class MaskingStrategiesTest {

    private final MaskingStrategies strategies = new MaskingStrategies(List.of());

    @Test
    void nullStrategyClearsEveryValue() {
        MaskingStrategy strategy = strategies.require(MaskType.NULL);
        assertThat(strategy.mask("secret")).isNull();
        assertThat(strategy.mask(12345)).isNull();
        assertThat(strategy.mask(null)).isNull();
    }

    @Test
    void partialStrategyKeepsFirstAndLastCharacter() {
        MaskingStrategy strategy = strategies.require(MaskType.PARTIAL);
        assertThat(strategy.mask(null)).isNull();
        assertThat(strategy.mask("")).isEqualTo("");
        assertThat(strategy.mask("a")).isEqualTo("*");
        assertThat(strategy.mask("ab")).isEqualTo("**");
        assertThat(strategy.mask("abc")).isEqualTo("a*c");
        assertThat(strategy.mask("13800138000")).isEqualTo("1*********0");
        assertThat(strategy.mask("中文测试")).isEqualTo("中**试");
        assertThat(strategy.mask(12345)).isEqualTo("1***5");
        assertThat(strategy.mask(1)).isEqualTo("*");
        assertThat(strategy.mask(new BigDecimal("12345.67"))).isEqualTo("1******7");
        assertThat(strategy.mask(new BigDecimal("1.00"))).isEqualTo("1**0");
        assertThat(strategy.mask(new byte[] {1, 2, 3})).isEqualTo("***");
    }

    @Test
    void unsupportedMaskTypeFailsExplicitly() {
        assertThatThrownBy(() -> strategies.require(null))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.MASKING_FAILED));
        assertThat(strategies.supports(MaskType.NULL)).isTrue();
        assertThat(strategies.supports(MaskType.PARTIAL)).isTrue();
        assertThat(strategies.supports(null)).isFalse();
    }

    @Test
    void customStrategyCanReplaceTheBuiltInStrategy() {
        MaskingStrategy custom = new MaskingStrategy() {
            @Override
            public MaskType maskType() {
                return MaskType.PARTIAL;
            }

            @Override
            public Object mask(Object value) {
                return "custom";
            }
        };
        MaskingStrategies replaced = new MaskingStrategies(List.of(custom));

        assertThat(replaced.require(MaskType.PARTIAL).mask("secret")).isEqualTo("custom");
        assertThat(replaced.require(MaskType.NULL).mask("secret")).isNull();
    }

    @Test
    void maskPlanResolvesExactAndCaseInsensitiveColumnsAndFailsClosed() {
        List<ResultColumn> columns = List.of(
                new ResultColumn("id", "int8", Types.BIGINT, false),
                new ResultColumn("phone", "varchar", Types.VARCHAR, false),
                new ResultColumn("EMAIL", "varchar", Types.VARCHAR, false));
        Map<String, MaskType> masks = new LinkedHashMap<>();
        masks.put("phone", MaskType.NULL);
        masks.put("Email", MaskType.PARTIAL);

        MaskPlan plan = MaskPlan.resolve(columns, masks, strategies);

        assertThat(plan.columns()).extracting(ResultColumn::masked)
                .containsExactly(false, true, true);
        assertThat(plan.maskedColumnCount()).isEqualTo(2);
        assertThat(plan.strategiesByColumn()).containsOnlyKeys(1, 2);
        assertThat(plan.strategiesByColumn().get(1).maskType()).isEqualTo(MaskType.NULL);
        assertThat(plan.strategiesByColumn().get(2).maskType()).isEqualTo(MaskType.PARTIAL);

        assertThatThrownBy(() -> MaskPlan.resolve(
                columns, Map.of("missing_column", MaskType.PARTIAL), strategies))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.MASKING_FAILED))
                .hasMessageContaining("missing_column");
    }

    @Test
    void maskPlanWithoutMasksLeavesColumnsUntouched() {
        List<ResultColumn> columns = List.of(
                new ResultColumn("id", "int8", Types.BIGINT, true));
        MaskPlan plan = MaskPlan.resolve(columns, Map.of(), strategies);

        assertThat(plan.columns()).extracting(ResultColumn::masked).containsExactly(false);
        assertThat(plan.maskedColumnCount()).isZero();
        assertThat(plan.strategiesByColumn()).isEmpty();
    }

    @Test
    void maskPlanMasksEveryDuplicateLabelColumnAndNeverOnlyTheFirst() {
        List<ResultColumn> columns = List.of(
                new ResultColumn("phone", "varchar", Types.VARCHAR, false),
                new ResultColumn("id", "int8", Types.BIGINT, false),
                new ResultColumn("phone", "varchar", Types.VARCHAR, false));
        MaskPlan plan = MaskPlan.resolve(columns, Map.of("phone", MaskType.PARTIAL), strategies);

        assertThat(plan.columns()).extracting(ResultColumn::masked)
                .containsExactly(true, false, true);
        assertThat(plan.maskedColumnCount()).isEqualTo(2);
        assertThat(plan.strategiesByColumn()).containsOnlyKeys(0, 2);
    }

    @Test
    void maskPlanMatchesAllCaseInsensitiveColumnsAndKeepsTheStrongestMaskOnConflict() {
        List<ResultColumn> columns = List.of(
                new ResultColumn("phone", "varchar", Types.VARCHAR, false),
                new ResultColumn("PHONE", "varchar", Types.VARCHAR, false),
                new ResultColumn("Phone", "varchar", Types.VARCHAR, false),
                new ResultColumn("id", "int8", Types.BIGINT, false));
        Map<String, MaskType> masks = new LinkedHashMap<>();
        masks.put("phone", MaskType.PARTIAL);
        masks.put("PHONE", MaskType.NULL);
        MaskPlan plan = MaskPlan.resolve(columns, masks, strategies);

        assertThat(plan.columns()).extracting(ResultColumn::masked)
                .containsExactly(true, true, true, false);
        assertThat(plan.maskedColumnCount()).isEqualTo(3);
        assertThat(plan.strategiesByColumn().get(0).maskType()).isEqualTo(MaskType.NULL);
        assertThat(plan.strategiesByColumn().get(1).maskType()).isEqualTo(MaskType.NULL);
        assertThat(plan.strategiesByColumn().get(2).maskType()).isEqualTo(MaskType.NULL);
    }

    @Test
    void maskPlanMasksAllColumnsMatchingOneLabelCaseInsensitively() {
        List<ResultColumn> columns = List.of(
                new ResultColumn("PHONE", "varchar", Types.VARCHAR, false),
                new ResultColumn("phone", "varchar", Types.VARCHAR, false));
        MaskPlan plan = MaskPlan.resolve(columns, Map.of("phone", MaskType.PARTIAL), strategies);

        assertThat(plan.columns()).extracting(ResultColumn::masked).containsExactly(true, true);
        assertThat(plan.maskedColumnCount()).isEqualTo(2);
    }

    @Test
    void maskingRowStreamAppliesStrategiesByColumnIndex() {
        RowStream raw = new ListRowStream(List.of(
                new Object[] {1L, "13800138000", 12345},
                new Object[] {2L, null, 1}));
        Map<Integer, MaskingStrategy> selected = new LinkedHashMap<>();
        selected.put(1, strategies.require(MaskType.PARTIAL));
        selected.put(2, strategies.require(MaskType.NULL));

        try (MaskingRowStream stream = new MaskingRowStream(raw, selected)) {
            assertThat(stream.next()).containsExactly(1L, "1*********0", null);
            assertThat(stream.next()).containsExactly(2L, null, null);
            assertThat(stream.next()).isNull();
        }
        assertThat(raw.isClosed()).isTrue();
    }

    private static final class ListRowStream implements RowStream {

        private final List<Object[]> rows;
        private int index;
        private boolean closed;

        private ListRowStream(List<Object[]> rows) {
            this.rows = new ArrayList<>(rows);
        }

        @Override
        public Object[] next() {
            if (index >= rows.size()) {
                return null;
            }
            return rows.get(index++);
        }

        @Override
        public boolean isClosed() {
            return closed;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
