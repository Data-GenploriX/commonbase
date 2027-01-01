# Phase 2：系统与权限底座

> **v1 收尾/GA 验证状态（2027-01-01，v1.0.0 GA 已达成）**：本文补充的安全默认值门禁、显式 dev/test profile、`ROLE_` 资源码命名空间保留、V10–V15 相关迁移、M1/M2/M3/H9 安全加固与 M4 数据策略 UI 依据最终代码实现整理，已通过第一波 clean verify（557 tests）、Boot 4.1.4 升级后 clean verify（558 tests）与 **第二波 clean verify（684 tests，均 0 failures/errors/skipped）**；最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（6 skipped 为 opt-in 真实验收测试，单独运行全 PASS）；V1–V15 空库迁移成功；前端 175 tests、type-check、build、最终代码浏览器 E2E 12/12 通过。**V9→V10 存量库升级演练已验证**（Boot 3.5.16 与 Boot 4.1.4/Flyway 12 两轮；dev 库副本、未触碰源库）。**GA 收尾新增**：bootstrap roles 必含 ADMIN；401 `AUTHENTICATION_FAILED` 审计（4 种原因码、独立事务、请求级去重、不记录 token）；M4 策略严格枚举/格式/存在性校验与 `contentDigest` 版本（定向 policy/org 103 tests + 3 集成类 16 tests）；旧非法行可读可评估、UI 只读无删除、PUT 重写旧非法行 400、DELETE 允许。SCA 复扫与许可一致通过；发布由 tag `v1.0.0` 的 release workflow 执行。单节点生产镜像、`/actuator/info` 版本追溯与发布流程见 [deployment.md](../development/deployment.md)；Hive/Spark/Impala 外部驱动加载属 Phase 5 M15，见 [external-jdbc-drivers.md](../development/external-jdbc-drivers.md)（真实 Spark2.4.8/3.4.4、Hive4.0.1、Impala4.5.3 已验收；Spark3.5/4 等未测）。

## 目标

把 Phase 1 的开发期 bootstrap 用户和认证骨架替换为数据库用户、角色、菜单/资源、RBAC、轻量审计和列级数据权限策略模型。Phase 2 不接入真实数据查询强制，列级权限的真实查询执行在 Phase 6 第一条端到端闭环验收。

## 已冻结的口径

- v1 单组织单实例，**不建组织树/部门表，也不给用户表加 org/dept 字段**。
- 预留自定义组织树接口，支持未来维护两个及以上组织树；组织树和权限是多对多关系。
- 预留组织架构的编辑/导入入口，但 Phase 2 只做占位入口和 SPI，不做组织树 CRUD、不解析导入文件、不持久化组织树。
- JWT 无状态，但**每次请求校验数据库当前用户状态并加载当前角色/权限**；禁用用户、角色/菜单/权限调整下一次请求立即生效。
- 不做 refresh token、不做 Redis 会话/黑名单、不做 SSO、不做租户。
- 审计日志写 PostgreSQL，不接 MQ，不做全局自研 Logger；应用运行日志继续用 SLF4J/Logback。
- 数据权限先做策略模型 + 决策接口 + 测试；行级权限只保留接口，不实现查询改写。
- **全局数据库规则：建库、建表、建列必须有注释。** 见 `docs/development/database-standards.md`。

## 预置数据库迁移

迁移脚本只追加、不修改已应用的版本（V1–V9 由 root 预先写好，agent 不要随意修改；如字段不够用，先和 root 说明）；v1 硬化追加 V10–V15（完整清单与升级顺序见 [`database-standards.md`](../development/database-standards.md)）：

- `commonbase-app/src/main/resources/db/migration/V2__system_rbac_and_audit.sql`
  - `sys_user`、`sys_role`、`sys_user_role`、`sys_resource`、`sys_role_resource`、`audit_log`
  - 预置 `ADMIN` 角色和菜单/API 资源目录（资源 code 见下文）
- `commonbase-app/src/main/resources/db/migration/V3__data_permission_policy.sql`
  - `data_permission_policy`
- `commonbase-app/src/main/resources/db/migration/V10__security_hardening.sql`（v1 硬化追加）
  - 为 `sys_resource.code` 增加 CHECK 约束 `ck_sys_resource_code_reserved_role_prefix` 及注释：拒绝以 `ROLE_` 开头（不区分大小写、忽略前导空白）的资源权限编码；
  - 已有部署升级前须审核 `sys_resource` 中匹配 `^[[:space:]]*role_`（不区分大小写）的 code，先重命名/删除再应用 V10，否则迁移会失败；标准种子/测试数据使用冒号分隔编码，不含该前缀；
  - 空库迁移已随第一波 clean verify 验证；**已有 V1–V9 库升级演练已验证**：第一波 Boot 3.5.16（`commonbase_v1_upgrade`）与 Boot 4.1.4/Flyway 12.4.0（`commonbase_v1_boot4_v9`）两轮均使用 dev 库副本、未触碰源库；Flyway 1..10、健康 200、admin 登录/me 成功。当时 `/actuator/info` 为 `{}`（Boot4 阶段）；H2 已补版本追溯，本地镜像冒烟验证 `build.version`/`build.time`/`git.commit.id`/`git.branch`/`app.imageDigest`，详见 [deployment.md](../development/deployment.md)。
- `commonbase-app/src/main/resources/db/migration/V11__data_policy_menu.sql`（M4）
  - 在 `menu:system` 下插入 `menu:system:data-policies`（`/system/data-policies`，sortOrder 60）；不新增 API 权限、表或评估器；不显式指定 id、避免与既有 sequence 冲突。
- `commonbase-app/src/main/resources/db/migration/V13__system_optimistic_locking.sql`（M3）
  - `sys_user`、`sys_role`、`sys_resource` 增加 `version BIGINT NOT NULL DEFAULT 0` 与列注释；实体 `@Version`，并发修改冲突返回 409 `conflict`，不暴露 version；无需数据回填。

## 认证与 RBAC 语义

- 登录：`POST /api/v1/auth/login`，按 `sys_user.username` 查用户，BCrypt 校验 `password_hash`；用户 `enabled=false` 或密码错误统一返回 401 `invalid credentials`。
- 首次初始化：当 `sys_user` 为空时，用 `commonbase.security.bootstrap.username/password/display-name/roles` 创建第一个管理员；已有任意用户时不再覆盖。bootstrap 配置不再是日常认证来源。
- **安全默认值门禁（v1 硬化）**：`application.yml` 不携带公开默认 JWT secret 或 bootstrap 凭据；公开开发默认值只在显式 `dev`/`test` profile（`application-dev.yml`）下允许。默认 profile、`staging`/`uat`/`sandbox` 等非 dev/test profile，以及任何含 `prod` 的 profile（即使同时激活 dev/test）均拒绝公开开发默认值；生产/默认 profile 必须显式设置 `COMMONBASE_SECURITY_JWT_SECRET`（至少 32 UTF-8 字节）与 `COMMONBASE_SECURITY_BOOTSTRAP_USERNAME` / `COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD`，缺失或 JWT secret / bootstrap 密码仍为公开开发默认值时启动失败。门禁每次启动都执行，**与 `sys_user` 是否已有用户无关**：首次初始化完成后仍须保持 bootstrap 凭据与 JWT secret 配置。`compose.dev.yml` 为本地 `maven` 服务显式设置 `SPRING_PROFILES_ACTIVE=dev`（已有容器需重建 compose 服务后生效）。详见 [`docs/development/environments.md`](../development/environments.md)。
- 角色 `ADMIN`：视为拥有全部启用资源权限（代码特判，不依赖 `sys_role_resource` 中逐条分配）；其他角色按 `sys_role_resource` 和启用资源计算。
- `ADMIN` 角色不可停用；`RoleView.resourceIds` 对 `ADMIN` 返回全部启用资源 ID；对 `ADMIN` 调用 `PUT /api/v1/system/roles/{id}/resources` 返回 400（隐含全部启用资源，不支持显式分配）。
- 角色分配（`PUT /api/v1/system/users/{id}/roles`，权限 `system:user:assign-role`）与角色资源分配（`PUT /api/v1/system/roles/{id}/resources`，权限 `system:role:assign-resource`）除权限码外还要求操作者持有 `ADMIN` 角色（`ROLE_ADMIN`），否则 403。
- 非 ADMIN 不得在创建用户或分配角色时授予 `ADMIN` 角色，不得修改或停用持有 `ADMIN` 角色的用户、移除其 `ADMIN` 角色或重置其密码，也不得修改 `ADMIN` 角色；违反返回 403。
- 防锁死：任何用户不能停用自己（400）；`ADMIN` 不能移除自己的 `ADMIN` 角色（400）；任何操作不得使系统失去最后一个启用 ADMIN 用户，停用该用户或移除其 `ADMIN` 角色返回 400；停用 `ADMIN` 角色返回 400。
- 每次请求：JWT 校验成功后按 subject 查数据库，用户不存在或禁用直接 401；重新加载当前角色和资源权限作为 Spring Security authorities。
- 权限判断使用资源 `code`（如 `system:user:read`）；`@PreAuthorize("hasAuthority('...')")`。
- **`ROLE_` 前缀保留（v1 硬化）**：资源权限编码不得以 `ROLE_` 开头（不区分大小写、忽略前导空白）。`ROLE_` 为 Spring Security 角色 authority 命名空间保留（角色 authority 为 `ROLE_` + 角色 code，如 `ROLE_ADMIN`）；否则资源 code 可伪造 `ROLE_ADMIN`，绕过 `@PreAuthorize` 与 `AuditContext.admin()`。`ResourceService` 创建/改名此类 code 返回 400；`V10__security_hardening.sql` 的 CHECK 约束提供数据库兜底；JWT 认证转换层会忽略资源权限中带保留前缀的 authority 作为纵深防御。规则只限制前缀，`ROLE_` 出现在 code 其它位置（如 `custom:role_admin`）仍合法。
- **管理员并发与乐观锁（H9/M3，第二波）**：所有会改变 ADMIN 集合的用户写操作（创建/修改/启停/分配角色/重置密码），先以 `SELECT ... FOR UPDATE` 锁 `sys_role` 的 ADMIN 行（`findByCodeForUpdate`），再做读取/最后一名启用 ADMIN 计数与写入，避免并发请求绕过“至少一个启用 ADMIN”等不变式；资源树结构变更（创建/更新/删除）使用事务级 PostgreSQL advisory lock 串行化。`sys_user`/`sys_role`/`sys_resource` 的 `version` 乐观锁在并发修改时返回 409 `conflict`（通用消息，不暴露 version 字段）；`AuditContext.admin` 仍以数据库当前 `ROLE_ADMIN` authority 为准。
- **密码策略（M1，第二波）**：密码至少 12 字符、最多 72 UTF-8 字节、不得等于用户名（去空白/转小写比较）、不得命中内置小弱口令列表；不采用大小写/数字/符号复杂度组合规则；创建用户、重置密码与 bootstrap 使用同一 `PasswordPolicy`，错误消息不回显提交的口令。`bootstrap` 创建管理员同样校验并写 `BOOTSTRAP_ADMIN_CREATE` 审计。
- **bootstrap 角色（GA 收尾）**：`commonbase.security.bootstrap.roles` 必须包含 `ADMIN`；接受大小写与 `ROLE_` 前缀并规范化；缺少 `ADMIN` 时在创建任何用户/角色之前失败（`BootstrapAdminInitializerTest` 覆盖）。
- **登录限流（M1，第二波）**：内存固定窗口限流（无 Redis）：用户名+IP 桶默认 5 次/15 分钟，IP 桶默认 50 次/15 分钟，有界 Map（默认上限 10000）防随机用户名耗尽内存；窗口从首次失败开始，成功登录只清用户名+IP 桶（不清 IP 桶）；超限返回 429 + `Retry-After`，审计 `LOGIN` 结果为 `denied`、detail `rate_limited`，且不再执行 BCrypt；单实例重启计数清零；`COMMONBASE_SECURITY_LOGIN_*` 可调（`MAX_FAILURES_PER_USER_IP`、`MAX_FAILURES_PER_IP`、`WINDOW`、`MAX_ENTRIES`），对应维度设为 0 关闭。
- **可信代理与客户端 IP（M2，第二波）**：`ClientIpResolver` 统一解析审计/登录限流/控制器使用的客户端 IP。`COMMONBASE_SECURITY_CLIENT_IP_TRUSTED_PROXIES` 默认空→完全忽略 `X-Forwarded-For`；只有直连对端命中可信代理 IP/CIDR 时才从右向左跳过可信跳取客户端地址；任一跳 malformed 则整条 XFF 回退直连对端，不猜测；结果归一化并限长。`AuditContext` 与各控制器/异常处理统一使用该解析。
- **403 与 bootstrap 审计（M2，第二波）**：Spring Security 的 403（`RestAccessDeniedHandler`）与服务层 `ForbiddenException`（`ApiExceptionHandler`）都以独立事务（`AuditService.recordIndependent`，`REQUIRES_NEW`）记录 `ACCESS_DENIED`（actor/ip/requestId、`resourceType=http`、`detail=authorization_denied`）；审计失败只记错误日志，不把 403 变成 500。bootstrap 首次创建管理员记录 `BOOTSTRAP_ADMIN_CREATE`。**审计边界（GA 收尾已落地运行账号最小权限）**：生产 `compose.prod.yml` 的 `db-init`/`db-grants` 将迁移 owner 与运行账号 `commonbase_app` 分离，`audit_log` 对运行账号仅 `SELECT`/`INSERT`，`flyway_schema_history` 无权限（新装+存量升级冒烟 PASS，日志 `commonbase-v1-audit-roles.log`，见 [deployment.md](../development/deployment.md) 第 4 节）；这是运行账号最小权限，不是 WORM：owner/DBA/超级用户仍可改删、运行账号可 INSERT 任意审计行，v1 不做触发器/哈希链/WORM/独立审计库/SIEM；审计无自动保留/归档（DBA 手工处理），详见 [audit-logging.md](audit-logging.md)。
- **401 认证失败审计（GA 收尾，M2）**：未认证/无效 JWT 请求由 `RestAuthenticationEntryPoint` 以独立事务写 `AUTHENTICATION_FAILED`（`result=denied`、`resourceType=http`），`detail` 为稳定原因码 `missing_token`/`token_invalid`/`token_expired`/`user_unavailable`；请求级去重防止同一请求多行；不记录 token、Authorization、密码或 claims；审计失败只记日志、不改变 401。登录接口失败仍由 `AuthService` 记 `LOGIN`，不重复写 `AUTHENTICATION_FAILED`。**限制**：高并发未认证探测可放大 `audit_log` 写入；`token_expired` 依赖框架异常文案；`X-Request-Id` 由客户端提供（仅用于审计关联）。
- 未认证 401，已认证但无权限 403；错误体维持 `{ "error": "...", "message": "..." }`。
- `/me` 的菜单只返回当前用户有权限且启用的 `MENU` 资源树；ADMIN 返回全部启用的菜单。
- 菜单/资源按 code 独立授权；父菜单停用或未授权不级联隐藏子菜单。要整体停用一组菜单，需要同时停用/移除对应子节点。
- 重置密码不会吊销已签发的 JWT（Phase 2 不做黑名单）；但禁用用户、角色/资源/策略变更会在下一次请求生效。

## API 契约

基础路径 `/api/v1`。分页响应统一为：

```json
{ "items": [], "total": 0, "page": 1, "size": 20 }
```

创建成功返回 201；删除/重置密码成功返回 204；业务冲突返回 409；参数错误返回 400。

### Auth

- `POST /api/v1/auth/login`
  - 请求：`{ "username": "admin", "password": "admin-dev-password" }`（开发环境默认值示例；只在显式 `dev`/`test` profile 下可用，生产必须使用显式配置的账号）
  - 响应：`{ "token": "...", "tokenType": "Bearer", "expiresIn": 3600, "username": "admin" }`
- `GET /api/v1/auth/me`（需登录）
  - 响应：

```json
{
  "id": 1,
  "username": "admin",
  "displayName": "Development Administrator",
  "enabled": true,
  "roles": ["ADMIN"],
  "permissions": ["menu:dashboard", "system:user:read"],
  "menus": [
    {
      "id": 1,
      "parentId": null,
      "code": "menu:dashboard",
      "name": "工作台",
      "type": "MENU",
      "path": "/dashboard",
      "sortOrder": 10,
      "children": []
    }
  ]
}
```

### 用户

权限：`system:user:read`、`system:user:create`、`system:user:update`、`system:user:assign-role`、`system:user:reset-password`。

`UserView`：

```json
{
  "id": 1,
  "username": "admin",
  "displayName": "Development Administrator",
  "enabled": true,
  "roles": [{ "id": 1, "code": "ADMIN", "name": "系统管理员" }],
  "createdAt": "2026-12-30T10:00:00Z",
  "updatedAt": "2026-12-30T10:00:00Z"
}
```

- `GET /api/v1/system/users?page=1&size=20&keyword=`
  - 返回 `PageResult<UserView>`；`keyword` 匹配 username 或 displayName。
- `POST /api/v1/system/users`
  - 请求：`{ "username": "...", "password": "...", "displayName": "...", "enabled": true, "roleIds": [1] }`
  - 返回 201 `UserView`。
- `PUT /api/v1/system/users/{id}`
  - 请求：`{ "displayName": "...", "enabled": true }`
  - 返回 `UserView`；用户名不可改，密码走重置接口。
- `PUT /api/v1/system/users/{id}/roles`
  - 请求：`{ "roleIds": [1, 2] }`
  - 返回 `UserView`。
- `POST /api/v1/system/users/{id}/reset-password`
  - 请求：`{ "password": "..." }`
  - 返回 204。

说明：Phase 2 不做删除用户；通过 `enabled=false` 停用。角色/权限变更下一次请求立即生效。

### 角色

权限：`system:role:read`、`system:role:create`、`system:role:update`、`system:role:assign-resource`。

`RoleView`：

```json
{
  "id": 1,
  "code": "ADMIN",
  "name": "系统管理员",
  "enabled": true,
  "resourceIds": [1, 2, 3],
  "createdAt": "2026-12-30T10:00:00Z",
  "updatedAt": "2026-12-30T10:00:00Z"
}
```

- `GET /api/v1/system/roles` → `{ "items": [RoleView], "total": 1 }`
- `POST /api/v1/system/roles` 请求：`{ "code": "ANALYST", "name": "分析师", "enabled": true }` → 201 `RoleView`
- `PUT /api/v1/system/roles/{id}` 请求：`{ "name": "...", "enabled": true }` → `RoleView`
- `PUT /api/v1/system/roles/{id}/resources` 请求：`{ "resourceIds": [1, 2] }` → `RoleView`
- 不实现删除角色。
- `RoleView.resourceIds`：普通角色为已分配资源 ID；`ADMIN` 返回全部启用资源 ID（与其隐含全部启用资源一致）。
- `PUT /api/v1/system/roles/{id}` 停用 `ADMIN` 返回 400，非 ADMIN 修改 `ADMIN` 返回 403；`PUT /api/v1/system/roles/{id}/resources` 对 `ADMIN` 返回 400，非 ADMIN 调用返回 403。

### 菜单与权限资源

权限：`system:resource:read`、`system:resource:create`、`system:resource:update`、`system:resource:delete`。

`ResourceView`：

```json
{
  "id": 1,
  "parentId": null,
  "code": "menu:system",
  "name": "系统管理",
  "type": "MENU",
  "path": "/system",
  "method": null,
  "sortOrder": 90,
  "enabled": true,
  "children": []
}
```

- `GET /api/v1/system/resources/tree` → `{ "items": [ResourceView 树] }`
- `POST /api/v1/system/resources`
  - 请求：`{ "parentId": null, "code": "...", "name": "...", "type": "MENU|BUTTON|API", "path": "...", "method": "...", "sortOrder": 0, "enabled": true }`
  - 返回 201 `ResourceView`。
- `PUT /api/v1/system/resources/{id}`：同上字段（不含 id）→ `ResourceView`
- `DELETE /api/v1/system/resources/{id}` → 204；有子节点时 409，不得删除。
- 资源 code 校验：去除首尾空白后不得为空、长度受限、不得包含空白或控制字符；**不得以 `ROLE_` 开头（不区分大小写、忽略前导空白）**，违反返回 400（创建与改名均校验）。

### 审计日志

权限：`system:audit:read`。

- `GET /api/v1/system/audit-logs?actor=&action=&from=&to=&page=1&size=20`
  - `actor` 模糊匹配，`action` 精确匹配，`from`/`to` 为 ISO-8601 时间；按 `createdAt` 倒序。
  - 返回 `PageResult<AuditLogView>`。

`AuditLogView`：

```json
{
  "id": 1,
  "actor": "admin",
  "action": "USER_CREATE",
  "resourceType": "user",
  "resourceId": "2",
  "result": "success",
  "requestId": null,
  "ip": "127.0.0.1",
  "detail": "username=analyst",
  "createdAt": "2026-12-30T10:00:00Z"
}
```

### 数据权限策略（后端 API + M4 前端页面）

> **第二波更新（2026-12-31）+ GA 收尾校验（2027-01-01）**：数据策略 UI 已由 M4 实现（`72d2d0e` + V11 菜单迁移），前端 `npm test` 11 文件/175 tests、type-check、build、最终代码 E2E 12/12 通过；后端策略 API 与 V2 权限资源未改。前端页面 `/system/data-policies`（`menu:system:data-policies`，sortOrder 60）：主体 `USER`/`ROLE`（正整数 ID）与 `ORG_NODE`（旧行兼容）；资源 `DATASET`/`TABLE`/`COLUMN`（UUID）；动作 `QUERY`/`EXPORT`；`DENY` 或 `MASK`（`MASK` 仅 `COLUMN` 且 `maskType` 为 `NULL`/`PARTIAL`，`DENY` 不带 `maskType`）。**GA 收尾严格校验**：`USER`/`ROLE` 主体必须是正整数字符串且存在；`DATASET`/`TABLE`/`COLUMN` 资源必须是 UUID 且存在（经 analytics/governance `DataPolicyResourceValidator` SPI；SPI 可选，无 validator 时仅校验 UUID 格式）；`ORG_NODE` 不校验存在性；旧/不支持行（遗留枚举、非数字主体、非 UUID 资源、非法 MASK 组合等）仍可读可评估，UI 只读展示并提示、不提供编辑/删除（不静默改写）；**PUT 重写旧非法行返回 400，DELETE 仍允许（仅 API）**；不拦重复策略；缺读权限时选择器降级手工输入；无单条 GET/乐观锁，编辑基于列表快照全量 PUT；`contentDigest` 为 PostgreSQL 原生全字段 SHA-256（64 位截断）。ADMIN 自动拥有新 MENU。

权限：`system:policy:read`、`system:policy:create`、`system:policy:update`、`system:policy:delete`。

`DataPolicyView`：

```json
{
  "id": 1,
  "subjectType": "ROLE",
  "subjectId": "2",
  "resourceType": "COLUMN",
  "resourceId": "col:orders.customer_phone",
  "action": "QUERY",
  "effect": "MASK",
  "maskType": "PARTIAL",
  "enabled": true,
  "createdBy": "admin",
  "createdAt": "2026-12-30T10:00:00Z",
  "updatedBy": "admin",
  "updatedAt": "2026-12-30T10:00:00Z"
}
```

- `GET /api/v1/system/data-policies?subjectType=&subjectId=&resourceType=&resourceId=&page=1&size=20`
- `POST /api/v1/system/data-policies` 请求：`{ "subjectType": "ROLE", "subjectId": "2", "resourceType": "COLUMN", "resourceId": "...", "action": "QUERY", "effect": "MASK", "maskType": "PARTIAL", "enabled": true }`
- `PUT /api/v1/system/data-policies/{id}`：同上字段 → 更新
- `DELETE /api/v1/system/data-policies/{id}` → 204
- 校验：`subjectType` 仅 `USER`/`ROLE`/`ORG_NODE`；`resourceType` 仅 `DATASET`/`TABLE`/`COLUMN`；`action` 仅 `QUERY`/`EXPORT`；`effect` 只能 `DENY` 或 `MASK`；`MASK` 仅允许 `resourceType=COLUMN` 且 `maskType` 为 `NULL`/`PARTIAL`；`DENY` 时 `maskType` 必须为空；`USER`/`ROLE` 主体 ID 必须为正整数且存在，`DATASET`/`TABLE`/`COLUMN` 资源 ID 必须为 UUID 且存在（SPI 可选；`ORG_NODE` 不校验存在性）；不满足返回 400；旧非法行读取/评估不校验、PUT 重写旧非法行 400、DELETE 允许。
- 增删改都记审计日志（actor 取当前登录用户）。

### 组织树预留入口

- `GET /api/v1/system/org-trees`（权限 `system:org:read`）
  - 无组织树提供者时返回：`{ "available": false, "trees": [] }`
  - 有提供者时返回 `{ "available": true, "trees": [{ "treeKey": "...", "name": "...", "description": "..." }] }`
- SPI 放在 `io.github.datagenplorix.commonbase.system.org`：
  - `OrganizationTreeProvider`：`listTrees()`、`getNodes(treeKey)`、`resolveUserNodes(username)`
  - `OrganizationTree`、`OrganizationNode`、`OrganizationNodeRef` 数据契约
  - `OrganizationTreeImporter`：预留给后续编辑/导入实现；Phase 2 不实现、无默认 bean
  - 不建组织树表、不提供组织树 CRUD/导入 API
- 前端：系统管理下预留「组织架构（预留）」菜单/路由 `/system/org-trees`，页面显示接口已预留；编辑/导入按钮禁用，不伪造数据。

## 列级权限决策

在 `io.github.datagenplorix.commonbase.system.policy` 中实现：

- `PermissionSubjectResolver` SPI：`Set<PolicySubject> resolve(String username)`；默认实现从 `sys_user`、`sys_user_role`、`sys_role` 解析 `USER` 和 `ROLE` 主体；未来组织树实现可贡献 `ORG_NODE` 等主体。
- `ResourceRef`：`{ resourceType, resourceId }`；`PolicySubject`：`{ subjectType, subjectId }`。
- `PermissionEvaluator.evaluate(String username, String action, List<ResourceRef> path)`：
  - `path` 从上层到下层，例如 `[DATASET, TABLE, COLUMN]`；返回叶子资源的决策。
  - 取出该用户所有策略主体，匹配 path 上任意资源的启用策略（`subjectType/subjectId` + `resourceType/resourceId` + `action`）。
  - 优先级：`DENY` > `MASK` > `ALLOW`（没有策略时默认 `ALLOW`）。
  - 多个 `MASK` 时：`NULL` 强于 `PARTIAL`；同一强级别按最深层资源优先。
  - 返回 `PermissionDecision`：`effect`（`ALLOW`/`DENY`/`MASK`）、`maskType`（可空）、`policyVersion`（由 `contentDigest` 导出的 64 位数值，任何策略增删改包括 enabled/非时间戳字段变化都会改变；评估时在 PostgreSQL 内计算全表 SHA-256，**O(N) 扫描、PG 专用、64 位截断**，不再把全表加载进 JVM）。
- 测试必须用假的 `PolicySubjectResolver` 覆盖 `ORG_NODE` 主体（模拟多组织树/多对多），证明评估器不写死 USER/ROLE。
- 行级权限只保留接口/文档口径，不落表、不做 SQL 改写。

## 前端 Phase 2 页面

- 登录：真实数据库用户，登录成功保存 token 并跳转到原先要访问的路由。
- 动态菜单：从 `/api/v1/auth/me` 的 `menus` 构建侧边栏；保留 `/dashboard` 工作台。
- 系统管理页面：
  - `/system/users`：列表/搜索/新建/编辑/启停/分配角色/重置密码
  - `/system/roles`：列表/新建/编辑/启停/分配权限资源
  - `/system/resources`：菜单/按钮/API 权限树，新增/编辑/删除
- `/system/audit`：审计日志列表和筛选
- `/system/data-policies`：数据策略配置（M4 新增；详见「数据权限策略」）
- `/system/org-trees`：组织树占位页（显示后端 `available` 状态，编辑/导入按钮禁用）
- Phase 2 当时不做数据策略配置页面；**M4 已实现 `/system/data-policies`（见上）**，页面含筛选/分页/新建/编辑/删除/启用；ORG_NODE/PREVIEW/行级策略不在本页范围。
- 路由守卫要校验登录状态；后端 401 统一清理会话并回登录页。
- 前端继续使用 `web/` + npm lockfile；可以继续使用现有 Element Plus；构建通过 `npm run build`。

## 预置资源编码

菜单：

- `menu:dashboard`（`/dashboard`）
- `menu:system`（`/system`）
- `menu:system:users`（`/system/users`）
- `menu:system:roles`（`/system/roles`）
- `menu:system:resources`（`/system/resources`）
- `menu:system:audit`（`/system/audit`）
- `menu:system:org-trees`（`/system/org-trees`）
- `menu:system:data-policies`（`/system/data-policies`，V11 追加）

权限：

- `system:user:read` / `create` / `update` / `assign-role` / `reset-password`
- `system:role:read` / `create` / `update` / `assign-resource`
- `system:resource:read` / `create` / `update` / `delete`
- `system:audit:read`
- `system:policy:read` / `create` / `update` / `delete`
- `system:org:read`

## 验收

- 数据库迁移 V2/V3 全部表/列注释齐全，数据库本身也有注释。
- v1 硬化追加项（已验证：第一波 clean verify 557 tests 与 Boot 4.1.4 升级后 clean verify 558 tests，均 0 failures/errors/skipped；V10 空库迁移与 V9→V10 存量库升级演练均已验证，后者含 Boot 4.1.4/Flyway 12 复验，使用 dev 库副本、未触碰源库）：已有 `ROLE_*` 资源码审核、安全默认值门禁（dev/test 显式 profile、默认/生产缺失或默认值启动失败、bootstrap 配置首次初始化后仍须保持）、资源码 `ROLE_` 前缀创建/改名 400 与数据库约束、认证侧忽略保留前缀 authority。
- 第二波追加项（已验证：第二波 clean verify 684 tests，0 failures/errors/skipped；V1–V15 空库迁移成功）：M4 数据策略 UI + V11（`DataPolicyMenuMigrationIntegrationTest` 等）；H9 管理员并发与最后一名 ADMIN 不变式（行锁/并发测试）；M3 乐观锁 409 与资源树并发（V13）；M1 密码策略与登录限流（429/Retry-After/审计）；M2 可信代理、malformed XFF 回退、403 `ACCESS_DENIED` 独立事务审计、bootstrap 审计。
- GA 收尾项（已验证）：M1 bootstrap roles 必含 ADMIN；M2 401 `AUTHENTICATION_FAILED`（独立事务/请求级去重/不记录 token）与 28 tests 安全定向；M4 策略严格枚举/存在性校验、contentDigest 版本（policy/org 11 类 103 tests + 3 集成类 16 tests）；旧非法行读取/评估、PUT 400、DELETE 允许；前端 175 tests、type-check、build、最终代码 E2E 12/12；最终 clean verify **770/0/0/6**（6 skipped 为 opt-in 真实验收，单独全 PASS）；SCA 复扫与许可一致通过；v1.0.0 GA 已达成。
- `mvn -B -ntp verify` 通过（含现有安全测试、RBAC/审计/策略的新测试）。
- 真实启动验证：管理员 DB 登录、`/me` 返回角色/权限/菜单、401/403 正确、禁用用户即时失效、审计日志写入 PostgreSQL、`/api/v1/system/org-trees` 无 provider 时 `available=false`。
- 前端 `npm run build` 通过；登录、菜单、系统管理页面可用。
- CI GitHub Actions 两个 job 继续通过，无 Redis。
- 旧品牌标识/敏感串扫描 0 命中。

## 不做

- 组织树表、部门字段、组织树 CRUD、导入解析、真实编辑/导入功能。
- ORG_NODE 主体、PREVIEW 动作、行级策略（数据策略 UI 已实现，见 M4）、真实数据查询列级强制/行级权限改写（由 Phase 6/后续承担）。
- refresh token、登出黑名单、Redis 会话、SSO、多租户、审计归档/外发/自动保留与清理（v1 无自动保留策略，DBA 手工处理；无 WORM/SIEM）。
