-- v1 hardening (M9): durable target-switch state for wide-table builds.
--
-- The target switch is the only non-idempotent step of a wide-table build and
-- cannot be rolled back on MySQL (DDL commits implicitly). Persisting a
-- switch intent before the switch and the committed state together with the
-- SUCCEEDED marker lets startup recovery tell "interrupted before the switch"
-- apart from "interrupted after the switch but before the build row was
-- finalized", without blindly claiming an unknown target table.
--
-- switch_state values:
--   NULL       no switch was attempted (or legacy row created before V15)
--   PENDING    switch intent persisted; the target table may or may not have
--              been switched and must be verified physically during recovery
--   COMMITTED  switch confirmed; the build row should be SUCCEEDED
--   ABORTED    switch did not happen or was not adopted; the target table was
--              left untouched
-- switched_at is only written together with COMMITTED.

ALTER TABLE gov_wide_table_build
    ADD COLUMN switch_state VARCHAR(16),
    ADD COLUMN switched_at TIMESTAMPTZ;

COMMENT ON COLUMN gov_wide_table_build.switch_state IS '目标表切换状态：PENDING=已持久化切换意图并可能在恢复时按物理表核对；COMMITTED=已确认切换成功；ABORTED=未切换或未认领目标表；为空=未进入切换或 V15 前的旧记录';
COMMENT ON COLUMN gov_wide_table_build.switched_at IS '目标表切换确认成功的时间；仅在 switch_state=COMMITTED 时写入';
