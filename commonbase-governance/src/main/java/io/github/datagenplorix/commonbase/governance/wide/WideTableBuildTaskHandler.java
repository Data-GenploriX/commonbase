package io.github.datagenplorix.commonbase.governance.wide;

import java.util.UUID;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;

/**
 * Scheduler handler for {@code governance.wide-table-build}.
 *
 * <p>Params: {@code {"assetId": "<uuid>"}}. The handler delegates to
 * {@link WideTableBuildService}, which uses the scheduler run id
 * ({@link TaskContext#runId()}) as the {@code gov_wide_table_build} primary key
 * and rethrows failures so the scheduler marks the run failed. The manual task
 * code is stable per asset ({@code gov.wide-table.<assetId>}).</p>
 */
@Component
public class WideTableBuildTaskHandler implements TaskHandler {

    private static final int MAX_ACTOR_LENGTH = 64;

    private final WideTableBuildService buildService;

    public WideTableBuildTaskHandler(WideTableBuildService buildService) {
        this.buildService = buildService;
    }

    @Override
    public String type() {
        return WideTableBuildService.HANDLER_TYPE;
    }

    @Override
    public String description() {
        return "物化宽表到目标数据源（PostgreSQL/MySQL 全量重建）";
    }

    @Override
    public void execute(TaskContext context) {
        if (context == null) {
            throw new IllegalArgumentException("task context must not be null");
        }
        UUID assetId = parseAssetId(context.params().get("assetId"));
        String actor = truncate("scheduler:" + context.taskCode(), MAX_ACTOR_LENGTH);
        buildService.executeBuild(
                context.runId(),
                assetId,
                context.taskCode(),
                actor,
                context.timeoutSeconds(),
                context::isCancelled,
                context::isTimedOut,
                context.logger(),
                AuditContext.system(actor));
    }

    static UUID parseAssetId(Object raw) {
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
        throw new IllegalArgumentException("params.assetId is required and must be a UUID");
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
