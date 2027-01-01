-- Phase 8: data product marketplace (catalog, applications, approvals, grants).
-- Delivery is synchronous API/CSV; no pricing, trading, workflow engine or
-- async download center in v1.

CREATE TABLE mkt_product (
    id UUID PRIMARY KEY,
    code VARCHAR(128) NOT NULL,
    name VARCHAR(256) NOT NULL,
    description VARCHAR(1024),
    category VARCHAR(128),
    tags VARCHAR(512),
    dataset_id UUID NOT NULL,
    field_ids TEXT NOT NULL,
    delivery_mode VARCHAR(16) NOT NULL,
    status VARCHAR(24) NOT NULL,
    pending_version_id UUID,
    published_version_id UUID,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_mkt_product_code UNIQUE (code),
    CONSTRAINT fk_mkt_product_dataset FOREIGN KEY (dataset_id) REFERENCES ana_dataset (id) ON DELETE RESTRICT
);

COMMENT ON TABLE mkt_product IS '数据产品定义表：草稿、待审核、已上架、已下架';
COMMENT ON COLUMN mkt_product.id IS '产品稳定 UUID';
COMMENT ON COLUMN mkt_product.code IS '产品编码，全局唯一且创建后不可变';
COMMENT ON COLUMN mkt_product.name IS '产品显示名称';
COMMENT ON COLUMN mkt_product.description IS '产品描述';
COMMENT ON COLUMN mkt_product.category IS '产品分类';
COMMENT ON COLUMN mkt_product.tags IS '产品标签文本，逗号分隔或展示用';
COMMENT ON COLUMN mkt_product.dataset_id IS '产品当前定义绑定的数据集 UUID';
COMMENT ON COLUMN mkt_product.field_ids IS '当前定义允许暴露的数据集字段 UUID 列表，JSON 数组文本';
COMMENT ON COLUMN mkt_product.delivery_mode IS '交付方式：API、FILE';
COMMENT ON COLUMN mkt_product.status IS '产品状态：DRAFT、PENDING_REVIEW、PUBLISHED、OFFLINE';
COMMENT ON COLUMN mkt_product.pending_version_id IS '待审核版本 UUID；无待审核版本为空';
COMMENT ON COLUMN mkt_product.published_version_id IS '当前已上架版本 UUID；未上架为空';
COMMENT ON COLUMN mkt_product.created_by IS '创建人';
COMMENT ON COLUMN mkt_product.updated_by IS '最近修改人';
COMMENT ON COLUMN mkt_product.created_at IS '创建时间';
COMMENT ON COLUMN mkt_product.updated_at IS '最近更新时间';

CREATE INDEX idx_mkt_product_dataset ON mkt_product (dataset_id);
CREATE INDEX idx_mkt_product_status ON mkt_product (status);
CREATE INDEX idx_mkt_product_category ON mkt_product (category);

CREATE TABLE mkt_product_version (
    id UUID PRIMARY KEY,
    product_id UUID NOT NULL,
    version_no INTEGER NOT NULL,
    dataset_id UUID NOT NULL,
    field_ids TEXT NOT NULL,
    delivery_mode VARCHAR(16) NOT NULL,
    status VARCHAR(24) NOT NULL,
    submitted_by VARCHAR(64) NOT NULL,
    submitted_at TIMESTAMPTZ NOT NULL,
    reviewed_by VARCHAR(64),
    reviewed_at TIMESTAMPTZ,
    review_comment VARCHAR(1024),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_mkt_product_version_no UNIQUE (product_id, version_no),
    CONSTRAINT fk_mkt_product_version_product FOREIGN KEY (product_id) REFERENCES mkt_product (id) ON DELETE CASCADE,
    CONSTRAINT fk_mkt_product_version_dataset FOREIGN KEY (dataset_id) REFERENCES ana_dataset (id) ON DELETE RESTRICT
);

COMMENT ON TABLE mkt_product_version IS '数据产品不可变版本快照表；交付只读取已上架版本';
COMMENT ON COLUMN mkt_product_version.id IS '版本稳定 UUID';
COMMENT ON COLUMN mkt_product_version.product_id IS '所属产品 UUID';
COMMENT ON COLUMN mkt_product_version.version_no IS '产品版本号，从 1 递增';
COMMENT ON COLUMN mkt_product_version.dataset_id IS '版本绑定的数据集 UUID 快照';
COMMENT ON COLUMN mkt_product_version.field_ids IS '版本允许暴露的字段 UUID 列表快照，JSON 数组文本';
COMMENT ON COLUMN mkt_product_version.delivery_mode IS '版本交付方式快照：API、FILE';
COMMENT ON COLUMN mkt_product_version.status IS '版本状态：PENDING_REVIEW、PUBLISHED、REJECTED、SUPERSEDED';
COMMENT ON COLUMN mkt_product_version.submitted_by IS '提交审核人';
COMMENT ON COLUMN mkt_product_version.submitted_at IS '提交审核时间';
COMMENT ON COLUMN mkt_product_version.reviewed_by IS '审核人';
COMMENT ON COLUMN mkt_product_version.reviewed_at IS '审核时间';
COMMENT ON COLUMN mkt_product_version.review_comment IS '审核意见';
COMMENT ON COLUMN mkt_product_version.created_at IS '创建时间';

CREATE INDEX idx_mkt_product_version_product ON mkt_product_version (product_id, version_no DESC);
CREATE INDEX idx_mkt_product_version_status ON mkt_product_version (status);

CREATE TABLE mkt_product_application (
    id UUID PRIMARY KEY,
    product_id UUID NOT NULL,
    applicant VARCHAR(128) NOT NULL,
    purpose VARCHAR(1024) NOT NULL,
    requested_expires_at TIMESTAMPTZ,
    status VARCHAR(16) NOT NULL,
    reviewer VARCHAR(128),
    review_comment VARCHAR(1024),
    reviewed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_mkt_product_application_product FOREIGN KEY (product_id) REFERENCES mkt_product (id) ON DELETE RESTRICT
);

COMMENT ON TABLE mkt_product_application IS '数据产品使用申请与审批表';
COMMENT ON COLUMN mkt_product_application.id IS '申请稳定 UUID';
COMMENT ON COLUMN mkt_product_application.product_id IS '申请的数据产品 UUID';
COMMENT ON COLUMN mkt_product_application.applicant IS '申请人用户名';
COMMENT ON COLUMN mkt_product_application.purpose IS '申请用途说明';
COMMENT ON COLUMN mkt_product_application.requested_expires_at IS '申请人期望的授权到期时间；可空';
COMMENT ON COLUMN mkt_product_application.status IS '申请状态：PENDING、APPROVED、REJECTED、CANCELLED';
COMMENT ON COLUMN mkt_product_application.reviewer IS '审批人用户名';
COMMENT ON COLUMN mkt_product_application.review_comment IS '审批意见';
COMMENT ON COLUMN mkt_product_application.reviewed_at IS '审批时间';
COMMENT ON COLUMN mkt_product_application.created_at IS '申请创建时间';
COMMENT ON COLUMN mkt_product_application.updated_at IS '最近更新时间';

CREATE INDEX idx_mkt_application_product ON mkt_product_application (product_id, created_at DESC);
CREATE INDEX idx_mkt_application_applicant ON mkt_product_application (applicant, created_at DESC);
CREATE INDEX idx_mkt_application_status ON mkt_product_application (status, created_at DESC);

CREATE TABLE mkt_product_grant (
    id UUID PRIMARY KEY,
    product_id UUID NOT NULL,
    application_id UUID NOT NULL,
    subject_type VARCHAR(16) NOT NULL,
    subject_id VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL,
    starts_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    granted_by VARCHAR(128) NOT NULL,
    revoked_by VARCHAR(128),
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_mkt_grant_application UNIQUE (application_id),
    CONSTRAINT fk_mkt_grant_product FOREIGN KEY (product_id) REFERENCES mkt_product (id) ON DELETE RESTRICT,
    CONSTRAINT fk_mkt_grant_application FOREIGN KEY (application_id) REFERENCES mkt_product_application (id) ON DELETE RESTRICT
);

COMMENT ON TABLE mkt_product_grant IS '数据产品授权表；由审批通过创建，可撤销或到期失效';
COMMENT ON COLUMN mkt_product_grant.id IS '授权稳定 UUID';
COMMENT ON COLUMN mkt_product_grant.product_id IS '授权产品 UUID';
COMMENT ON COLUMN mkt_product_grant.application_id IS '来源申请 UUID，一个申请最多对应一个授权';
COMMENT ON COLUMN mkt_product_grant.subject_type IS '授权主体类型；v1 为 USER';
COMMENT ON COLUMN mkt_product_grant.subject_id IS '授权主体标识，v1 为用户名';
COMMENT ON COLUMN mkt_product_grant.status IS '授权状态：ACTIVE、REVOKED；到期由 expires_at 判定';
COMMENT ON COLUMN mkt_product_grant.starts_at IS '授权生效时间';
COMMENT ON COLUMN mkt_product_grant.expires_at IS '授权到期时间';
COMMENT ON COLUMN mkt_product_grant.granted_by IS '授权人用户名（审批通过人）';
COMMENT ON COLUMN mkt_product_grant.revoked_by IS '撤销人用户名';
COMMENT ON COLUMN mkt_product_grant.revoked_at IS '撤销时间';
COMMENT ON COLUMN mkt_product_grant.created_at IS '授权创建时间';
COMMENT ON COLUMN mkt_product_grant.updated_at IS '最近更新时间';

CREATE INDEX idx_mkt_grant_product_subject ON mkt_product_grant (product_id, subject_type, subject_id, status);
CREATE INDEX idx_mkt_grant_subject ON mkt_product_grant (subject_id, status);
CREATE INDEX idx_mkt_grant_expires ON mkt_product_grant (expires_at);

-- Seed marketplace menus and permissions through parent lookups.
INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
VALUES (NULL, 'menu:market', '数据产品', 'MENU', '/market', NULL, 50, TRUE);

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:market:catalog', '产品目录', 'MENU', '/market/catalog', NULL, 10, TRUE
FROM sys_resource WHERE code = 'menu:market';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:market:products', '产品管理', 'MENU', '/market/products', NULL, 20, TRUE
FROM sys_resource WHERE code = 'menu:market';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:market:applications', '申请审批', 'MENU', '/market/applications', NULL, 30, TRUE
FROM sys_resource WHERE code = 'menu:market';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT id, 'menu:market:grants', '授权管理', 'MENU', '/market/grants', NULL, 40, TRUE
FROM sys_resource WHERE code = 'menu:market';

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled) VALUES
    (NULL, 'market:product:read', '查看数据产品目录', 'API', NULL, 'GET', 400, TRUE),
    (NULL, 'market:product:create', '创建数据产品', 'API', NULL, 'POST', 401, TRUE),
    (NULL, 'market:product:update', '更新数据产品', 'API', NULL, 'PUT', 402, TRUE),
    (NULL, 'market:product:submit', '提交产品审核', 'API', NULL, 'POST', 403, TRUE),
    (NULL, 'market:product:review', '审核数据产品', 'API', NULL, 'POST', 404, TRUE),
    (NULL, 'market:product:offline', '下架数据产品', 'API', NULL, 'POST', 405, TRUE),
    (NULL, 'market:request:read', '查看自己的产品申请', 'API', NULL, 'GET', 410, TRUE),
    (NULL, 'market:request:create', '提交数据产品申请', 'API', NULL, 'POST', 411, TRUE),
    (NULL, 'market:request:approve', '批准数据产品申请', 'API', NULL, 'POST', 412, TRUE),
    (NULL, 'market:request:reject', '拒绝数据产品申请', 'API', NULL, 'POST', 413, TRUE),
    (NULL, 'market:request:cancel', '取消自己的产品申请', 'API', NULL, 'POST', 414, TRUE),
    (NULL, 'market:grant:read', '查看数据产品授权', 'API', NULL, 'GET', 420, TRUE),
    (NULL, 'market:grant:revoke', '撤销数据产品授权', 'API', NULL, 'POST', 421, TRUE),
    (NULL, 'market:delivery:query', '通过产品查询数据', 'API', NULL, 'POST', 430, TRUE),
    (NULL, 'market:delivery:export', '通过产品导出文件', 'API', NULL, 'POST', 431, TRUE);

SELECT setval(pg_get_serial_sequence('sys_resource', 'id'), (SELECT MAX(id) FROM sys_resource));
