package io.github.datagenplorix.commonbase.analytics.query;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.QueryService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Page boundary guard of the shared query executor: a page size larger than
 * the engine's configured maximum rows would be silently capped by the engine
 * (returning a short page), so the executor rejects it before touching the
 * query service. The one-argument constructor remains available for callers
 * that use the engine defaults.
 */
class QueryPageExecutorGuardTest {

    @Test
    void rejectsPageSizeAboveEngineMaxRowsBeforeExecuting() {
        QueryService queryService = mock(QueryService.class);
        QueryProperties properties = new QueryProperties();
        properties.setMaxRows(2);
        QueryPageExecutor executor = new QueryPageExecutor(queryService, properties);

        assertThatThrownBy(() -> executor.execute(
                1L, "select 1", List.of(), List.of(), 1, 3, "user", null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("engine max rows");
        verifyNoInteractions(queryService);
    }

    @Test
    void rejectsNonPositivePageAndSize() {
        QueryPageExecutor executor = new QueryPageExecutor(mock(QueryService.class));
        assertThatThrownBy(() -> executor.execute(
                1L, "select 1", List.of(), List.of(), 0, 10, "user", null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("page");
        assertThatThrownBy(() -> executor.execute(
                1L, "select 1", List.of(), List.of(), 1, 0, "user", null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("size");
    }
}
