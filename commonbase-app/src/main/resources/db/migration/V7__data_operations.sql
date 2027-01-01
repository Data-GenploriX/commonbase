-- Phase 7: collections, wide-table materialization, logical-model execution
-- and data quality execution. Scheduler task definitions may be manual-only
-- (no cron) when they are created by governance run endpoints.

ALTER TABLE sched_task_definition
    ALTER COLUMN cron_expression DROP NOT NULL;

ALTER TABLE gov_asset
    ADD COLUMN execution_source_id BIGINT,
    ADD COLUMN target_schema_name VARCHAR(128),
    ADD COLUMN materialized_asset_id UUID,
    ADD COLUMN materialized_at TIMESTAMPTZ;

ALTER TABLE gov_asset
    ADD CONSTRAINT fk_gov_asset_execution_source
        FOREIGN KEY (execution_source_id) REFERENCES gov_data_source (id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_gov_asset_materialized_asset
        FOREIGN KEY (materialized_asset_id) REFERENCES gov_asset (id) ON DELETE SET NULL;

CREATE INDEX idx_gov_asset_execution_source ON gov_asset (execution_source_id);
CREATE INDEX idx_gov_asset_materialized_asset ON gov_asset (materialized_asset_id);

COMMENT ON COLUMN gov_asset.execution_source_id IS '逻辑模型执行数据源主键；模型可通过该数据源执行 definition_sql；为空时不可查询';
COMMENT ON COLUMN gov_asset.target_schema_name IS '宽表物化的目标 schema/数据库名；Phase 7 物化必填';
COMMENT ON COLUMN gov_asset.materialized_asset_id IS '宽表最近一次成功物化生成的物理资产 UUID';
COMMENT ON COLUMN gov_asset.materialized_at IS '宽表最近一次成功物化时间';

CREATE TABLE gov_collection (
    id UUID PRIMARY KEY,
    code VARCHAR(128) NOT NULL,
    name VARCHAR(256) NOT NULL,
    description VARCHAR(1024),
    source_asset_id UUID NOT NULL,
    target_source_id BIGINT NOT NULL,
    target_schema_name VARCHAR(128) NOT NULL,
    target_table_name VARCHAR(256) NOT NULL,
    write_mode VARCHAR(16) NOT NULL,
    create_target BOOLEAN NOT NULL DEFAULT TRUE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_gov_collection_code UNIQUE (code),
    CONSTRAINT fk_gov_collection_source_asset FOREIGN KEY (source_asset_id) REFERENCES gov_asset (id) ON DELETE RESTRICT,
    CONSTRAINT fk_gov_collection_target_source FOREIGN KEY (target_source_id) REFERENCES gov_data_source (id) ON DELETE RESTRICT
);

COMMENT ON TABLE gov_collection IS '数据采集定义表：物理表/视图到目标数据源的批量复制';
COMMENT ON COLUMN gov_collection.id IS '采集定义稳定 UUID';
COMMENT ON COLUMN gov_collection.code IS '采集编码，全局唯一';
COMMENT ON COLUMN gov_collection.name IS '采集显示名称';
COMMENT ON COLUMN gov_collection.description IS '采集说明';
COMMENT ON COLUMN gov_collection.source_asset_id IS '来源治理资产 UUID，必须是物理表或视图';
COMMENT ON COLUMN gov_collection.target_source_id IS '目标数据源主键，当前支持 PostgreSQL/MySQL';
COMMENT ON COLUMN gov_collection.target_schema_name IS '目标 schema 或数据库名';
COMMENT ON COLUMN gov_collection.target_table_name IS '目标表名';
COMMENT ON COLUMN gov_collection.write_mode IS '写入模式：FULL_OVERWRITE、APPEND';
COMMENT ON COLUMN gov_collection.create_target IS '目标表不存在时是否自动建表；自动建表带表/列注释';
COMMENT ON COLUMN gov_collection.enabled IS '是否启用；禁用后不可运行';
COMMENT ON COLUMN gov_collection.created_by IS '创建人';
COMMENT ON COLUMN gov_collection.updated_by IS '最近修改人';
COMMENT ON COLUMN gov_collection.created_at IS '创建时间';
COMMENT ON COLUMN gov_collection.updated_at IS '最近更新时间';

CREATE INDEX idx_gov_collection_source_asset ON gov_collection (source_asset_id);
CREATE INDEX idx_gov_collection_target_source ON gov_collection (target_source_id);

CREATE TABLE gov_collection_run (
    run_id UUID PRIMARY KEY,
    collection_id UUID NOT NULL,
    task_code VARCHAR(128),
    status VARCHAR(16) NOT NULL,
    rows_read BIGINT NOT NULL DEFAULT 0,
    rows_written BIGINT NOT NULL DEFAULT 0,
    error_message TEXT,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by VARCHAR(64),
    CONSTRAINT fk_gov_collection_run_collection FOREIGN KEY (collection_id) REFERENCES gov_collection (id) ON DELETE CASCADE
);

COMMENT ON TABLE gov_collection_run IS '数据采集运行记录表，与调度运行 ID 一一对应';
COMMENT ON COLUMN gov_collection_run.run_id IS '调度运行 UUID，与调度运行关联';
COMMENT ON COLUMN gov_collection_run.collection_id IS '采集定义 UUID';
COMMENT ON COLUMN gov_collection_run.task_code IS '调度任务编码';
COMMENT ON COLUMN gov_collection_run.status IS '运行状态：QUEUED、RUNNING、SUCCEEDED、FAILED、CANCELLED';
COMMENT ON COLUMN gov_collection_run.rows_read IS '从来源读取的行数';
COMMENT ON COLUMN gov_collection_run.rows_written IS '写入目标表的行数';
COMMENT ON COLUMN gov_collection_run.error_message IS '失败或取消摘要，不保存密码和结果数据';
COMMENT ON COLUMN gov_collection_run.started_at IS '开始时间';
COMMENT ON COLUMN gov_collection_run.finished_at IS '结束时间';
COMMENT ON COLUMN gov_collection_run.created_at IS '记录创建时间';
COMMENT ON COLUMN gov_collection_run.created_by IS '触发人';

CREATE INDEX idx_gov_collection_run_collection ON gov_collection_run (collection_id, created_at DESC);

CREATE TABLE gov_wide_table_build (
    run_id UUID PRIMARY KEY,
    asset_id UUID NOT NULL,
    task_code VARCHAR(128),
    status VARCHAR(16) NOT NULL,
    target_source_id BIGINT,
    target_schema_name VARCHAR(128),
    target_table_name VARCHAR(256),
    rows_written BIGINT NOT NULL DEFAULT 0,
    error_message TEXT,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by VARCHAR(64),
    CONSTRAINT fk_gov_wide_table_build_asset FOREIGN KEY (asset_id) REFERENCES gov_asset (id) ON DELETE CASCADE
);

COMMENT ON TABLE gov_wide_table_build IS '宽表物化构建运行记录表';
COMMENT ON COLUMN gov_wide_table_build.run_id IS '调度运行 UUID，与调度运行关联';
COMMENT ON COLUMN gov_wide_table_build.asset_id IS '宽表资产 UUID';
COMMENT ON COLUMN gov_wide_table_build.task_code IS '调度任务编码';
COMMENT ON COLUMN gov_wide_table_build.status IS '构建状态：QUEUED、RUNNING、SUCCEEDED、FAILED、CANCELLED';
COMMENT ON COLUMN gov_wide_table_build.target_source_id IS '本次物化目标数据源主键';
COMMENT ON COLUMN gov_wide_table_build.target_schema_name IS '本次物化目标 schema/数据库名';
COMMENT ON COLUMN gov_wide_table_build.target_table_name IS '本次物化目标表名';
COMMENT ON COLUMN gov_wide_table_build.rows_written IS '物化写入的行数';
COMMENT ON COLUMN gov_wide_table_build.error_message IS '失败或取消摘要，不保存密码和结果数据';
COMMENT ON COLUMN gov_wide_table_build.started_at IS '开始时间';
COMMENT ON COLUMN gov_wide_table_build.finished_at IS '结束时间';
COMMENT ON COLUMN gov_wide_table_build.created_at IS '记录创建时间';
COMMENT ON COLUMN gov_wide_table_build.created_by IS '触发人';

CREATE INDEX idx_gov_wide_table_build_asset ON gov_wide_table_build (asset_id, created_at DESC);

CREATE TABLE gov_quality_check_run (
    run_id UUID PRIMARY KEY,
    task_code VARCHAR(128),
    asset_id UUID,
    rule_ids TEXT,
    status VARCHAR(16) NOT NULL,
    rule_count INTEGER NOT NULL DEFAULT 0,
    passed_count INTEGER NOT NULL DEFAULT 0,
    failed_count INTEGER NOT NULL DEFAULT 0,
    error_count INTEGER NOT NULL DEFAULT 0,
    message TEXT,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by VARCHAR(64)
);

COMMENT ON TABLE gov_quality_check_run IS '数据质量批量检查运行记录表';
COMMENT ON COLUMN gov_quality_check_run.run_id IS '调度运行 UUID，与调度运行及质量结果关联';
COMMENT ON COLUMN gov_quality_check_run.task_code IS '调度任务编码';
COMMENT ON COLUMN gov_quality_check_run.asset_id IS '资产级批量检查的资产 UUID；按规则检查时可为空';
COMMENT ON COLUMN gov_quality_check_run.rule_ids IS '本次检查的规则 UUID 列表，JSON 数组文本';
COMMENT ON COLUMN gov_quality_check_run.status IS '检查状态：QUEUED、RUNNING、SUCCEEDED、FAILED、CANCELLED';
COMMENT ON COLUMN gov_quality_check_run.rule_count IS '本次检查规则数';
COMMENT ON COLUMN gov_quality_check_run.passed_count IS '通过规则数';
COMMENT ON COLUMN gov_quality_check_run.failed_count IS '未通过规则数';
COMMENT ON COLUMN gov_quality_check_run.error_count IS '执行错误规则数';
COMMENT ON COLUMN gov_quality_check_run.message IS '运行摘要，不保存被检查数据';
COMMENT ON COLUMN gov_quality_check_run.started_at IS '开始时间';
COMMENT ON COLUMN gov_quality_check_run.finished_at IS '结束时间';
COMMENT ON COLUMN gov_quality_check_run.created_at IS '记录创建时间';
COMMENT ON COLUMN gov_quality_check_run.created_by IS '触发人';

CREATE INDEX idx_gov_quality_check_run_created ON gov_quality_check_run (created_at DESC);
CREATE INDEX idx_gov_quality_check_run_asset ON gov_quality_check_run (asset_id);

-- Seed Phase 7 menus and permissions through parent lookups.
INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:governance:collections', '数据采集', 'MENU', '/governance/collections', NULL, 60, TRUE
FROM sys_resource WHERE code = 'menu:governance';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled) VALUES
    (NULL, 'governance:collection:read', '查看数据采集', 'API', NULL, 'GET', 260, TRUE),
    (NULL, 'governance:collection:create', '创建数据采集', 'API', NULL, 'POST', 261, TRUE),
    (NULL, 'governance:collection:update', '更新数据采集', 'API', NULL, 'PUT', 262, TRUE),
    (NULL, 'governance:collection:delete', '删除数据采集', 'API', NULL, 'DELETE', 263, TRUE),
    (NULL, 'governance:collection:run', '运行数据采集', 'API', NULL, 'POST', 264, TRUE),
    (NULL, 'governance:wide-table:read', '查看宽表物化记录', 'API', NULL, 'GET', 270, TRUE),
    (NULL, 'governance:wide-table:build', '物化宽表', 'API', NULL, 'POST', 271, TRUE),
    (NULL, 'governance:quality:run', '执行质量检查', 'API', NULL, 'POST', 252, TRUE);

SELECT setval(pg_get_serial_sequence('sys_resource', 'id'), (SELECT MAX(id) FROM sys_resource));
