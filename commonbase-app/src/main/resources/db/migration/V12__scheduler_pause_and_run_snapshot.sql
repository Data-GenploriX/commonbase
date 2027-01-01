-- v1 hardening (scheduler M7/M8):
--   M7: persist the desired pause state of a task definition. The pause state
--       used to live only in Quartz (QRTZ_TRIGGERS.TRIGGER_STATE); if a trigger
--       was lost or rebuilt by reconciliation the task silently resumed. The
--       database value is now the desired state and schedule/reconcile align
--       Quartz (or the fake backend) to it.
--   M8: freeze the execution definition of a run (handler, params, timeout,
--       retry policy) at creation time so retries never execute with a changed
--       handler/params/retry policy. Existing rows keep NULL and fall back to
--       the current task definition.

ALTER TABLE sched_task_definition
    ADD COLUMN paused BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN sched_task_definition.paused IS
    '期望暂停状态：true 时暂停 cron 触发（不取消手动触发、已排队运行或在途重试）；实际触发器状态由调度器与对账对齐';

-- Preserve pauses that existed only in Quartz before this migration. Existing
-- installations may have paused triggers in QRTZ_TRIGGERS; without this
-- backfill the first reconciliation after the upgrade would resume them.
UPDATE sched_task_definition d
SET paused = TRUE
WHERE EXISTS (
    SELECT 1
    FROM qrtz_triggers t
    WHERE t.trigger_name = d.code
      AND t.trigger_group = 'commonbase-scheduler-jobs'
      AND t.trigger_state IN ('PAUSED', 'PAUSED_BLOCKED')
);

ALTER TABLE sched_task_run
    ADD COLUMN definition_snapshot TEXT;

COMMENT ON COLUMN sched_task_run.definition_snapshot IS
    '运行创建时冻结的执行定义快照 JSON（handlerType、params、timeoutSeconds、retryMaxAttempts、retryBackoffSeconds）；为空表示旧数据，按当前任务定义回退';
