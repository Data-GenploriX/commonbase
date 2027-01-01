package io.github.datagenplorix.commonbase.governance.collection;

import java.util.UUID;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;

/**
 * Scheduler handler for {@code governance.collection-run}.
 *
 * <p>Params: {@code {"collectionId": "<uuid>"}}. The handler delegates to
 * {@link CollectionExecutionService}, writes the matching
 * {@code gov_collection_run} row (run id = {@link TaskContext#runId()}), logs
 * through {@link TaskContext#logger()}, checks cancellation/timeout while
 * copying and throws on failure so the scheduler marks the run failed.</p>
 */
@Component
public class CollectionTaskHandler implements TaskHandler {

    public static final String TYPE = "governance.collection-run";

    private final CollectionExecutionService executionService;

    public CollectionTaskHandler(CollectionExecutionService executionService) {
        this.executionService = executionService;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String description() {
        return "执行数据采集（来源物理表/视图 → 目标 PostgreSQL/MySQL）";
    }

    @Override
    public void execute(TaskContext context) {
        if (context == null) {
            throw new IllegalArgumentException("task context must not be null");
        }
        UUID collectionId = parseCollectionId(context.params().get("collectionId"));
        executionService.execute(collectionId, context);
    }

    private static UUID parseCollectionId(Object raw) {
        if (raw instanceof UUID uuid) {
            return uuid;
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return UUID.fromString(text.trim());
            } catch (IllegalArgumentException ignored) {
                // fall through to the validation error below
            }
        }
        throw new IllegalArgumentException("params.collectionId is required and must be a UUID");
    }
}
