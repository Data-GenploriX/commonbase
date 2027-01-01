package io.github.datagenplorix.commonbase.governance.metadata;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;

/**
 * Scheduler handler for {@code governance.metadata-sync}.
 *
 * <p>Params: {@code {"sourceId": 1, "schemas": ["public"]}}; {@code schemas}
 * is optional and defaults to all non-system schemas of the source.</p>
 */
@Component
public class MetadataSyncTaskHandler implements TaskHandler {

    public static final String TYPE = "governance.metadata-sync";
    private static final int MAX_ACTOR_LENGTH = 64;

    private final MetadataSyncService syncService;

    public MetadataSyncTaskHandler(MetadataSyncService syncService) {
        this.syncService = syncService;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String description() {
        return "同步数据源元数据（PostgreSQL/MySQL）";
    }

    @Override
    public void execute(TaskContext context) {
        if (context == null) {
            throw new IllegalArgumentException("task context must not be null");
        }
        long sourceId = parseSourceId(context.params().get("sourceId"));
        List<String> schemas = parseSchemas(context.params().get("schemas"));
        String actor = truncate("scheduler:" + context.taskCode(), MAX_ACTOR_LENGTH);
        AuditContext auditContext = AuditContext.system(actor);
        MetadataSyncRunView run = syncService.sync(sourceId, schemas, actor, auditContext);
        context.logger().info("governance.metadata-sync runId=" + run.id()
                + " sourceId=" + run.sourceId()
                + " status=" + run.status()
                + " tables=" + run.tableCount()
                + " columns=" + run.columnCount());
        if (!GovMetadataSyncRun.SUCCEEDED.equals(run.status())) {
            context.logger().error("governance.metadata-sync failed: " + run.errorMessage());
            throw new IllegalStateException(
                    "metadata sync failed for source " + sourceId + ": " + run.errorMessage());
        }
    }

    private static long parseSourceId(Object raw) {
        if (raw instanceof Number number) {
            long value = number.longValue();
            if (value > 0) {
                return value;
            }
        } else if (raw instanceof String text) {
            try {
                long value = Long.parseLong(text.trim());
                if (value > 0) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // fall through to the validation error below
            }
        }
        throw new IllegalArgumentException("params.sourceId is required and must be a positive number");
    }

    private static List<String> parseSchemas(Object raw) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("params.schemas must be an array of strings");
        }
        List<String> schemas = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof String text) || text.isBlank()) {
                throw new IllegalArgumentException("params.schemas must be an array of non-blank strings");
            }
            schemas.add(text.trim());
        }
        return schemas;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
