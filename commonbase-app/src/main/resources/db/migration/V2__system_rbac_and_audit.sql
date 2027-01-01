-- Phase 2: database-backed identity, RBAC, and audit logging.
-- Global rule: every database, table, and column created here must have a comment.

DO $$
BEGIN
    EXECUTE format(
        'COMMENT ON DATABASE %I IS %L',
        current_database(),
        'commonbase 元数据库'
    );
END
$$;

CREATE TABLE sys_user (
    id BIGSERIAL PRIMARY KEY,
    username VARCHAR(64) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_sys_user_username UNIQUE (username)
);

COMMENT ON TABLE sys_user IS '系统用户表';
COMMENT ON COLUMN sys_user.id IS '用户主键';
COMMENT ON COLUMN sys_user.username IS '登录用户名，全局唯一';
COMMENT ON COLUMN sys_user.password_hash IS 'BCrypt 密码哈希，不保存明文密码';
COMMENT ON COLUMN sys_user.display_name IS '用户显示名称';
COMMENT ON COLUMN sys_user.enabled IS '是否启用；禁用后不能登录和访问受保护接口';
COMMENT ON COLUMN sys_user.created_at IS '创建时间';
COMMENT ON COLUMN sys_user.updated_at IS '最近更新时间';

CREATE TABLE sys_role (
    id BIGSERIAL PRIMARY KEY,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_sys_role_code UNIQUE (code)
);

COMMENT ON TABLE sys_role IS '系统角色表';
COMMENT ON COLUMN sys_role.id IS '角色主键';
COMMENT ON COLUMN sys_role.code IS '角色编码，全局唯一，例如 ADMIN';
COMMENT ON COLUMN sys_role.name IS '角色显示名称';
COMMENT ON COLUMN sys_role.enabled IS '角色是否启用';
COMMENT ON COLUMN sys_role.created_at IS '创建时间';
COMMENT ON COLUMN sys_role.updated_at IS '最近更新时间';

CREATE TABLE sys_user_role (
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_user_role PRIMARY KEY (user_id, role_id),
    CONSTRAINT fk_sys_user_role_user FOREIGN KEY (user_id) REFERENCES sys_user (id) ON DELETE CASCADE,
    CONSTRAINT fk_sys_user_role_role FOREIGN KEY (role_id) REFERENCES sys_role (id) ON DELETE CASCADE
);

COMMENT ON TABLE sys_user_role IS '用户与角色的多对多关联表';
COMMENT ON COLUMN sys_user_role.user_id IS '用户主键，关联 sys_user.id';
COMMENT ON COLUMN sys_user_role.role_id IS '角色主键，关联 sys_role.id';
COMMENT ON COLUMN sys_user_role.created_at IS '关联创建时间';

CREATE TABLE sys_resource (
    id BIGSERIAL PRIMARY KEY,
    parent_id BIGINT,
    code VARCHAR(128) NOT NULL,
    name VARCHAR(128) NOT NULL,
    type VARCHAR(16) NOT NULL,
    path VARCHAR(256),
    method VARCHAR(16),
    sort_order INTEGER NOT NULL DEFAULT 0,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_sys_resource_code UNIQUE (code),
    CONSTRAINT fk_sys_resource_parent FOREIGN KEY (parent_id) REFERENCES sys_resource (id) ON DELETE RESTRICT,
    CONSTRAINT ck_sys_resource_type CHECK (type IN ('MENU', 'BUTTON', 'API'))
);

COMMENT ON TABLE sys_resource IS '菜单、按钮和后台接口权限资源表';
COMMENT ON COLUMN sys_resource.id IS '资源主键';
COMMENT ON COLUMN sys_resource.parent_id IS '父资源主键，用于菜单/权限树';
COMMENT ON COLUMN sys_resource.code IS '权限编码，全局唯一，例如 system:user:read';
COMMENT ON COLUMN sys_resource.name IS '资源显示名称';
COMMENT ON COLUMN sys_resource.type IS '资源类型：MENU 菜单、BUTTON 按钮、API 后台能力';
COMMENT ON COLUMN sys_resource.path IS '前端路由路径，仅菜单资源使用';
COMMENT ON COLUMN sys_resource.method IS '预留的接口方法说明，例如 GET';
COMMENT ON COLUMN sys_resource.sort_order IS '同级排序值，越小越靠前';
COMMENT ON COLUMN sys_resource.enabled IS '资源是否启用';
COMMENT ON COLUMN sys_resource.created_at IS '创建时间';
COMMENT ON COLUMN sys_resource.updated_at IS '最近更新时间';

CREATE TABLE sys_role_resource (
    role_id BIGINT NOT NULL,
    resource_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_role_resource PRIMARY KEY (role_id, resource_id),
    CONSTRAINT fk_sys_role_resource_role FOREIGN KEY (role_id) REFERENCES sys_role (id) ON DELETE CASCADE,
    CONSTRAINT fk_sys_role_resource_resource FOREIGN KEY (resource_id) REFERENCES sys_resource (id) ON DELETE CASCADE
);

COMMENT ON TABLE sys_role_resource IS '角色与权限资源的多对多关联表';
COMMENT ON COLUMN sys_role_resource.role_id IS '角色主键，关联 sys_role.id';
COMMENT ON COLUMN sys_role_resource.resource_id IS '资源主键，关联 sys_resource.id';
COMMENT ON COLUMN sys_role_resource.created_at IS '关联创建时间';

CREATE TABLE audit_log (
    id BIGSERIAL PRIMARY KEY,
    actor VARCHAR(128),
    action VARCHAR(64) NOT NULL,
    resource_type VARCHAR(64),
    resource_id VARCHAR(256),
    result VARCHAR(16) NOT NULL,
    request_id VARCHAR(64),
    ip VARCHAR(64),
    detail VARCHAR(1024),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE audit_log IS '轻量审计日志表，记录登录和系统管理操作';
COMMENT ON COLUMN audit_log.id IS '审计日志主键';
COMMENT ON COLUMN audit_log.actor IS '操作主体，登录名或 anonymous/unknown-user';
COMMENT ON COLUMN audit_log.action IS '操作动作，例如 LOGIN、USER_CREATE';
COMMENT ON COLUMN audit_log.resource_type IS '被操作资源类型';
COMMENT ON COLUMN audit_log.resource_id IS '被操作资源标识';
COMMENT ON COLUMN audit_log.result IS '结果：success、failed 或 denied';
COMMENT ON COLUMN audit_log.request_id IS '请求关联标识，没有时为空';
COMMENT ON COLUMN audit_log.ip IS '操作来源 IP';
COMMENT ON COLUMN audit_log.detail IS '审计详情，禁止写入密码和 token';
COMMENT ON COLUMN audit_log.created_at IS '记录时间';

CREATE INDEX idx_audit_log_created_at ON audit_log (created_at DESC);
CREATE INDEX idx_audit_log_actor ON audit_log (actor);
CREATE INDEX idx_audit_log_action ON audit_log (action);

-- Seed the built-in administrator role and the Phase 1/2 menu/resource catalog.
INSERT INTO sys_role (id, code, name, enabled) VALUES (1, 'ADMIN', '系统管理员', TRUE);

INSERT INTO sys_resource (id, parent_id, code, name, type, path, method, sort_order, enabled) VALUES
    (1, NULL, 'menu:dashboard', '工作台', 'MENU', '/dashboard', NULL, 10, TRUE),
    (2, NULL, 'menu:system', '系统管理', 'MENU', '/system', NULL, 90, TRUE),
    (3, 2, 'menu:system:users', '用户管理', 'MENU', '/system/users', NULL, 10, TRUE),
    (4, 2, 'menu:system:roles', '角色管理', 'MENU', '/system/roles', NULL, 20, TRUE),
    (5, 2, 'menu:system:resources', '菜单与权限', 'MENU', '/system/resources', NULL, 30, TRUE),
    (6, 2, 'menu:system:audit', '审计日志', 'MENU', '/system/audit', NULL, 40, TRUE),
    (7, 2, 'menu:system:org-trees', '组织架构（预留）', 'MENU', '/system/org-trees', NULL, 50, TRUE),
    (8, NULL, 'system:user:read', '查看用户', 'API', NULL, 'GET', 110, TRUE),
    (9, NULL, 'system:user:create', '创建用户', 'API', NULL, 'POST', 111, TRUE),
    (10, NULL, 'system:user:update', '更新用户', 'API', NULL, 'PUT', 112, TRUE),
    (11, NULL, 'system:user:assign-role', '分配用户角色', 'API', NULL, 'PUT', 113, TRUE),
    (12, NULL, 'system:user:reset-password', '重置用户密码', 'API', NULL, 'POST', 114, TRUE),
    (13, NULL, 'system:role:read', '查看角色', 'API', NULL, 'GET', 120, TRUE),
    (14, NULL, 'system:role:create', '创建角色', 'API', NULL, 'POST', 121, TRUE),
    (15, NULL, 'system:role:update', '更新角色', 'API', NULL, 'PUT', 122, TRUE),
    (16, NULL, 'system:role:assign-resource', '分配角色权限', 'API', NULL, 'PUT', 123, TRUE),
    (17, NULL, 'system:resource:read', '查看菜单权限', 'API', NULL, 'GET', 130, TRUE),
    (18, NULL, 'system:resource:create', '创建菜单权限', 'API', NULL, 'POST', 131, TRUE),
    (19, NULL, 'system:resource:update', '更新菜单权限', 'API', NULL, 'PUT', 132, TRUE),
    (20, NULL, 'system:resource:delete', '删除菜单权限', 'API', NULL, 'DELETE', 133, TRUE),
    (21, NULL, 'system:audit:read', '查看审计日志', 'API', NULL, 'GET', 140, TRUE),
    (22, NULL, 'system:policy:read', '查看数据权限策略', 'API', NULL, 'GET', 150, TRUE),
    (23, NULL, 'system:policy:create', '创建数据权限策略', 'API', NULL, 'POST', 151, TRUE),
    (24, NULL, 'system:policy:update', '更新数据权限策略', 'API', NULL, 'PUT', 152, TRUE),
    (25, NULL, 'system:policy:delete', '删除数据权限策略', 'API', NULL, 'DELETE', 153, TRUE),
    (26, NULL, 'system:org:read', '查看组织架构扩展', 'API', NULL, 'GET', 160, TRUE);

SELECT setval(pg_get_serial_sequence('sys_role', 'id'), (SELECT MAX(id) FROM sys_role));
SELECT setval(pg_get_serial_sequence('sys_resource', 'id'), (SELECT MAX(id) FROM sys_resource));
