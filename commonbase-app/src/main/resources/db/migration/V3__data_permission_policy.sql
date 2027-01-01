-- Phase 2: column-level data permission policy model.
-- Global rule: every table and column created here must have a comment.

CREATE TABLE data_permission_policy (
    id BIGSERIAL PRIMARY KEY,
    subject_type VARCHAR(32) NOT NULL,
    subject_id VARCHAR(128) NOT NULL,
    resource_type VARCHAR(32) NOT NULL,
    resource_id VARCHAR(256) NOT NULL,
    action VARCHAR(32) NOT NULL,
    effect VARCHAR(16) NOT NULL,
    mask_type VARCHAR(32),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_by VARCHAR(64),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_data_permission_effect CHECK (effect IN ('DENY', 'MASK')),
    CONSTRAINT ck_data_permission_mask CHECK (
        (effect = 'MASK' AND mask_type IN ('NULL', 'PARTIAL'))
        OR (effect = 'DENY' AND mask_type IS NULL)
    )
);

COMMENT ON TABLE data_permission_policy IS '数据权限策略表，支持用户、角色及未来组织树节点的数据集/表/列级策略';
COMMENT ON COLUMN data_permission_policy.id IS '策略主键';
COMMENT ON COLUMN data_permission_policy.subject_type IS '策略主体类型：USER、ROLE，未来可扩展 ORG_NODE 等自定义组织树节点';
COMMENT ON COLUMN data_permission_policy.subject_id IS '策略主体标识，按 subject_type 解释；未来组织树节点使用提供者定义的稳定节点标识';
COMMENT ON COLUMN data_permission_policy.resource_type IS '数据资源类型：DATASET 数据集、TABLE 表、COLUMN 列，或后续扩展类型';
COMMENT ON COLUMN data_permission_policy.resource_id IS '数据资源稳定标识；COLUMN 类型使用治理模块提供的稳定列 ID';
COMMENT ON COLUMN data_permission_policy.action IS '数据操作：QUERY 查询、PREVIEW 预览、EXPORT 导出，或后续扩展动作';
COMMENT ON COLUMN data_permission_policy.effect IS '策略效果：DENY 拒绝、MASK 脱敏；未命中策略时默认允许';
COMMENT ON COLUMN data_permission_policy.mask_type IS '脱敏方式：NULL 置空、PARTIAL 部分脱敏；仅 effect=MASK 时生效';
COMMENT ON COLUMN data_permission_policy.enabled IS '策略是否启用';
COMMENT ON COLUMN data_permission_policy.created_by IS '创建者用户名';
COMMENT ON COLUMN data_permission_policy.created_at IS '创建时间';
COMMENT ON COLUMN data_permission_policy.updated_by IS '最近更新者用户名';
COMMENT ON COLUMN data_permission_policy.updated_at IS '最近更新时间';

CREATE INDEX idx_data_permission_subject ON data_permission_policy (subject_type, subject_id);
CREATE INDEX idx_data_permission_resource ON data_permission_policy (resource_type, resource_id);
