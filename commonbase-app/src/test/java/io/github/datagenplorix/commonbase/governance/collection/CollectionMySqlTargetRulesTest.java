package io.github.datagenplorix.commonbase.governance.collection;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * MySQL-only rules that can be verified without a MySQL server (M10a): only
 * InnoDB existing target tables are accepted, and unknown/read-failure engine
 * information fails closed before any DML. Real MySQL execution is not part of
 * the isolated compose environment; the decision rule and SQL shapes are pinned
 * here and in {@link CollectionSqlSupportTest}.
 */
class CollectionMySqlTargetRulesTest {

    @Test
    void onlyInnoDbExistingTargetsAreAccepted() {
        assertThatCode(() -> CollectionExecutionService.validateMySqlTargetEngine(
                "shop", "orders", "InnoDB")).doesNotThrowAnyException();
        assertThatCode(() -> CollectionExecutionService.validateMySqlTargetEngine(
                "shop", "orders", "innodb")).doesNotThrowAnyException();

        assertThatThrownBy(() -> CollectionExecutionService.validateMySqlTargetEngine(
                "shop", "orders", "MyISAM"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("storage engine MyISAM")
                .hasMessageContaining("only InnoDB is supported")
                .hasMessageContaining("shop.orders");
        assertThatThrownBy(() -> CollectionExecutionService.validateMySqlTargetEngine(
                "shop", "orders", "MEMORY"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("MEMORY");
    }

    @Test
    void unknownOrUnreadableEngineFailsClosed() {
        assertThatThrownBy(() -> CollectionExecutionService.validateMySqlTargetEngine(
                "shop", "orders", null))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("uses storage engine unknown")
                .hasMessageContaining("only InnoDB is supported");
        assertThatThrownBy(() -> CollectionExecutionService.validateMySqlTargetEngine(
                "shop", "orders", "  "))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("uses storage engine unknown");
    }
}
