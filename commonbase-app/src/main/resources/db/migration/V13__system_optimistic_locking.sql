-- v1 hardening (M3): optimistic locking for system identity entities.
-- Adds a numeric version column to sys_user, sys_role and sys_resource. The
-- entity layer (@Version) increments it on every update and rejects stale
-- concurrent writes with HTTP 409 conflict instead of silently overwriting.
--
-- Additive migration only: V1-V10 are untouched. Existing rows receive version
-- 0, which is a valid initial JPA @Version value; no data backfill is needed.

ALTER TABLE sys_user
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE sys_role
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE sys_resource
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

COMMENT ON COLUMN sys_user.version IS '乐观锁版本号；每次更新递增，用于检测并发修改冲突';
COMMENT ON COLUMN sys_role.version IS '乐观锁版本号；每次更新递增，用于检测并发修改冲突';
COMMENT ON COLUMN sys_resource.version IS '乐观锁版本号；每次更新递增，用于检测并发修改冲突';
