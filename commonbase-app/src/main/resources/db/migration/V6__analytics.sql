-- Phase 6: self-service datasets, query templates, cubes, dashboards.
-- All datasets in 6A are based on executable physical tables/views; logical
-- models and wide tables remain governance definitions until their execution
-- binding/materialization exists.

CREATE TABLE ana_dataset (
    id UUID PRIMARY KEY,
    code VARCHAR(128) NOT NULL,
    name VARCHAR(256) NOT NULL,
    description VARCHAR(1024),
    asset_id UUID NOT NULL,
    source_id BIGINT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_ana_dataset_code UNIQUE (code),
    CONSTRAINT fk_ana_dataset_asset FOREIGN KEY (asset_id) REFERENCES gov_asset (id) ON DELETE RESTRICT,
    CONSTRAINT fk_ana_dataset_source FOREIGN KEY (source_id) REFERENCES gov_data_source (id) ON DELETE RESTRICT
);

COMMENT ON TABLE ana_dataset IS '自助探索数据集定义表；Phase 6 以单个物理表/视图为基座';
COMMENT ON COLUMN ana_dataset.id IS '数据集稳定 UUID，被查询、模板、Cube 引用';
COMMENT ON COLUMN ana_dataset.code IS '数据集编码，全局唯一';
COMMENT ON COLUMN ana_dataset.name IS '数据集显示名称';
COMMENT ON COLUMN ana_dataset.description IS '数据集描述';
COMMENT ON COLUMN ana_dataset.asset_id IS '基座治理资产 UUID，必须为可执行物理表或视图';
COMMENT ON COLUMN ana_dataset.source_id IS '基座资产所属数据源主键';
COMMENT ON COLUMN ana_dataset.enabled IS '是否启用；禁用后不可查询和导出';
COMMENT ON COLUMN ana_dataset.created_by IS '创建人';
COMMENT ON COLUMN ana_dataset.updated_by IS '最近修改人';
COMMENT ON COLUMN ana_dataset.created_at IS '创建时间';
COMMENT ON COLUMN ana_dataset.updated_at IS '最近更新时间';

CREATE INDEX idx_ana_dataset_asset ON ana_dataset (asset_id);
CREATE INDEX idx_ana_dataset_source ON ana_dataset (source_id);

CREATE TABLE ana_dataset_field (
    id UUID PRIMARY KEY,
    dataset_id UUID NOT NULL,
    source_column_id UUID NOT NULL,
    name VARCHAR(256) NOT NULL,
    data_type VARCHAR(128),
    description VARCHAR(1024),
    ordinal_position INTEGER NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_ana_dataset_field_name UNIQUE (dataset_id, name),
    CONSTRAINT fk_ana_dataset_field_dataset FOREIGN KEY (dataset_id) REFERENCES ana_dataset (id) ON DELETE CASCADE,
    CONSTRAINT fk_ana_dataset_field_column FOREIGN KEY (source_column_id) REFERENCES gov_column (id) ON DELETE RESTRICT
);

COMMENT ON TABLE ana_dataset_field IS '数据集中可查询的字段定义表，字段 ID 稳定并映射到治理列';
COMMENT ON COLUMN ana_dataset_field.id IS '字段稳定 UUID';
COMMENT ON COLUMN ana_dataset_field.dataset_id IS '所属数据集 UUID';
COMMENT ON COLUMN ana_dataset_field.source_column_id IS '来源治理列 UUID，必须是基座资产的列';
COMMENT ON COLUMN ana_dataset_field.name IS '字段输出名和数据集内唯一名称';
COMMENT ON COLUMN ana_dataset_field.data_type IS '字段数据类型说明';
COMMENT ON COLUMN ana_dataset_field.description IS '字段说明';
COMMENT ON COLUMN ana_dataset_field.ordinal_position IS '字段排序位置';
COMMENT ON COLUMN ana_dataset_field.created_at IS '创建时间';
COMMENT ON COLUMN ana_dataset_field.updated_at IS '最近更新时间';

CREATE INDEX idx_ana_dataset_field_dataset ON ana_dataset_field (dataset_id, ordinal_position);
CREATE INDEX idx_ana_dataset_field_source_column ON ana_dataset_field (source_column_id);

CREATE TABLE ana_query_template (
    id UUID PRIMARY KEY,
    dataset_id UUID NOT NULL,
    name VARCHAR(256) NOT NULL,
    description VARCHAR(1024),
    definition TEXT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_ana_query_template_name UNIQUE (dataset_id, name),
    CONSTRAINT fk_ana_query_template_dataset FOREIGN KEY (dataset_id) REFERENCES ana_dataset (id) ON DELETE CASCADE
);

COMMENT ON TABLE ana_query_template IS '自助探索查询模板表，保存字段、筛选和排序方案';
COMMENT ON COLUMN ana_query_template.id IS '模板稳定 UUID';
COMMENT ON COLUMN ana_query_template.dataset_id IS '所属数据集 UUID';
COMMENT ON COLUMN ana_query_template.name IS '模板名称，同一数据集内唯一';
COMMENT ON COLUMN ana_query_template.description IS '模板说明';
COMMENT ON COLUMN ana_query_template.definition IS '查询方案 JSON 对象文本：fields、filters、sort';
COMMENT ON COLUMN ana_query_template.created_by IS '创建人';
COMMENT ON COLUMN ana_query_template.updated_by IS '最近修改人';
COMMENT ON COLUMN ana_query_template.created_at IS '创建时间';
COMMENT ON COLUMN ana_query_template.updated_at IS '最近更新时间';

CREATE INDEX idx_ana_query_template_dataset ON ana_query_template (dataset_id, name);

CREATE TABLE ana_cube (
    id UUID PRIMARY KEY,
    code VARCHAR(128) NOT NULL,
    name VARCHAR(256) NOT NULL,
    description VARCHAR(1024),
    dataset_id UUID NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_ana_cube_code UNIQUE (code),
    CONSTRAINT fk_ana_cube_dataset FOREIGN KEY (dataset_id) REFERENCES ana_dataset (id) ON DELETE RESTRICT
);

COMMENT ON TABLE ana_cube IS '多维分析 Cube 定义表，绑定一个数据集';
COMMENT ON COLUMN ana_cube.id IS 'Cube 稳定 UUID';
COMMENT ON COLUMN ana_cube.code IS 'Cube 编码，全局唯一';
COMMENT ON COLUMN ana_cube.name IS 'Cube 显示名称';
COMMENT ON COLUMN ana_cube.description IS 'Cube 描述';
COMMENT ON COLUMN ana_cube.dataset_id IS '基座数据集 UUID';
COMMENT ON COLUMN ana_cube.enabled IS '是否启用';
COMMENT ON COLUMN ana_cube.created_by IS '创建人';
COMMENT ON COLUMN ana_cube.updated_by IS '最近修改人';
COMMENT ON COLUMN ana_cube.created_at IS '创建时间';
COMMENT ON COLUMN ana_cube.updated_at IS '最近更新时间';

CREATE INDEX idx_ana_cube_dataset ON ana_cube (dataset_id);

CREATE TABLE ana_cube_dimension (
    id UUID PRIMARY KEY,
    cube_id UUID NOT NULL,
    field_id UUID NOT NULL,
    name VARCHAR(256) NOT NULL,
    description VARCHAR(1024),
    ordinal_position INTEGER NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_ana_cube_dimension_name UNIQUE (cube_id, name),
    CONSTRAINT fk_ana_cube_dimension_cube FOREIGN KEY (cube_id) REFERENCES ana_cube (id) ON DELETE CASCADE,
    CONSTRAINT fk_ana_cube_dimension_field FOREIGN KEY (field_id) REFERENCES ana_dataset_field (id) ON DELETE RESTRICT
);

COMMENT ON TABLE ana_cube_dimension IS 'Cube 维度定义表';
COMMENT ON COLUMN ana_cube_dimension.id IS '维度稳定 UUID';
COMMENT ON COLUMN ana_cube_dimension.cube_id IS '所属 Cube UUID';
COMMENT ON COLUMN ana_cube_dimension.field_id IS '来源数据集字段 UUID';
COMMENT ON COLUMN ana_cube_dimension.name IS '维度输出名，同一 Cube 内唯一';
COMMENT ON COLUMN ana_cube_dimension.description IS '维度说明';
COMMENT ON COLUMN ana_cube_dimension.ordinal_position IS '维度排序位置';
COMMENT ON COLUMN ana_cube_dimension.created_at IS '创建时间';
COMMENT ON COLUMN ana_cube_dimension.updated_at IS '最近更新时间';

CREATE INDEX idx_ana_cube_dimension_cube ON ana_cube_dimension (cube_id, ordinal_position);
CREATE INDEX idx_ana_cube_dimension_field ON ana_cube_dimension (field_id);

CREATE TABLE ana_cube_measure (
    id UUID PRIMARY KEY,
    cube_id UUID NOT NULL,
    field_id UUID NOT NULL,
    name VARCHAR(256) NOT NULL,
    aggregation VARCHAR(16) NOT NULL,
    description VARCHAR(1024),
    ordinal_position INTEGER NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_ana_cube_measure_name UNIQUE (cube_id, name),
    CONSTRAINT fk_ana_cube_measure_cube FOREIGN KEY (cube_id) REFERENCES ana_cube (id) ON DELETE CASCADE,
    CONSTRAINT fk_ana_cube_measure_field FOREIGN KEY (field_id) REFERENCES ana_dataset_field (id) ON DELETE RESTRICT
);

COMMENT ON TABLE ana_cube_measure IS 'Cube 指标定义表';
COMMENT ON COLUMN ana_cube_measure.id IS '指标稳定 UUID';
COMMENT ON COLUMN ana_cube_measure.cube_id IS '所属 Cube UUID';
COMMENT ON COLUMN ana_cube_measure.field_id IS '来源数据集字段 UUID';
COMMENT ON COLUMN ana_cube_measure.name IS '指标输出名，同一 Cube 内唯一';
COMMENT ON COLUMN ana_cube_measure.aggregation IS '聚合方式：SUM、COUNT、AVG、MIN、MAX';
COMMENT ON COLUMN ana_cube_measure.description IS '指标说明';
COMMENT ON COLUMN ana_cube_measure.ordinal_position IS '指标排序位置';
COMMENT ON COLUMN ana_cube_measure.created_at IS '创建时间';
COMMENT ON COLUMN ana_cube_measure.updated_at IS '最近更新时间';

CREATE INDEX idx_ana_cube_measure_cube ON ana_cube_measure (cube_id, ordinal_position);
CREATE INDEX idx_ana_cube_measure_field ON ana_cube_measure (field_id);

CREATE TABLE ana_dashboard (
    id UUID PRIMARY KEY,
    code VARCHAR(128) NOT NULL,
    name VARCHAR(256) NOT NULL,
    description VARCHAR(1024),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_ana_dashboard_code UNIQUE (code)
);

COMMENT ON TABLE ana_dashboard IS '分析仪表盘定义表';
COMMENT ON COLUMN ana_dashboard.id IS '仪表盘稳定 UUID';
COMMENT ON COLUMN ana_dashboard.code IS '仪表盘编码，全局唯一';
COMMENT ON COLUMN ana_dashboard.name IS '仪表盘显示名称';
COMMENT ON COLUMN ana_dashboard.description IS '仪表盘描述';
COMMENT ON COLUMN ana_dashboard.enabled IS '是否启用';
COMMENT ON COLUMN ana_dashboard.created_by IS '创建人';
COMMENT ON COLUMN ana_dashboard.updated_by IS '最近修改人';
COMMENT ON COLUMN ana_dashboard.created_at IS '创建时间';
COMMENT ON COLUMN ana_dashboard.updated_at IS '最近更新时间';

CREATE TABLE ana_widget (
    id UUID PRIMARY KEY,
    dashboard_id UUID NOT NULL,
    title VARCHAR(256) NOT NULL,
    chart_type VARCHAR(16) NOT NULL,
    cube_id UUID NOT NULL,
    dimension_ids TEXT NOT NULL,
    measure_ids TEXT NOT NULL,
    position_x INTEGER NOT NULL DEFAULT 0,
    position_y INTEGER NOT NULL DEFAULT 0,
    width INTEGER NOT NULL DEFAULT 6,
    height INTEGER NOT NULL DEFAULT 4,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_ana_widget_dashboard FOREIGN KEY (dashboard_id) REFERENCES ana_dashboard (id) ON DELETE CASCADE,
    CONSTRAINT fk_ana_widget_cube FOREIGN KEY (cube_id) REFERENCES ana_cube (id) ON DELETE RESTRICT
);

COMMENT ON TABLE ana_widget IS '仪表盘组件表，保存图表类型、Cube 与维度/指标选择';
COMMENT ON COLUMN ana_widget.id IS '组件稳定 UUID';
COMMENT ON COLUMN ana_widget.dashboard_id IS '所属仪表盘 UUID';
COMMENT ON COLUMN ana_widget.title IS '组件标题';
COMMENT ON COLUMN ana_widget.chart_type IS '图表类型：TABLE、LINE、BAR';
COMMENT ON COLUMN ana_widget.cube_id IS '所用 Cube UUID';
COMMENT ON COLUMN ana_widget.dimension_ids IS '所选维度 UUID 列表，JSON 数组文本';
COMMENT ON COLUMN ana_widget.measure_ids IS '所选指标 UUID 列表，JSON 数组文本';
COMMENT ON COLUMN ana_widget.position_x IS '网格列位置，从 0 开始';
COMMENT ON COLUMN ana_widget.position_y IS '网格行位置，从 0 开始';
COMMENT ON COLUMN ana_widget.width IS '网格宽度，默认 6';
COMMENT ON COLUMN ana_widget.height IS '网格高度，默认 4';
COMMENT ON COLUMN ana_widget.created_at IS '创建时间';
COMMENT ON COLUMN ana_widget.updated_at IS '最近更新时间';

CREATE INDEX idx_ana_widget_dashboard ON ana_widget (dashboard_id, position_y, position_x);
CREATE INDEX idx_ana_widget_cube ON ana_widget (cube_id);

-- Seed analytics menus and permissions through parent lookups, not fixed IDs.
INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
VALUES (NULL, 'menu:analytics', '探索分析', 'MENU', '/analytics', NULL, 40, TRUE);

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:analytics:datasets', '数据集', 'MENU', '/analytics/datasets', NULL, 10, TRUE
FROM sys_resource WHERE code = 'menu:analytics';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:analytics:explore', '自助探索', 'MENU', '/analytics/explore', NULL, 20, TRUE
FROM sys_resource WHERE code = 'menu:analytics';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:analytics:cubes', '多维模型', 'MENU', '/analytics/cubes', NULL, 30, TRUE
FROM sys_resource WHERE code = 'menu:analytics';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:analytics:dashboards', '仪表盘', 'MENU', '/analytics/dashboards', NULL, 40, TRUE
FROM sys_resource WHERE code = 'menu:analytics';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled) VALUES
    (NULL, 'analytics:dataset:read', '查看数据集', 'API', NULL, 'GET', 300, TRUE),
    (NULL, 'analytics:dataset:create', '创建数据集', 'API', NULL, 'POST', 301, TRUE),
    (NULL, 'analytics:dataset:update', '更新数据集', 'API', NULL, 'PUT', 302, TRUE),
    (NULL, 'analytics:dataset:delete', '删除数据集', 'API', NULL, 'DELETE', 303, TRUE),
    (NULL, 'analytics:dataset:query', '查询数据集', 'API', NULL, 'POST', 304, TRUE),
    (NULL, 'analytics:dataset:export', '导出数据集', 'API', NULL, 'POST', 305, TRUE),
    (NULL, 'analytics:template:read', '查看查询模板', 'API', NULL, 'GET', 310, TRUE),
    (NULL, 'analytics:template:manage', '管理查询模板', 'API', NULL, 'POST', 311, TRUE),
    (NULL, 'analytics:cube:read', '查看多维模型', 'API', NULL, 'GET', 320, TRUE),
    (NULL, 'analytics:cube:create', '创建多维模型', 'API', NULL, 'POST', 321, TRUE),
    (NULL, 'analytics:cube:update', '更新多维模型', 'API', NULL, 'PUT', 322, TRUE),
    (NULL, 'analytics:cube:delete', '删除多维模型', 'API', NULL, 'DELETE', 323, TRUE),
    (NULL, 'analytics:cube:query', '查询多维模型', 'API', NULL, 'POST', 324, TRUE),
    (NULL, 'analytics:dashboard:read', '查看仪表盘', 'API', NULL, 'GET', 330, TRUE),
    (NULL, 'analytics:dashboard:create', '创建仪表盘', 'API', NULL, 'POST', 331, TRUE),
    (NULL, 'analytics:dashboard:update', '更新仪表盘', 'API', NULL, 'PUT', 332, TRUE),
    (NULL, 'analytics:dashboard:delete', '删除仪表盘', 'API', NULL, 'DELETE', 333, TRUE);

SELECT setval(pg_get_serial_sequence('sys_resource', 'id'), (SELECT MAX(id) FROM sys_resource));
