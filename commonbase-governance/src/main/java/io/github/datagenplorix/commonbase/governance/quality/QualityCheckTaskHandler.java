package io.github.datagenplorix.commonbase.governance.quality;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;

/**
 * Scheduler handler for {@code governance.quality-check}.
 *
 * <p>Params: {@code {"ruleId": <id>}}, {@code {"ruleIds": [<id>...]}} or
 * {@code {"assetId": "<uuid>"}} (check the enabled rules of that asset). The
 * handler delegates to {@link QualityExecutionService}, writes one
 * {@code gov_quality_check_run} batch row and per-rule
 * {@code gov_quality_result} rows, logs through {@link TaskContext#logger()},
 * checks cancellation/timeout before each rule and throws when the batch has
 * errors so the scheduler marks the run failed.</p>
 */
@Component
public class QualityCheckTaskHandler implements TaskHandler {

    public static final String TYPE = "governance.quality-check";

    private final QualityExecutionService executionService;

    public QualityCheckTaskHandler(QualityExecutionService executionService) {
        this.executionService = executionService;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String description() {
        return "执行数据质量规则（NOT_NULL/UNIQUE/REGEX/RANGE/ROW_COUNT）";
    }

    @Override
    public void execute(TaskContext context) {
        if (context == null) {
            throw new IllegalArgumentException("task context must not be null");
        }
        executionService.execute(context);
    }
}
