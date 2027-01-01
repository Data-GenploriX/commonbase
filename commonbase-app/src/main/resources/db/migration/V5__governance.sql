-- Phase 4: governance core (data sources, metadata, catalog, classification, lineage, quality).
-- Global rule: every table and column must have a comment.

CREATE TABLE gov_data_source (
    id BIGSERIAL PRIMARY KEY,
    code VARCHAR(128) NOT NULL,
    name VARCHAR(128) NOT NULL,
    source_type VARCHAR(32) NOT NULL,
    jdbc_url VARCHAR(1024) NOT NULL,
    username VARCHAR(255) NOT NULL,
    password_cipher TEXT NOT NULL,
    description VARCHAR(512),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    last_sync_at TIMESTAMPTZ,
    last_sync_status VARCHAR(16),
    last_sync_message VARCHAR(1024),
    version BIGINT NOT NULL DEFAULT 0,
    created_by VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_by VARCHAR(64),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_gov_data_source_code UNIQUE (code)
);

COMMENT ON TABLE gov_data_source IS '治理数据源连接表';
COMMENT ON COLUMN gov_data_source.id IS '数据源主键';
COMMENT ON COLUMN gov_data_source.code IS '数据源编码，全局唯一且创建后不可修改';
COMMENT ON COLUMN gov_data_source.name IS '数据源显示名称';
COMMENT ON COLUMN gov_data_source.source_type IS '数据源类型：POSTGRESQL、MYSQL 等';
COMMENT ON COLUMN gov_data_source.jdbc_url IS 'JDBC 连接地址；禁止在 URL 中写入密码';
COMMENT ON COLUMN gov_data_source.username IS '连接用户名';
COMMENT ON COLUMN gov_data_source.password_cipher IS 'AES-GCM 加密后的连接密码密文，禁止保存明文';
COMMENT ON COLUMN gov_data_source.description IS '数据源描述';
COMMENT ON COLUMN gov_data_source.enabled IS '数据源是否启用';
COMMENT ON COLUMN gov_data_source.last_sync_at IS '最近一次元数据同步时间';
COMMENT ON COLUMN gov_data_source.last_sync_status IS '最近一次元数据同步状态：SUCCEEDED 或 FAILED';
COMMENT ON COLUMN gov_data_source.last_sync_message IS '最近一次元数据同步错误摘要';
COMMENT ON COLUMN gov_data_source.version IS '乐观锁版本号';
COMMENT ON COLUMN gov_data_source.created_by IS '创建者用户名';
COMMENT ON COLUMN gov_data_source.created_at IS '创建时间';
COMMENT ON COLUMN gov_data_source.updated_by IS '最近更新者用户名';
COMMENT ON COLUMN gov_data_source.updated_at IS '最近更新时间';

CREATE TABLE gov_metadata_sync_run (
    id BIGSERIAL PRIMARY KEY,
    source_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    requested_schemas TEXT,
    started_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMPTZ,
    table_count INTEGER NOT NULL DEFAULT 0,
    column_count INTEGER NOT NULL DEFAULT 0,
    error_message VARCHAR(2048),
    requested_by VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_gov_sync_source FOREIGN KEY (source_id) REFERENCES gov_data_source (id) ON DELETE CASCADE
);

COMMENT ON TABLE gov_metadata_sync_run IS '数据源元数据同步运行记录表';
COMMENT ON COLUMN gov_metadata_sync_run.id IS '同步运行主键';
COMMENT ON COLUMN gov_metadata_sync_run.source_id IS '数据源主键，关联 gov_data_source.id';
COMMENT ON COLUMN gov_metadata_sync_run.status IS '同步状态：RUNNING、SUCCEEDED 或 FAILED';
COMMENT ON COLUMN gov_metadata_sync_run.requested_schemas IS '本次同步请求的 schema 列表，JSON 文本；为空表示使用默认范围';
COMMENT ON COLUMN gov_metadata_sync_run.started_at IS '同步开始时间';
COMMENT ON COLUMN gov_metadata_sync_run.finished_at IS '同步结束时间';
COMMENT ON COLUMN gov_metadata_sync_run.table_count IS '本次同步的资产数量';
COMMENT ON COLUMN gov_metadata_sync_run.column_count IS '本次同步的列数量';
COMMENT ON COLUMN gov_metadata_sync_run.error_message IS '同步失败错误摘要，不写连接密码等敏感信息';
COMMENT ON COLUMN gov_metadata_sync_run.requested_by IS '触发同步的用户名或任务标识';
COMMENT ON COLUMN gov_metadata_sync_run.created_at IS '记录创建时间';

CREATE TABLE gov_asset (
    id UUID PRIMARY KEY,
    asset_type VARCHAR(32) NOT NULL,
    code VARCHAR(256) NOT NULL,
    name VARCHAR(256) NOT NULL,
    description VARCHAR(1024),
    source_id BIGINT,
    schema_name VARCHAR(128),
    physical_name VARCHAR(256),
    definition_sql TEXT,
    target_source_id BIGINT,
    target_table_name VARCHAR(256),
    source_comment VARCHAR(1024),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    last_seen_at TIMESTAMPTZ,
    version BIGINT NOT NULL DEFAULT 0,
    created_by VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_by VARCHAR(64),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_gov_asset_code UNIQUE (code),
    CONSTRAINT uk_gov_asset_physical UNIQUE (source_id, schema_name, physical_name),
    CONSTRAINT fk_gov_asset_source FOREIGN KEY (source_id) REFERENCES gov_data_source (id) ON DELETE RESTRICT,
    CONSTRAINT fk_gov_asset_target_source FOREIGN KEY (target_source_id) REFERENCES gov_data_source (id) ON DELETE RESTRICT
);

COMMENT ON TABLE gov_asset IS '治理资产表，统一保存物理表/视图、逻辑模型和宽表定义';
COMMENT ON COLUMN gov_asset.id IS '稳定资产 UUID，被目录、权限、血缘、质量等引用';
COMMENT ON COLUMN gov_asset.asset_type IS '资产类型：PHYSICAL_TABLE、PHYSICAL_VIEW、LOGICAL_MODEL、WIDE_TABLE';
COMMENT ON COLUMN gov_asset.code IS '资产编码，全局唯一；物理资产由同步生成，逻辑资产由用户定义';
COMMENT ON COLUMN gov_asset.name IS '资产显示名称';
COMMENT ON COLUMN gov_asset.description IS '资产描述';
COMMENT ON COLUMN gov_asset.source_id IS '物理资产所属数据源主键；逻辑模型和宽表为空';
COMMENT ON COLUMN gov_asset.schema_name IS '物理资产所属 schema；逻辑模型为空';
COMMENT ON COLUMN gov_asset.physical_name IS '物理表或视图名称；逻辑模型为空';
COMMENT ON COLUMN gov_asset.definition_sql IS '逻辑模型或宽表的定义 SQL；物理资产为空';
COMMENT ON COLUMN gov_asset.target_source_id IS '宽表未来物化的目标数据源主键；仅宽表使用';
COMMENT ON COLUMN gov_asset.target_table_name IS '宽表未来物化的目标表名；仅宽表使用';
COMMENT ON COLUMN gov_asset.source_comment IS '物理表/视图在源端的注释；同步覆盖，保留业务描述在 description';
COMMENT ON COLUMN gov_asset.enabled IS '资产是否启用';
COMMENT ON COLUMN gov_asset.active IS '物理资产是否仍存在于源端；源端删除后置为 FALSE，不物理删除';
COMMENT ON COLUMN gov_asset.last_seen_at IS '最近一次在源端看到该物理资产的时间';
COMMENT ON COLUMN gov_asset.version IS '乐观锁版本号';
COMMENT ON COLUMN gov_asset.created_by IS '创建者用户名';
COMMENT ON COLUMN gov_asset.created_at IS '创建时间';
COMMENT ON COLUMN gov_asset.updated_by IS '最近更新者用户名';
COMMENT ON COLUMN gov_asset.updated_at IS '最近更新时间';

CREATE INDEX idx_gov_asset_source ON gov_asset (source_id, schema_name);
CREATE INDEX idx_gov_asset_type ON gov_asset (asset_type);

CREATE TABLE gov_column (
    id UUID PRIMARY KEY,
    asset_id UUID NOT NULL,
    name VARCHAR(256) NOT NULL,
    physical_name VARCHAR(256),
    ordinal_position INTEGER NOT NULL DEFAULT 0,
    data_type VARCHAR(128),
    nullable BOOLEAN,
    default_value VARCHAR(1024),
    expression TEXT,
    source_comment VARCHAR(1024),
    description VARCHAR(1024),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    last_seen_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_gov_column_name UNIQUE (asset_id, name),
    CONSTRAINT fk_gov_column_asset FOREIGN KEY (asset_id) REFERENCES gov_asset (id) ON DELETE CASCADE
);

COMMENT ON TABLE gov_column IS '治理列/字段表，物理列与逻辑模型字段统一使用稳定 UUID';
COMMENT ON COLUMN gov_column.id IS '稳定列 UUID，被数据权限、分类分级、血缘、质量等引用';
COMMENT ON COLUMN gov_column.asset_id IS '所属资产 UUID，关联 gov_asset.id';
COMMENT ON COLUMN gov_column.name IS '列或字段的逻辑名称，同一资产内唯一';
COMMENT ON COLUMN gov_column.physical_name IS '物理列名；逻辑模型字段可为空';
COMMENT ON COLUMN gov_column.ordinal_position IS '列或字段的排序位置';
COMMENT ON COLUMN gov_column.data_type IS '归一化后的数据类型';
COMMENT ON COLUMN gov_column.nullable IS '是否允许为空';
COMMENT ON COLUMN gov_column.default_value IS '默认值文本';
COMMENT ON COLUMN gov_column.expression IS '逻辑模型或宽表字段的表达式；物理列为空';
COMMENT ON COLUMN gov_column.source_comment IS '物理列在源端的注释；同步覆盖，保留业务说明在 description';
COMMENT ON COLUMN gov_column.description IS '列或字段说明';
COMMENT ON COLUMN gov_column.active IS '列是否仍存在；源端删除后置为 FALSE，不物理删除';
COMMENT ON COLUMN gov_column.last_seen_at IS '最近一次在源端看到该列的时间';
COMMENT ON COLUMN gov_column.created_at IS '创建时间';
COMMENT ON COLUMN gov_column.updated_at IS '最近更新时间';

CREATE INDEX idx_gov_column_asset ON gov_column (asset_id);

CREATE TABLE gov_asset_index (
    id BIGSERIAL PRIMARY KEY,
    asset_id UUID NOT NULL,
    name VARCHAR(256) NOT NULL,
    primary_key BOOLEAN NOT NULL DEFAULT FALSE,
    unique_index BOOLEAN NOT NULL DEFAULT FALSE,
    column_names TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_gov_asset_index UNIQUE (asset_id, name),
    CONSTRAINT fk_gov_asset_index_asset FOREIGN KEY (asset_id) REFERENCES gov_asset (id) ON DELETE CASCADE
);

COMMENT ON TABLE gov_asset_index IS '物理资产主键与索引元数据表';
COMMENT ON COLUMN gov_asset_index.id IS '索引元数据主键';
COMMENT ON COLUMN gov_asset_index.asset_id IS '所属物理资产 UUID';
COMMENT ON COLUMN gov_asset_index.name IS '主键或索引名称；PRIMARY 表示主键';
COMMENT ON COLUMN gov_asset_index.primary_key IS '是否主键';
COMMENT ON COLUMN gov_asset_index.unique_index IS '是否唯一索引';
COMMENT ON COLUMN gov_asset_index.column_names IS '索引列名列表，JSON 数组文本';
COMMENT ON COLUMN gov_asset_index.created_at IS '创建时间';
COMMENT ON COLUMN gov_asset_index.updated_at IS '最近更新时间';

CREATE INDEX idx_gov_asset_index_asset ON gov_asset_index (asset_id);

CREATE TABLE gov_classification (
    id BIGSERIAL PRIMARY KEY,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    rank INTEGER NOT NULL DEFAULT 0,
    description VARCHAR(512),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_gov_classification_code UNIQUE (code)
);

COMMENT ON TABLE gov_classification IS '分类分级目录表';
COMMENT ON COLUMN gov_classification.id IS '分类分级主键';
COMMENT ON COLUMN gov_classification.code IS '分类分级编码，全局唯一';
COMMENT ON COLUMN gov_classification.name IS '分类分级显示名称';
COMMENT ON COLUMN gov_classification.kind IS '类型：CATEGORY 业务分类、LEVEL 敏感级别';
COMMENT ON COLUMN gov_classification.rank IS '排序或敏感级别权重，数值越大越敏感';
COMMENT ON COLUMN gov_classification.description IS '分类分级说明';
COMMENT ON COLUMN gov_classification.enabled IS '是否启用';
COMMENT ON COLUMN gov_classification.created_at IS '创建时间';
COMMENT ON COLUMN gov_classification.updated_at IS '最近更新时间';

CREATE TABLE gov_classification_assignment (
    id BIGSERIAL PRIMARY KEY,
    target_type VARCHAR(16) NOT NULL,
    target_id UUID NOT NULL,
    classification_id BIGINT NOT NULL,
    created_by VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_gov_classification_assignment UNIQUE (target_type, target_id, classification_id),
    CONSTRAINT fk_gov_classification_assignment_class FOREIGN KEY (classification_id)
        REFERENCES gov_classification (id) ON DELETE CASCADE
);

COMMENT ON TABLE gov_classification_assignment IS '资产/列与分类分级的关联表';
COMMENT ON COLUMN gov_classification_assignment.id IS '关联主键';
COMMENT ON COLUMN gov_classification_assignment.target_type IS '目标类型：ASSET 资产或 COLUMN 列';
COMMENT ON COLUMN gov_classification_assignment.target_id IS '目标 UUID；由 target_type 解释';
COMMENT ON COLUMN gov_classification_assignment.classification_id IS '分类分级主键';
COMMENT ON COLUMN gov_classification_assignment.created_by IS '操作者用户名';
COMMENT ON COLUMN gov_classification_assignment.created_at IS '关联创建时间';

CREATE INDEX idx_gov_classification_target ON gov_classification_assignment (target_type, target_id);

CREATE TABLE gov_lineage_edge (
    id BIGSERIAL PRIMARY KEY,
    source_type VARCHAR(16) NOT NULL,
    source_id UUID NOT NULL,
    target_type VARCHAR(16) NOT NULL,
    target_id UUID NOT NULL,
    origin VARCHAR(32) NOT NULL,
    description VARCHAR(512),
    created_by VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_gov_lineage_edge UNIQUE (source_type, source_id, target_type, target_id, origin)
);

COMMENT ON TABLE gov_lineage_edge IS '资产/列血缘边表';
COMMENT ON COLUMN gov_lineage_edge.id IS '血缘边主键';
COMMENT ON COLUMN gov_lineage_edge.source_type IS '上游类型：ASSET 资产或 COLUMN 列';
COMMENT ON COLUMN gov_lineage_edge.source_id IS '上游 UUID';
COMMENT ON COLUMN gov_lineage_edge.target_type IS '下游类型：ASSET 资产或 COLUMN 列';
COMMENT ON COLUMN gov_lineage_edge.target_id IS '下游 UUID';
COMMENT ON COLUMN gov_lineage_edge.origin IS '来源：MODEL_MAPPING、WIDE_TABLE、MANUAL';
COMMENT ON COLUMN gov_lineage_edge.description IS '血缘说明';
COMMENT ON COLUMN gov_lineage_edge.created_by IS '操作者用户名';
COMMENT ON COLUMN gov_lineage_edge.created_at IS '创建时间';

CREATE INDEX idx_gov_lineage_source ON gov_lineage_edge (source_type, source_id);
CREATE INDEX idx_gov_lineage_target ON gov_lineage_edge (target_type, target_id);

CREATE TABLE gov_quality_rule (
    id BIGSERIAL PRIMARY KEY,
    asset_id UUID NOT NULL,
    column_id UUID,
    name VARCHAR(256) NOT NULL,
    rule_type VARCHAR(32) NOT NULL,
    params TEXT,
    severity VARCHAR(16) NOT NULL DEFAULT 'ERROR',
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    description VARCHAR(1024),
    created_by VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_by VARCHAR(64),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_gov_quality_rule_asset FOREIGN KEY (asset_id) REFERENCES gov_asset (id) ON DELETE CASCADE,
    CONSTRAINT fk_gov_quality_rule_column FOREIGN KEY (column_id) REFERENCES gov_column (id) ON DELETE CASCADE
);

COMMENT ON TABLE gov_quality_rule IS '数据质量规则定义表；Phase 4 只保存规则，不执行检查';
COMMENT ON COLUMN gov_quality_rule.id IS '质量规则主键';
COMMENT ON COLUMN gov_quality_rule.asset_id IS '目标资产 UUID，关联 gov_asset.id';
COMMENT ON COLUMN gov_quality_rule.column_id IS '目标列 UUID；表级规则为空';
COMMENT ON COLUMN gov_quality_rule.name IS '质量规则显示名称';
COMMENT ON COLUMN gov_quality_rule.rule_type IS '规则类型：NOT_NULL、UNIQUE、REGEX、RANGE、ROW_COUNT';
COMMENT ON COLUMN gov_quality_rule.params IS '规则参数，JSON 对象文本';
COMMENT ON COLUMN gov_quality_rule.severity IS '严重级别：ERROR、WARN、INFO';
COMMENT ON COLUMN gov_quality_rule.enabled IS '规则是否启用';
COMMENT ON COLUMN gov_quality_rule.description IS '规则描述';
COMMENT ON COLUMN gov_quality_rule.created_by IS '创建者用户名';
COMMENT ON COLUMN gov_quality_rule.created_at IS '创建时间';
COMMENT ON COLUMN gov_quality_rule.updated_by IS '最近更新者用户名';
COMMENT ON COLUMN gov_quality_rule.updated_at IS '最近更新时间';

CREATE TABLE gov_quality_result (
    id BIGSERIAL PRIMARY KEY,
    rule_id BIGINT NOT NULL,
    run_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL,
    passed BOOLEAN NOT NULL,
    metrics TEXT,
    message VARCHAR(2048),
    checked_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_gov_quality_result_rule FOREIGN KEY (rule_id) REFERENCES gov_quality_rule (id) ON DELETE CASCADE
);

COMMENT ON TABLE gov_quality_result IS '数据质量规则检查结果表；Phase 5/7 执行检查后写入';
COMMENT ON COLUMN gov_quality_result.id IS '结果主键';
COMMENT ON COLUMN gov_quality_result.rule_id IS '质量规则主键';
COMMENT ON COLUMN gov_quality_result.run_id IS '质量检查运行 UUID';
COMMENT ON COLUMN gov_quality_result.status IS '检查状态：PASSED、FAILED、ERROR';
COMMENT ON COLUMN gov_quality_result.passed IS '规则是否通过';
COMMENT ON COLUMN gov_quality_result.metrics IS '检查指标，JSON 对象文本';
COMMENT ON COLUMN gov_quality_result.message IS '检查结果摘要';
COMMENT ON COLUMN gov_quality_result.checked_at IS '检查时间';
COMMENT ON COLUMN gov_quality_result.created_at IS '结果写入时间';

CREATE INDEX idx_gov_quality_rule_asset ON gov_quality_rule (asset_id, column_id);
CREATE INDEX idx_gov_quality_result_rule ON gov_quality_result (rule_id, checked_at DESC);

-- Seed default sensitivity levels.
INSERT INTO gov_classification (code, name, kind, rank, description, enabled) VALUES
    ('L1', '公开', 'LEVEL', 1, '可对外公开的数据', TRUE),
    ('L2', '内部', 'LEVEL', 2, '仅组织内部使用的数据', TRUE),
    ('L3', '敏感', 'LEVEL', 3, '涉及敏感业务或个人信息的受控数据', TRUE),
    ('L4', '机密', 'LEVEL', 4, '高机密、需严格授权访问的数据', TRUE);

-- Seed governance menus and permissions through a parent lookup, not fixed IDs.
INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
VALUES (NULL, 'menu:governance', '数据治理', 'MENU', '/governance', NULL, 30, TRUE);

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:governance:sources', '数据源', 'MENU', '/governance/sources', NULL, 10, TRUE
FROM sys_resource WHERE code = 'menu:governance';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:governance:catalog', '资产目录', 'MENU', '/governance/catalog', NULL, 20, TRUE
FROM sys_resource WHERE code = 'menu:governance';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:governance:models', '模型与宽表', 'MENU', '/governance/models', NULL, 30, TRUE
FROM sys_resource WHERE code = 'menu:governance';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:governance:lineage', '血缘', 'MENU', '/governance/lineage', NULL, 40, TRUE
FROM sys_resource WHERE code = 'menu:governance';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:governance:quality', '数据质量', 'MENU', '/governance/quality', NULL, 50, TRUE
FROM sys_resource WHERE code = 'menu:governance';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled) VALUES
    (NULL, 'governance:source:read', '查看数据源', 'API', NULL, 'GET', 200, TRUE),
    (NULL, 'governance:source:create', '创建数据源', 'API', NULL, 'POST', 201, TRUE),
    (NULL, 'governance:source:update', '更新数据源', 'API', NULL, 'PUT', 202, TRUE),
    (NULL, 'governance:source:delete', '删除数据源', 'API', NULL, 'DELETE', 203, TRUE),
    (NULL, 'governance:source:test', '测试数据源连接', 'API', NULL, 'POST', 204, TRUE),
    (NULL, 'governance:source:sync', '同步数据源元数据', 'API', NULL, 'POST', 205, TRUE),
    (NULL, 'governance:asset:read', '查看治理资产', 'API', NULL, 'GET', 210, TRUE),
    (NULL, 'governance:asset:update', '更新治理资产', 'API', NULL, 'PUT', 211, TRUE),
    (NULL, 'governance:classification:read', '查看分类分级', 'API', NULL, 'GET', 220, TRUE),
    (NULL, 'governance:classification:manage', '管理分类分级', 'API', NULL, 'PUT', 221, TRUE),
    (NULL, 'governance:model:read', '查看模型与宽表', 'API', NULL, 'GET', 230, TRUE),
    (NULL, 'governance:model:create', '创建模型与宽表', 'API', NULL, 'POST', 231, TRUE),
    (NULL, 'governance:model:update', '更新模型与宽表', 'API', NULL, 'PUT', 232, TRUE),
    (NULL, 'governance:model:delete', '删除模型与宽表', 'API', NULL, 'DELETE', 233, TRUE),
    (NULL, 'governance:lineage:read', '查看血缘', 'API', NULL, 'GET', 240, TRUE),
    (NULL, 'governance:lineage:manage', '管理血缘', 'API', NULL, 'POST', 241, TRUE),
    (NULL, 'governance:quality:read', '查看质量规则与结果', 'API', NULL, 'GET', 250, TRUE),
    (NULL, 'governance:quality:manage', '管理质量规则', 'API', NULL, 'POST', 251, TRUE);

SELECT setval(pg_get_serial_sequence('sys_resource', 'id'), (SELECT MAX(id) FROM sys_resource));
