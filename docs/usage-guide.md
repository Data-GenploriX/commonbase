# commonbase v1.0.0 使用说明（用户指南）

> **适用版本**：v1.0.0（tag `v1.0.0`）  
> **适用读者**：平台管理员、数据治理/建模人员、数据分析师、数据产品管理员与消费者  
> **支持范围**：单组织、单实例、单节点部署；PostgreSQL 元数据库；Chrome / Edge 等 Chromium 浏览器  
> **文档性质**：面向使用者的操作指南；部署、升级、数据库角色与发布细节见 [deployment.md](development/deployment.md)，能力边界见 [v1.0.0 发布说明](releases/v1.0.0.md) 第 6 节。本指南中的截图来自 v1.0.0 真实浏览器 E2E 验收环境，页面上的数据是示例数据；你的环境初始为空是正常的。

## 目录

1. [快速开始](#1-快速开始)
2. [权限模型：功能权限与数据权限](#2-权限模型功能权限与数据权限)
3. [系统管理](#3-系统管理)
4. [数据接入与治理](#4-数据接入与治理)
5. [分析与可视化](#5-分析与可视化)
6. [数据产品集市](#6-数据产品集市)
7. [任务调度](#7-任务调度)
8. [端到端示例：从业务表到数据产品](#8-端到端示例从业务表到数据产品)
9. [部署、升级与运维入口](#9-部署升级与运维入口)
10. [权限码速查](#10-权限码速查)
11. [常见问题与排障](#11-常见问题与排障)
12. [已知限制与边界](#12-已知限制与边界)
13. [相关文档](#13-相关文档)

---

## 1. 快速开始

### 1.1 登录

在浏览器打开部署地址（本地 `compose.prod.yml` 默认为 `http://127.0.0.1:8080`；生产环境通常经 HTTPS 反向代理访问）：

![登录页](usage-guide-images/01-login.png)

- 账号由平台管理员在「系统管理 → 用户管理」创建，或由首次启动时的 bootstrap 配置初始化。
- **bootstrap 管理员**来自部署环境变量 `COMMONBASE_SECURITY_BOOTSTRAP_USERNAME` / `COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD` / `COMMONBASE_SECURITY_BOOTSTRAP_ROLES`（角色必须包含 `ADMIN`）；首次启动自动创建，之后凭据仍需保留配置。
- **密码规则**：至少 12 个字符、不超过 72 个 UTF-8 字节、不能与用户名相同、不能在常见弱密码清单中；没有额外的大小写/符号硬性组合要求。
- 登录状态由 JWT 承载（默认有效期 1 小时）；前端会在到期时自动清理会话并提示「登录已过期」，后端 401 也会触发回登录页。过期后重新登录即可。
- **登录失败限流**：同一「用户名 + IP」15 分钟内失败 5 次、或同一 IP 15 分钟内失败 50 次后返回 429（带 `Retry-After`）；成功登录只清除该用户名 + IP 计数。限流为单实例内存计数，重启后清零。

### 1.2 界面与导航

登录后进入「工作台」：

![工作台](usage-guide-images/02-dashboard.png)

- **左侧菜单**由 `/api/v1/auth/me` 返回的菜单树动态生成，只显示当前账号有权限的菜单；页面内的按钮也按权限码显示/隐藏。
- **右上角用户菜单**：显示当前用户与角色，可「刷新认证信息」或「退出登录」；支持键盘操作（Enter/Space/方向键/Esc）。
- **多标签页**：一个标签页退出登录，其他标签页会同步清理会话；一个标签页刷新了 token，其他标签页会采用新会话。
- **工作台**显示账号状态、角色数、菜单权限数、接口权限数、账号信息和可访问页面的快捷入口。
- 如果直接访问了无权限的页面，页面会提示缺少对应权限（例如「缺少 system:user:read 权限」），而不是报 403 错误页；管理员调整权限后，点击右上角「刷新认证信息」或刷新页面即可生效（下次请求即按新权限校验）。

### 1.3 五分钟体验：不接外部数据源也能跑通一个任务

下面的示例使用内置 `demo.echo` Handler，不需要任何外部数据库，适合第一次登录后快速确认系统可用。

1. 打开左侧 **任务调度 → 调度任务**，点击「新建任务」。
2. 填写：
   - **任务编码**：`demo.echo.manual`
   - **任务名称**：`回显示例`
   - **Handler 类型**：`demo.echo`（下拉或输入）
   - **时区**：`Asia/Shanghai`
   - **Cron 表达式**：留空（表示仅手动触发、不注册 Quartz 定时触发器）
   - **超时时间（秒）**：`60`
   - **重试最大次数**：`1`（含首次执行，1 表示不重试）
   - **重试间隔（秒）**：`0`
   - **并发策略**：`DISALLOW`
   - **Misfire 策略**：`DO_NOTHING`
   - **任务参数（JSON 对象）**：`{"message":"hello commonbase"}`
   - **启用状态**：开启
3. 保存后回到列表，点击该行的「立即触发」。
4. 点击「运行历史」，等待几秒后运行状态变为 `SUCCEEDED`；点击运行行或「查看日志」，在「运行日志」中可以看到 `demo.echo params=...`、`demo.echo completed` 等日志。失败场景可用 `demo.fail` 观察重试与失败日志。

![调度任务](usage-guide-images/08-scheduler-tasks.png)

5. 打开 **系统管理 → 审计日志**，按操作人 `admin`、动作 `SCHEDULER_TASK_CREATE` / `SCHEDULER_TASK_TRIGGER` 筛选，可以看到刚才的创建与触发审计记录。

> 你也可以顺便试试用户/角色：在「角色管理」新建角色（如 `ANALYST`）并「分配权限」，在「用户管理」新建用户并分配该角色，再用新用户登录，观察左侧菜单与按钮随权限变化。详见第 3 节。

---

## 2. 权限模型：功能权限与数据权限

commonbase 有两层互相独立的权限：

| 层级 | 管什么 | 在哪里配置 | 生效方式 |
|---|---|---|---|
| **功能权限（RBAC）** | 能看到哪些菜单、能调用哪些接口/按钮 | 系统管理 → 角色管理 / 菜单与权限 / 用户管理 | 每次请求由后端校验；`/me` 动态生成菜单；未授权接口返回 403 |
| **数据权限（数据策略）** | 查询/导出时字段是否可见、是否脱敏 | 系统管理 → 数据策略 | 查询、导出、产品交付时由引擎按当前用户评估，实时生效 |

### 2.1 功能权限：用户、角色、菜单与权限资源

- **权限资源**（`sys_resource`）分三类：`MENU`（左侧菜单与页面访问）、`BUTTON`（页面按钮/操作）、`API`（后端接口权限码，如 `analytics:dataset:query`）。页面路由与菜单由 `menu:*` 资源控制；按钮与后端接口分别校验对应的操作权限码。
- **角色**绑定一组权限资源；用户可绑定多个角色，功能权限取并集。
- **ADMIN 角色**是内置超级角色：默认拥有全部**已启用**资源；无需也不能在页面上给它分配具体资源（角色资源分配会被拒绝）；不能停用 ADMIN 角色。
- **管理员保护**：不能停用自己；任何操作都不能导致系统中没有启用的 ADMIN 用户；非 ADMIN 用户不能授予/撤销 ADMIN 角色、不能修改或停用持有 ADMIN 角色的用户、不能重置其密码，也不能修改 ADMIN 角色。
- **变更即时生效**：用户状态、角色、角色资源或用户角色变化，在下一次请求立即生效；禁用用户的现有 token 再次请求会被拒绝（401）。
- **账号不做删除**：用户只支持新建、编辑、启停、分配角色、重置密码；角色只支持新建、编辑、启停、分配权限（没有删除入口）。

### 2.2 数据权限：数据策略

「系统管理 → 数据策略」配置按**主体 + 资源 + 动作 + 效果**生效的字段级策略：

| 维度 | 可选值 | 说明 |
|---|---|---|
| 主体类型 `subjectType` | `USER`、`ROLE`；`ORG_NODE`（预留） | 页面上可选 USER/ROLE；`ORG_NODE` 由组织树提供者定义，当前无默认实现，页面上不提供，仅历史遗留行只读展示 |
| 主体 ID `subjectId` | 已存在的数字用户 ID / 角色 ID | 页面可从下拉选择；手动输入时必须为已存在的数字 ID |
| 资源类型 `resourceType` | `DATASET`（数据集 `ana_dataset`）、`TABLE`（治理资产 `gov_asset`）、`COLUMN`（治理列 `gov_column`） | 资源 ID 必须是 UUID 且对应记录存在；可用下拉选择，或在有读权限时手输 |
| 动作 `action` | `QUERY`、`EXPORT` | 分别作用于在线查询/导出 CSV（`EXPORT` 也用于产品 FILE 交付字段可见性） |
| 效果 `effect` | `DENY`、`MASK` | `DENY` 隐藏/拒绝；`MASK` 仅对 `COLUMN` 生效 |
| 脱敏方式 `maskType` | `NULL`、`PARTIAL` | 仅 `MASK` 必填；`NULL` 强于 `PARTIAL` |

**评估规则**（按资源路径从上层到下层：`DATASET → TABLE → COLUMN`）：

1. 匹配当前用户的全部主体（用户本身 + 所属角色；预留的组织节点主体）；命中的策略作用于路径上任一层级资源。
2. **任意 DENY 优先于 MASK/ALLOW**：命中 DENY 的字段被隐藏，不能查询或导出。
3. 多个 MASK 同时命中：`NULL` 强于 `PARTIAL`；强度相同时，越深层的资源优先（例如列级策略优先于表级策略）。
4. 没有匹配策略时默认允许（ALLOW）。
5. 数据策略对**所有用户**生效，包括 ADMIN：ADMIN 的功能权限自动拥有全部启用资源，但如果为 ADMIN 用户或 ADMIN 角色配置了策略，查询/导出时同样按策略评估。
6. 策略版本基于全部策略内容的 SHA-256 摘要；任何增删改（包括启停）都会改变版本并作用于下一次评估。该摘要计算为 PostgreSQL 原生查询，随策略数量线性扫描（v1 单节点可接受）。

**页面操作与校验**：

- 新建/编辑弹窗：选择主体类型与主体、资源类型与资源、动作、效果（MASK 时选择脱敏方式）、启用状态；保存后会刷新列表。
- 后端严格校验枚举、格式与引用存在性（USER/ROLE 必须存在；资源必须存在），不合法返回 400，错误会显示在表单内（表单保持打开，可修正后重试）。
- **遗留只读行**：历史遗留的、含不支持枚举/格式（如 ORG_NODE、PREVIEW、非 UUID 资源）的行仍可读、可评估，但页面标记「遗留只读」并隐藏编辑/删除；后端拒绝通过 PUT 重写这类旧行，但 DELETE 仍可用（仅 API/数据库方式；页面不提供删除入口）。
- 策略只控制字段可见性与脱敏，不做行级过滤；如需阻止某用户查看整张表/整个数据集，可配置 `TABLE`/`DATASET` 级 DENY（路径会传播到下层）。

**边界提醒（重要）**：`MASK` 只脱敏返回/导出的字段值，**不保护筛选、排序等谓词**。有查询权限的用户仍可对 MASK 字段做过滤/排序/分页，从而可能推断原值；v1 不重写谓词、不宣称抗推断。需要更强保护时请使用 `DENY`，或限制字段/查询权限。

---

## 3. 系统管理

### 3.1 用户管理

![用户管理](usage-guide-images/03-system-users.png)

- **查询**：按用户名或显示名模糊搜索；分页；刷新。
- **新建用户**：用户名（创建后不可改）、初始密码（≥12 字符）、显示名、状态（启用）、角色（可不分配）。
- **编辑用户**：修改显示名、启用状态、角色。
- **分配角色**：单独弹窗勾选角色并保存。
- **重置密码**：输入新密码并确认（同样受密码规则约束）。
- 停用用户后其现有 token 在下一次请求即失效；不能停用自己，也不能使系统失去最后一个启用的 ADMIN。
- 需要的权限：`system:user:read`、`system:user:create`、`system:user:update`、`system:user:assign-role`、`system:user:reset-password`。

### 3.2 角色管理

![角色管理](usage-guide-images/04-system-roles.png)

- **新建角色**：角色编码（如 `ANALYST`，创建后不可修改）、角色名称、状态。
- **分配权限**：弹窗显示权限资源树；可「全选」「清空」；保存权限后，该角色下用户下一次请求生效。
- **ADMIN 角色**：隐含全部启用资源，不提供/不允许资源分配；不能停用。
- 非 ADMIN 用户不能授予 ADMIN 角色、不能修改 ADMIN 角色或持有 ADMIN 角色的用户。
- 角色删除不支持；可用「停用」使角色不再生效。

### 3.3 菜单与权限

![菜单与权限](usage-guide-images/05-system-resources.png)

- 以树形表格展示 MENU / BUTTON / API 资源，可按需筛选、刷新。
- **新增根资源 / 新增子级 / 编辑 / 删除**：字段包括父级资源、资源名称、权限编码（如 `system:user:read` 或 `menu:system:users`）、资源类型（MENU/BUTTON/API）、路由路径（如 `/system/users`）、请求方法（如 `GET`）、排序值（同级越小越靠前）、状态。
- 删除时会排除当前资源及其子节点以避免循环层级；系统校验权限编码不能以保留前缀 `ROLE_` 开头。
- 修改资源（名称、启停、权限码等）后，受影响用户刷新认证信息或重新登录即可看到菜单变化。

### 3.4 数据策略

![数据策略](usage-guide-images/07-data-policies.png)

![新建数据策略](usage-guide-images/07a-policy-editor.png)

- 列表支持按主体/资源/动作/效果等筛选（以页面筛选项为准）、分页、刷新。
- 新建/编辑见第 2.2 节；删除后策略立即不再参与评估，可重新创建或停用代替删除。
- 遗留只读行展示样式：

![遗留只读策略](usage-guide-images/07b-policy-legacy-readonly.png)

- 需要的权限：`system:policy:read`、`system:policy:create`、`system:policy:update`、`system:policy:delete`。若没有用户/角色/数据集/资产/列的读取权限，表单会提供「手动输入 ID」的回退方式，并提示必须填写已存在的 ID/UUID（后端仍会强制校验）。

### 3.5 审计日志

![审计日志](usage-guide-images/06-system-audit.png)

- 筛选：操作人（模糊）、动作（精确，例如 `USER_CREATE`、`SCHEDULER_TASK_TRIGGER`、`GOV_DATA_SOURCE_SYNC`、`MKT_DELIVERY_EXPORT`）、开始/结束日期（本地日期，含结束当天）、以及按页面提供的其他条件；分页、刷新。
- 列：时间、操作人、动作、资源类型、资源 ID、结果、详情、请求 ID。
- 常见动作码示例：
  - 认证/安全：`LOGIN`、`BOOTSTRAP_ADMIN_CREATE`、`AUTHENTICATION_FAILED`（401 原因码：`missing_token`/`token_invalid`/`token_expired`/`user_unavailable`）、`ACCESS_DENIED`（403）。
  - 系统管理：`USER_CREATE`、`USER_UPDATE`、`USER_ASSIGN_ROLE`、`USER_RESET_PASSWORD`、`ROLE_*`、`RESOURCE_*`、`POLICY_*`。
  - 调度：`SCHEDULER_TASK_CREATE` / `_UPDATE` / `_DELETE` / `_PAUSE` / `_RESUME` / `_TRIGGER`。
  - 治理：`GOV_DATA_SOURCE_*`、`GOV_ASSET_UPDATE`、`GOV_CLASSIFICATION_*`、`GOV_MODEL_*`、`GOV_COLLECTION_*`、`GOV_QUALITY_*`、`GOV_LINEAGE_MANUAL_*`、`GOV_WIDE_TABLE_BUILD`。
  - 分析与集市：`ANA_DATASET_*`、`ANA_CUBE_*`、`ANA_DASHBOARD_*`、`ANA_TEMPLATE_*`、`MKT_PRODUCT_*`、`MKT_APPLICATION_*`、`MKT_GRANT_*`、`MKT_DELIVERY_QUERY`、`MKT_DELIVERY_EXPORT`。
- 审计记录不会写入密码、token 或数据值；`X-Request-Id` 来自客户端/请求头用于关联请求。
- **边界**：应用运行账号对 `audit_log` 仅 `SELECT`/`INSERT`（不能 UPDATE/DELETE/TRUNCATE），但数据库 owner/DBA/超级用户仍可修改；没有 WORM、触发器、哈希链、独立审计库或自动保留策略。高并发未认证探测可能放大 `AUTHENTICATION_FAILED` 审计写入。详见 [deployment.md](development/deployment.md) 第 4 节与 [audit-logging.md](architecture/audit-logging.md)。

### 3.6 组织架构（预留）

![组织架构（预留）](usage-guide-images/06a-org-trees.png)

- 页面展示组织树提供者是否接入：当前版本**没有默认组织树提供者**，显示「未接入组织树提供者」；编辑/导入按钮禁用。接入后端 SPI 的部署可显示组织树列表。
- `ORG_NODE` 主体策略可被评估（若后端配置了提供者），但页面上不提供创建入口。

---

## 4. 数据接入与治理

治理链路：**数据源 → 同步元数据 → 资产目录/分类分级 → 模型/宽表、采集、质量、血缘**。左侧「数据治理」下各页面按权限显示。

### 4.1 数据源

![数据源](usage-guide-images/09-governance-sources.png)

- **新建数据源**：编码（唯一，如 `demo-pg`）、名称、数据源类型（PostgreSQL / MySQL / Hive / Spark / Impala，来自 `GET /governance/source-types`）、连接用户名、JDBC 连接地址、连接密码、描述、启用状态。
  - PostgreSQL：`jdbc:postgresql://host:5432/dbname`
  - MySQL：`jdbc:mysql://host:3306/dbname`
  - Hive/Spark/Impala：`jdbc:hive2://...` / `jdbc:impala://...`，且需部署外部驱动（见下）。
  - 密码通过 AES-GCM 加密存储，接口永不回显；编辑时留空表示不修改密码。
- **测试连接**：使用当前表单连接信息测试连通性（需要的权限 `governance:source:test`）；不保存也能测试。
- **启用/停用**：停用后不能同步元数据；已有资产与历史保留。
- **同步**：选择 schema（不勾选表示同步全部非系统 schema）→ 开始同步；详见 4.2。
- **同步历史**：查看每次同步的状态、请求 schema、起止时间、表数/列数、触发人、错误摘要。
- **删除**：仅当没有资产引用该数据源时允许；被引用的数据源删除会返回 409（提示被资产引用）。
- **外部驱动（Hive / Spark / Impala）**：v1 默认镜像**不打包**这些重型 JDBC 驱动，也不联网下载。部署方需要把驱动 jar 放到只读目录并设置：
  - `COMMONBASE_ENGINE_EXTERNAL_DRIVERS_DIRECTORY=/opt/commonbase/jdbc-drivers`
  - 可选 `COMMONBASE_ENGINE_EXTERNAL_DRIVERS_FAIL_FAST=true`（启动时强校验，默认 warn-only）
  - 目录只读取直接子文件的普通 `.jar`，不递归、不跟随符号链接；只加载硬编码白名单驱动类（HIVE/SPARK → `org.apache.hive.jdbc.HiveDriver`，IMPALA → `com.cloudera.impala.jdbc.Driver`）。
  - 已验证的驱动版本：Spark 2.4.8 使用 Hive JDBC **1.2.1** + Hadoop 2.7.3 jars；Spark 3.4 使用 Hive JDBC **2.3.9**（3.1.3 也可交叉）；Hive 4.0.1 使用 Hive JDBC **4.0.1**；Impala 4.5.3 使用 Cloudera Impala JDBC **2.6.33.1062**。驱动 jar 需部署方自备并确认许可。
  - 详细目录/权限/故障排查见 [external-jdbc-drivers.md](development/external-jdbc-drivers.md)。未加载驱动时查询会返回 `DRIVER_UNAVAILABLE`，不影响 PostgreSQL/MySQL 核心功能。

> 提示：backend 容器访问外部数据库使用容器网络视角的主机名/地址。本地 Docker Desktop 可用 `host.docker.internal` 指向宿主机，或把外部数据库放到同一 Docker 网络中使用服务名/容器名。

### 4.2 元数据同步

- 在数据源列表点击「同步」，弹窗中选择 schema（默认全部非系统 schema）→「开始同步」；结果在「同步历史」查看。
- 同步内容：表/视图、列（类型、可空、默认值、顺序）、表/列注释、主键与索引（PostgreSQL/MySQL 支持；Hive/Spark/Impala 不提供主键/索引，不伪造）、源端注释（`sourceComment`）。
- **幂等与失效**：重复同步不会重复创建资产；稳定 UUID；源端已删除的表会标记为「已失效」，历史资产保留；资产可启用/停用；被同步过的 schema 表再次同步会更新元数据。
- **Spark 2 兼容**：Spark 2.4 Thrift Server 不支持 `DatabaseMetaData.getTables/getColumns`，连接器会自动回退到 `SHOW TABLES IN` + `DESCRIBE [FORMATTED]`；此类实例的 `nullable` 为未知（空）、不报告分区列、索引为空（均为如实表达，不伪造）。Spark 3.4/Hive 4 走原有 JDBC 元数据路径。
- 长时间运行或应用重启后遗留的同步运行记录会被恢复/标记失败（`recoverStaleRuns`）；再次同步即可。
- 需要的权限：`governance:source:read`、`governance:source:sync` 等。

### 4.3 资产目录与分类分级

![资产目录](usage-guide-images/10-governance-catalog.png)

资产目录有两个页签：**资产目录** 与 **分类分级**。

**资产目录**
- 筛选：关键字（编码/名称/物理名）、资产类型（PHYSICAL_TABLE/PHYSICAL_VIEW/LOGICAL_MODEL/WIDE_TABLE）、数据源、有效性（有效/已失效）、启停、分类分级；分页、刷新。
- 资产列表展示：类型、编码、名称、数据源、物理名、列数、状态、分类分级、最近发现时间等。
- **详情**：查看资产 ID、数据源、物理名、源端类型、列数、业务描述、源端注释、目标数据源 ID、目标表名、定义 SQL、最近发现/更新时间；「列」页签展示列名、物理名、类型、可空、默认值、表达式、源端注释、业务描述、状态、分类分级；「索引」页签展示索引名称/类型/唯一/列；另有主键信息（如支持）。
- **编辑资产**：资产名称、业务名称、业务描述、启用状态；源端注释由同步维护，不会被业务描述覆盖。
- **分类分级**：页面顶部/详情中可为资产或列「分配分类分级」（多选）；分类分级本身在「分类分级」页签维护。
- 分类分级仅作为**元数据**（用于目录检索与治理标注），**不在此处强制访问控制**；真正的数据访问控制在「数据策略」中配置。

**分类分级**
- 预置 4 个敏感级别：`L1` 公开、`L2` 内部、`L3` 敏感、`L4` 机密（`LEVEL` 类型，权重 1–4，数值越大越敏感）。
- 支持新建/编辑/删除分类项：编码（全局唯一，如 `CAT_PERSONAL`）、名称、类型（`CATEGORY` 业务分类 / `LEVEL` 敏感级别）、权重/排序、描述、启用状态。
- 需要的权限：`governance:asset:read`、`governance:asset:update`、`governance:classification:read`、`governance:classification:manage`。

### 4.4 模型与宽表

![模型与宽表](usage-guide-images/11-governance-models.png)

模型页签管理两类资产：**逻辑模型 `LOGICAL_MODEL`** 与 **宽表 `WIDE_TABLE`**。

> **受信任建模提示（重要）**：模型/宽表的 `definitionSql` 由具备 `governance:model:create/update` 权限的用户配置，会在执行/目标数据源上运行；定义 SQL 可以读取执行源中未在字段 `sourceColumnIds` 中声明的物理列，而数据权限只覆盖已声明的物理来源列。因此**建模权限是信任边界**，请只授予受信任的数据工程师；生产环境按最小权限授予，并审计建模变更。宽表物化还需要 `governance:wide-table:build`。

**新建/编辑模型**
- 通用字段：模型编码（唯一）、模型名称、资产类型、启用、描述、受信任建模提示。
- **逻辑模型**：
  - 执行数据源（`executionSourceId`）：查询该逻辑模型时使用的数据源；未绑定或数据源停用则数据集不可查询。
  - 定义 SQL：例如 `select o.id, o.amount from public.orders o`（不得为破坏性语句；按只读查询校验）。
  - 保存后可在「字段管理」维护字段：字段名（输出名）、数据类型、表达式、描述、来源列（`sourceColumnIds`，必须是物理表/视图列，可搜索资产并勾选列或输入列 UUID）；字段 ID 稳定。
  - 逻辑模型本身不落数据；作为数据集基座时按执行数据源包装为子查询/视图查询。
- **宽表 `WIDE_TABLE`**：
  - 目标数据源（`targetSourceId`，必须是 PostgreSQL 或 MySQL）、目标 schema（`targetSchemaName`）、目标表名（`targetTableName`）、定义 SQL；执行数据源可选（宽表物化在目标源上执行全量重建）。
  - 字段可手工添加或从物理资产列选择；字段的 `sourceColumnIds` 指向物理来源列，用于数据权限路径与血缘。
  - 保存后点击「物化」（或由调度任务 `governance.wide-table-build` 执行）：系统使用临时表构建、成功后切换目标表；成功后自动刷新目标元数据并回写 `materializedAssetId`/`materializedAt`；`WIDE_TABLE` 只有物化成功后才能作为数据集基座查询。
  - 全量重建：仅允许操作该宽表登记的目标表；目标表被其他用途占用时返回 409；失败时保留旧目标表；构建记录与状态可在「构建历史」查看；目标表/列注释自动补齐；活跃（QUEUED/RUNNING）构建期间删除宽表会被 409 拒绝。
  - 宽表 v1 仅全量重建，不做增量；目标数据库标识符按目标方言引用；目标表必须为 PostgreSQL/MySQL。
- **字段管理**：列表展示序号、字段名、字段 ID、类型、表达式、描述、来源列、状态；可新增/编辑/移除字段；字段被 Cube 等引用时不能删除（409）。
- **构建历史**：运行 ID、调度任务、状态、目标、写入行数、错误摘要、起止时间、创建时间、触发人；排队/运行中的记录每 3 秒自动刷新。
- 需要的权限：`governance:model:read/create/update/delete`、`governance:wide-table:build/read`。

**建模与数据权限的关系**
- 数据集的字段权限路径会纳入宽表/逻辑模型的物理来源列（`sourceColumnIds`）；物理列上的 DENY/MASK 策略仍然生效。
- 未声明为任何字段来源的物理列不会被数据权限覆盖；因此不要通过 DSL/模型 SQL 暴露应受控的列，除非已配置对应字段来源与策略。

### 4.5 数据采集

![数据采集](usage-guide-images/12-governance-collections.png)

用于把已登记来源物理表/视图的数据复制到 PostgreSQL/MySQL 目标表（落地/同步）。

- **新建采集**：采集编码（唯一）、名称、来源物理表/物理视图（必须启用且来自资产目录）、目标数据源（启用、PostgreSQL/MySQL）、写入模式、目标 schema/数据库名、目标表名、自动建表（`createTarget`）、描述、启用状态。
- **写入模式**：
  - `FULL_OVERWRITE`：全量覆盖，清空并替换目标表数据（先校验/构建，再在目标写入；失败时尽量保持目标表可用；请只配置确定的目标表，因为兼容的已存在目标表会被写入）。
  - `APPEND`：追加写入（至少一次语义；重复运行会重复追加）。
- **自动建表**：目标表不存在且 `createTarget=true` 时，按来源列类型建表并写表/列注释；目标表已存在时校验列结构。
- **立即运行**：为采集创建一次手动运行（采集停用时不可运行）；运行历史展示运行 ID、调度任务、状态、读取/写入行数、错误摘要、起止时间、触发人；排队/运行中的记录每 3 秒自动刷新。
- **提示**：
  - 来源资产停用/失效时需重新选择；目标表建议使用专用 schema/表名；MySQL 目标需注意 `lower_case_table_names`（lctn=1 时实际对象名为小写）。
  - 类型转换由 `CollectionValueConverter` 按来源/目标类型显式转换（如 TEXT/LONGTEXT、JSON/JSONB、UUID、INET、BIT(n)、TINYINT(1) 非布尔、YEAR、BYTEA/LONGBLOB、时间戳等）；`TIMESTAMPTZ` → MySQL 等不兼容组合会明确失败且不建表。
  - 已知限制：MySQL 目标 `DATETIME` 小数秒会按现有映射截断（`DATETIME(0)`）；非 InnoDB 只验证了 MyISAM 拒绝；lctn=2、MySQL 9.x 未验证。
- 需要的权限：`governance:collection:read/create/update/delete/run`。

### 4.6 数据质量

![数据质量](usage-guide-images/14-governance-quality.png)

质量规则与结果在同一页面以「质量规则」「检查结果」「检查批次」呈现（页面页签以实际为准）。

- **规则字段**：规则名称、目标资产（可搜索/输入资产 UUID）、目标列（`ROW_COUNT` 表级规则不绑定列，`columnId` 必须为空）、规则类型、参数（JSON）、严重级别（`ERROR`/`WARN`/`INFO`）、描述、启用状态。
- **规则类型与参数示例**：

| 规则类型 | 含义 | 参数示例 |
|---|---|---|
| `NOT_NULL` | 列值非空 | `{}` |
| `UNIQUE` | 列值唯一 | `{}` |
| `REGEX` | 列值匹配正则 | `{"pattern":"^[0-9]+$"}` |
| `RANGE` | 数值范围 | `{"min":0,"max":100}` |
| `ROW_COUNT` | 表级行数检查（不绑定列） | `{"min":1}` |

- **立即运行**：对启用的规则创建一次检查运行（规则停用时按钮禁用）；批量可按资产运行该资产的全部启用规则（`governance.quality-check` Handler 支持 `ruleId`/`ruleIds`/`assetId`）。
- **查看结果**：结果 ID、规则、运行 ID、状态、是否通过、指标（metrics）、消息、检查时间；「检查批次」显示运行 ID、调度任务、资产、规则数、通过/未通过/错误数、状态、摘要、起止时间、触发人。
- 检查只返回指标与通过状态，不返回数据值；失败/错误不会被伪装为通过。
- 需要的权限：`governance:quality:read`、`governance:quality:manage`（规则维护）、`governance:quality:run`（运行）。

### 4.7 血缘

![血缘](usage-guide-images/13-governance-lineage.png)

- 两个页签：**资产级血缘**、**列级血缘**。
- 选择要查看的资产（或列）、方向，点击「查询血缘」；表格展示类型、名称、编码、资产/列 ID、标记、上游/下游、来源、说明、创建时间，并支持从当前对象删除血缘边或「填入当前查询对象」。
- **添加手工血缘**：选择血缘对象类型（资产/列），填写上游/下游资产 ID 或列 ID（可选资产搜索）、说明；用于补充自动血缘未覆盖的关系。
- 自动血缘由采集、宽表物化、模型/数据集字段来源等链路产生；手工血缘用于补充业务依赖，不改变查询/权限路径。
- 需要的权限：`governance:lineage:read`、`governance:lineage:manage`。

---

## 5. 分析与可视化

### 5.1 数据集

![数据集](usage-guide-images/15-analytics-datasets.png)

数据集是探索、Cube、仪表盘和数据产品共同使用的查询基座。

- **基座类型**（新建时选择基座资产，只列出可查询、启用且当前账号有权限看到的资产）：
  - `PHYSICAL_TABLE` / `PHYSICAL_VIEW`：物理表/视图；
  - `LOGICAL_MODEL`：必须已绑定执行数据源且提供定义 SQL；
  - `WIDE_TABLE`：必须已完成物化（存在 `materializedAssetId`）。
- **新建/编辑数据集**：数据集编码（唯一）、名称、查询基座资产、启用、描述；保存后进入「字段管理」。
- **字段管理**：从基座资产列添加字段（字段名=输出别名、数据类型、来源列 `sourceColumnId`、说明）；至少一个字段；字段 ID 稳定；来源列必须属于基座资产。可编辑名称/说明/类型、移除字段；被 Cube 引用的字段不能删除（409）；被 Cube 引用的数据集删除会返回 409。
- **数据权限标记**：字段列表显示数据权限标记（如 `DENY`/`MASK`）；当前账号只能看到其有权限的字段；若缺少 `governance:asset:read`，无法加载基座资产列来新增字段，但已有字段的名称/说明/类型仍可编辑。
- **查询模板**：每个数据集可维护查询方案（名称、查询方案 JSON、描述）；详见 5.2。
- **停用**：停用后不可查询和导出（探索页会提示）；数据产品绑定停用数据集时提交/发布/交付可能失败。
- 需要的权限：`analytics:dataset:read/create/update/delete/query/export`、`analytics:template:read/manage`、以及查看基座资产所需的 `governance:asset:read` 等。

### 5.2 自助探索

![自助探索](usage-guide-images/16-analytics-explore.png)

- 选择启用的数据集；页面会加载字段并提示当前账号可见字段数量、隐藏（DENY）字段数量、脱敏（MASK）字段数量。
- **查询字段**（至少一个）、**筛选条件**（字段 + 操作符 + 值）、**排序**（最多 10 个排序条件）；点击「查询」；分页大小可选 20/50/100/200，默认 50；可上一页/下一页。
- 查询结果中，MASK 字段显示为脱敏结果，并标注「已脱敏」；DENY 字段不会出现在可选字段中，查询模板中引用 DENY 字段的筛选/排序也会被后端过滤。
- **查询模板**：可「加载模板」「保存模板」；若无模板管理权限，仅可查看/加载；若当前数据集对你有隐藏字段，修改查询方案后更新当前模板会被阻止（避免丢失不可见字段配置），可「另存为新模板」或保持方案不变仅更新名称/描述。
- **导出 CSV**：需要 `analytics:dataset:export`；由引擎按当前用户的 EXPORT 数据权限处理（DENY 字段不会导出，MASK 字段按脱敏值导出）；CSV 对公式注入做中和（含前导空白/控制字符后的 `= + - @`）。
- 数据集停用、字段被回收/隐藏等情况会在页面通知；操作失败时以错误提示为准。

### 5.3 多维模型（Cube）

![多维模型](usage-guide-images/17-analytics-cubes.png)

- Cube 绑定一个数据集，从数据集字段中选择**维度**（`dimensions`）与**指标**（`measures`，聚合方式 `SUM`/`COUNT`/`AVG`/`MIN`/`MAX`），并配置输出名（≤63 字节）与说明；支持启用/停用、编码/名称（编码唯一）、描述。
- 若字段为 DENY（当前账号不可见），后端不会返回其 `fieldName`，且创建/更新 Cube 时引用 DENY 字段会被拒绝（403）；MASK 字段可用于查询并返回脱敏值。
- 列表操作：编辑、删除、**查询预览**（选择维度可空、指标可空，查看预览结果、分页）；Cube 停用后仪表盘不可查询（提示或后端拒绝）。
- 需要的权限：`analytics:cube:read/create/update/delete/query`；绑定数据集需要 `analytics:dataset:read`（以及可见字段）。

### 5.4 仪表盘

![仪表盘](usage-guide-images/18-analytics-dashboards.png)

- 仪表盘包含多个组件：组件标题、图表类型（`TABLE` 表格 / `LINE` 折线 / `BAR` 柱状）、关联 Cube、维度（可空）、指标（表格可空；折线/柱状至少一个指标）、布局（列位置 X 0–11、行位置 Y、宽度 1–12、高度 1–24）。
- 支持编辑组件、添加/移除组件、启停、删除；「预览」按组件顺序加载查询结果（并发受限，避免一次压垮后端）；表格按结果列渲染，图表按结果列顺序推断维度/指标（建议同时授予 `analytics:cube:read` 与 `analytics:cube:query`）。
- 预览时缺少 `analytics:cube:query` 会显示无法加载组件数据的提示；查询结果中的 MASK 字段标注「已脱敏」。
- Cube 停用后已有组件配置仍保留，但查询会失败/提示；重新启用 Cube 后恢复。
- 需要的权限：`analytics:dashboard:read/create/update/delete`、`analytics:cube:read/query`。

---

## 6. 数据产品集市

数据产品把「数据集 + 允许字段 + 交付方式」以版本形式发布，其他用户通过申请审批取得授权后，以 API 在线查询或 CSV 文件导出方式消费。**产品授权不会绕过数据策略**：列级 DENY/MASK 始终按消费者身份强制生效。

### 6.1 产品管理

![产品管理](usage-guide-images/20-market-products.png)

- **新建产品**：产品编码（唯一，创建后不可改）、产品名称、分类、交付方式（`API` / `FILE`）、标签（回车添加多个）、绑定数据集、允许字段（至少一个；从数据集字段选择，至少一个；若无数据集读权限可手输 UUID）、产品说明、启用状态。
  - 数据集必须可查询（已启用且基座可用）；所选数据集停用时页面会提示，提交/发布可能失败。
- **状态流转**：`DRAFT` →（提交审核）→ `PENDING_REVIEW` →（审核通过）→ `PUBLISHED` /（拒绝）→ 回到可编辑状态；`PUBLISHED` →（下架）→ `OFFLINE`。可编辑状态为 `DRAFT`/`OFFLINE`；已发布产品需先下架才能重新编辑。
- **提交审核**：生成不可变版本快照（固定字段、字段名、`sourceColumnId`、数据类型、顺序、交付方式等，即 `field_bindings`）；状态变为 `PENDING_REVIEW`。
- **审核**：需要 `market:product:review`；审核弹窗显示产品、当前状态、待审核/最新版本、提交人、交付方式、允许字段、数据集、最近审核意见；选择「通过并上架」或「拒绝」并填写意见。**不能审核自己创建/提交的产品**（后端 409），需要另一名具备审核权限的用户操作。
- **下架**：仅 `PUBLISHED` 可下架；下架后目录不再展示，已有授权/交付按后端策略处理（新申请/交付会被拒绝）。
- **版本与字段变更**：已发布版本绑定字段快照；若之后数据集字段被删除、改名、改来源列等，导致与快照不一致，交付会 fail-closed 返回 409（提示重新发布）；需重新编辑/提交/审核生成新版本后恢复交付。旧版本缺少 `field_bindings` 或旧数据（旧 `PUBLISHED` 状态）也需要重新提交发布。
- 详情展示：产品基本信息、分类/标签、绑定数据集、当前定义字段数、待审核/已发布版本、字段列表、版本历史（版本号、状态、交付方式、数据集、字段数、提交/审核信息、审核意见）。
- 需要的权限：`market:product:read`、`market:product:create`、`market:product:update`、`market:product:submit`、`market:product:review`、`market:product:offline`（按操作分别校验；管理操作按钮按各自权限控制）。

### 6.2 产品目录与交付

![产品目录](usage-guide-images/19-market-catalog.png)

- 目录只展示 `PUBLISHED` 产品；可按名称/编码搜索、按分类筛选、分页、刷新。
- **产品详情**：分类、标签、绑定数据集、更新时间、说明、允许字段（含字段名、数据类型、是否脱敏、说明）、交付条件；对 `FILE` 产品展示按 `EXPORT` 权限评估的导出字段视图（`exportAllowedFields`），对 `API` 产品展示按 `QUERY` 权限评估的 `allowedFields`；若两者不同会提示。
- **申请使用**：填写申请用途、期望到期时间（可选；留空由审批人决定，默认批准后 30 天）；同一用户对同一产品同时只能有一个 `PENDING` 申请；提交后进入「申请审批」等待。
- **在线查询**（`API` 产品）：需要 `market:delivery:query`、产品 `PUBLISHED` + `API` 交付方式 + 有效授权；选择允许字段（默认全部）、筛选条件、排序（最多 5 个）、分页（20/50/100/200 可选，默认 50）；结果中的 MASK 字段标注「已脱敏」。
- **导出 CSV**（`FILE` 产品）：需要 `market:delivery:export`、产品 `PUBLISHED` + `FILE` 交付方式 + 有效授权；导出字段按 `EXPORT` 数据权限评估；CSV 单元格公式中和、脱敏由后端处理；浏览器下载文件名由后端给出。
- **无权限/无法交付**：未登录/无管理权限的页面会隐藏入口；没有授权、授权过期/撤销、产品下架、交付方式不匹配、字段越界、字段视图为空等会返回 403/409，页面展示交付校验提示（如「无法交付（403）」及原因、刷新目录/查看我的授权等）。
- 交付会写审计：`MKT_DELIVERY_QUERY`、`MKT_DELIVERY_EXPORT`。
- 需要的权限：`market:product:read`、`market:request:create`、`market:delivery:query/export`；无 `market:product:read` 时看不到目录。

### 6.3 申请审批

![申请审批](usage-guide-images/21-market-applications.png)

- **我的申请**：展示自己提交的申请（申请产品、用途、期望到期时间、状态、审批人、审批意见、申请时间、授权、操作）；`PENDING` 状态可「取消申请」。
- **审核队列**：需要 `market:request:read` 以及批准/拒绝权限（`market:request:approve` / `market:request:reject`）；可以按状态筛选、刷新。本人申请显示「本人申请不可审批」；产品未上架、期望到期时间已过期等情况会提示并禁用/拒绝。
- **批准申请**：可填写授权到期时间（留空：优先用申请期望到期时间，否则默认批准后 30 天）、审批意见；批准成功后自动生成授权。
- **拒绝申请**：填写拒绝原因。
- 申请状态：`PENDING`、`APPROVED`、`REJECTED`、`CANCELLED`；审批人不能审批自己的申请（后端校验）。
- 系统**不发送站内信/邮件通知**；申请人需回到「我的申请 / 我的授权」或产品目录查看结果。

### 6.4 授权管理

![授权管理](usage-guide-images/22-market-grants.png)

- **我的授权**：查看自己获得的授权（授权产品、状态、生效时间、到期时间、授权人、撤销信息），有效授权可「撤销」；状态包括 `ACTIVE`、`EXPIRED`、`REVOKED`。
- **全部授权**（具备相应管理权限时）：查看全部授权（授权产品、授权主体、状态、生效时间、到期时间、授权人、来源申请、撤销信息），可撤销有效授权。
- 需要的权限：`market:grant:read`、`market:grant:revoke`（撤销）；申请/审批入口需要的权限见上。

### 6.5 交付流程小结

```text
生产者：建数据集 → 建产品（字段/交付方式）→ 提交审核 → 审核人通过并上架
消费者：目录查看 → 申请（用途/到期）→ 审批人批准 → 自动生成授权
消费者：API 产品在线查询 / FILE 产品导出 CSV → 交付审计
```

- 同一产品可同时支持 API 与 FILE（交付方式多选时按所选方式校验）；交付权限与数据策略在每次请求实时评估。
- 数据权限始终以**消费者**身份评估：即使产品创建者/审批人有权限，消费者自己的 DENY/MASK 仍会生效。

---

## 7. 任务调度

![调度任务](usage-guide-images/08-scheduler-tasks.png)

### 7.1 任务字段

| 字段 | 说明 |
|---|---|
| 任务编码 | 唯一，创建后不可修改（如 `demo.echo.manual`） |
| 任务名称 | 展示名称 |
| Handler 类型 | 从已注册 Handler 选择/输入：`demo.echo`、`demo.fail`、`governance.metadata-sync`、`governance.collection-run`、`governance.quality-check`、`governance.wide-table-build` 等 |
| 时区 | IANA 时区，如 `Asia/Shanghai` |
| Cron 表达式 | Quartz 6/7 字段（秒 分 时 日 月 周 [年]）；**留空 = 仅手动触发**（不注册 Quartz 触发器）；上限 **120 字符**（121+ 创建/更新返回 400，且不改变旧定义） |
| 超时时间（秒） | 留空/0 表示不限制；超时后任务按失败处理；不响应中断的 Handler 会受控等待并抑制重试，避免重叠执行 |
| 重试最大次数 | 含首次执行，`1` 表示不重试；达到上限前按重试间隔重新入队 |
| 重试间隔（秒） | 失败后再次尝试的等待时间 |
| 并发策略 | `DISALLOW`（默认：同任务最多一个 QUEUED/RUNNING 运行）/ `ALLOW`（允许重叠） |
| Misfire 策略 | `DO_NOTHING`（默认：错过的触发不补）/ `FIRE_ONCE_NOW`（停机错过后补触发一次） |
| 任务参数（JSON 对象） | 按 Handler 约定，如 `{}`、`{"sourceId":1,"schemas":["public"]}`、`{"collectionId":"<uuid>"}`、`{"ruleId":1}`、`{"assetId":"<uuid>"}` |
| 启用状态 | 停用后不能触发/调度；启用后按 Cron 或手动触发 |

### 7.2 常用 Handler 与参数

| Handler | 用途 | 参数 |
|---|---|---|
| `demo.echo` | 回显参数并写日志，用于验证调度链路 | 任意 JSON，如 `{"message":"hi"}` |
| `demo.fail` | 模拟失败，用于验证重试/失败日志 | 可选 |
| `governance.metadata-sync` | 定时同步数据源元数据 | `{"sourceId":1,"schemas":["public"]}`（`schemas` 可省略=全部非系统 schema） |
| `governance.collection-run` | 执行数据采集 | `{"collectionId":"<采集 UUID>"}` |
| `governance.quality-check` | 执行质量检查 | `{"ruleId":<规则数值 ID>}`、`{"ruleIds":[...]}` 或 `{"assetId":"<资产 UUID>"}` |
| `governance.wide-table-build` | 全量物化宽表 | `{"assetId":"<宽表资产 UUID>"}` |

> 业务页面（同步、采集、质量、宽表物化）通常会自动创建/复用对应的 manual-only 任务与运行；你也可以在调度页为这些 Handler 建定时任务。`governance.*` 任务的参数格式必须正确，否则运行会失败并在日志中给出原因。

### 7.3 常用操作

- **立即触发**：对启用任务创建一次手动运行；对 `DISALLOW` 且已有 QUEUED/RUNNING 运行的任务，触发会因冲突被拒绝（不改变任务定义），等待当前运行结束后重试。
- **暂停 / 恢复**：暂停后下次触发时间为空、暂停状态持久化；恢复后重新计算下次触发时间；已暂停期间仍可手动触发。
- **运行历史**：按任务查看运行记录（运行 ID、触发方式、状态、尝试、计划触发时间、开始/结束/创建时间、错误摘要）；可按状态筛选、分页；排队/运行中的记录会自动刷新。
- **运行日志**：点击运行行或「查看日志」，按时间/级别/尝试/消息展示日志，可刷新；日志用于排障，不包含密码或敏感数据值（Handler 自行保证）。
- **删除**：任务存在 QUEUED/RUNNING 活动运行时拒绝删除（409）；请先等待/暂停/取消相关运行后再删除。
- **停用任务**：停用后不能立即触发；重新启用后恢复调度（已暂停状态按任务定义保持/恢复，以页面状态为准）。

### 7.4 调度可靠性与边界

- v1 为**单节点单实例**：不要同时启动多个 backend 连接同一数据库（Quartz `isClustered=false`，启动时有单节点 guard）。
- 启动时会恢复调度定义并对遗留运行对账；周期性对账会：
  - 重新投递陈旧的 QUEUED 运行（重试次数按规则递进）；
  - 将陈旧的 RUNNING（无活跃 worker/token）标记为 `FAILED`，写入 ERROR 运行日志，并解除 `DISALLOW` 阻塞；
  - 不误伤 fresh 运行或正在执行的 dispatch token。
- 超龄 RUNNING 采用保守策略：标记失败、不自动重试（避免 Handler 已执行但落库失败造成副作用重复）；需要重跑请手动触发/重新调度。
- 如需开启定时业务任务，请先在对应业务页面确认依赖数据（数据源、模型、数据集等）已就绪，并关注运行历史/日志与审计。

---

## 8. 端到端示例：从业务表到数据产品

下面给出一个完整示例（以 PostgreSQL 演示库为例；MySQL 同理，改数据源类型/URL 即可）。示例假设你可以访问一个演示数据库 `demo`，其中有两张业务表；你可以用任意数据库客户端或容器内 `psql` 创建。**演示为了简化使用同一可写数据源 `demo-pg`；生产环境请按最小权限拆分只读源与写入目标账号。**

### 8.1 准备示例数据（可选）

```sql
CREATE TABLE public.customers (
    customer_id   BIGINT PRIMARY KEY,
    customer_name VARCHAR(64) NOT NULL,
    region        VARCHAR(32),
    phone         VARCHAR(32)
);
COMMENT ON TABLE public.customers IS '客户维表（演示）';
COMMENT ON COLUMN public.customers.customer_id IS '客户 ID';
COMMENT ON COLUMN public.customers.customer_name IS '客户名称';
COMMENT ON COLUMN public.customers.region IS '所属区域';
COMMENT ON COLUMN public.customers.phone IS '联系电话';

CREATE TABLE public.orders (
    order_id    BIGINT PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    amount      NUMERIC(12,2) NOT NULL,
    order_date  DATE NOT NULL,
    status      VARCHAR(16) NOT NULL,
    phone       VARCHAR(32)
);
COMMENT ON TABLE public.orders IS '订单明细（演示）';
COMMENT ON COLUMN public.orders.order_id IS '订单 ID';
COMMENT ON COLUMN public.orders.amount IS '订单金额';
COMMENT ON COLUMN public.orders.order_date IS '下单日期';
COMMENT ON COLUMN public.orders.status IS '订单状态';
COMMENT ON COLUMN public.orders.phone IS '联系电话';

INSERT INTO public.customers VALUES
  (1, '张三', '华东', '13800000001'),
  (2, '李四', '华北', '13800000002'),
  (3, '王五', '华东', '13800000003');
INSERT INTO public.orders VALUES
  (1001, 1, 120.50, DATE '2027-01-01', 'PAID', '13800000001'),
  (1002, 2, 80.00,  DATE '2027-01-02', 'PAID', '13800000002'),
  (1003, 1, 40.00,  DATE '2027-01-03', 'REFUNDED', '13800000001'),
  (1004, 3, 200.00, DATE '2027-01-04', 'PAID', '13800000003');
```

### 8.2 接入数据并同步元数据

1. **数据治理 → 数据源 → 新建数据源**：编码 `demo-pg`，名称 `演示 PostgreSQL`，类型 `PostgreSQL`，填写 JDBC 地址（如 `jdbc:postgresql://host.docker.internal:5432/demo`）与用户名/密码，启用，保存。
2. 在列表点击「测试连接」，确认成功；点击「同步」，选择 `public` schema，开始同步。
3. 打开 **资产目录**，应能看到 `public.customers`、`public.orders` 两个物理表及列注释。可在此为 `public.orders.phone` 等敏感列分配 `L3` 敏感级别（分类分级只是元数据）。

### 8.3 创建宽表并物化

1. **数据治理 → 模型与宽表 → 新建模型**：模型编码 `dws_orders_wide`，名称 `订单宽表`，资产类型 `WIDE_TABLE`，启用；目标数据源选择 `demo-pg`，目标 schema `public`，目标表名 `dws_orders_wide`；定义 SQL：

```sql
SELECT o.order_id, c.customer_name, c.region, o.amount, o.order_date, o.status
FROM public.orders o
JOIN public.customers c ON c.customer_id = o.customer_id
```

2. 保存后在「字段管理」添加字段：`order_id`（BIGINT，来源列选择 `orders.order_id`）、`customer_name`（VARCHAR(64)，来源列 `customers.customer_name`）、`region`（VARCHAR(32)，来源列 `customers.region`）、`amount`（NUMERIC(12,2)，来源列 `orders.amount`）、`order_date`（DATE，来源列 `orders.order_date`）、`status`（VARCHAR(16)，来源列 `orders.status`）。
3. 返回列表点击「物化」。等待构建完成（列表/构建历史状态变为成功）；系统会在 `public` 下创建 `dws_orders_wide`，写入 4 行数据，补充表/列注释、刷新元数据并建立血缘。
4. 打开 **资产目录**，确认 `public.dws_orders_wide` 物理资产已出现（列/注释/血缘可查看）。

### 8.4 数据集、探索与仪表盘

1. **探索分析 → 数据集 → 新建数据集**：编码 `orders_wide_ds`，名称 `订单宽表分析`，查询基座资产选择物化后的物理表 `public.dws_orders_wide`（或已物化的宽表资产，按页面可选列表为准），启用；保存后在「字段管理」把所需列添加为字段（如 `region`、`status`、`amount`、`order_date`），保存。
2. 打开 **自助探索**，选择 `orders_wide_ds`，勾选 `region`、`status`、`amount`、`order_date`，点击「查询」，验证 4 行数据；可添加筛选（如 `status = PAID`）、排序，点击「保存模板」保存为 `按状态查看订单`。
3. **多维模型 → 新建 Cube**：编码 `orders_wide_cube`，名称 `区域销售分析`，绑定数据集 `orders_wide_ds`；维度：`region`（来源 `region`）、`status`（来源 `status`）；指标：`order_amount`（来源 `amount`，`SUM`）、`order_count`（来源 `order_id` 或任一字段，`COUNT`）；保存后点击「查询预览」，按 `region` 查看 `order_amount`。
4. **仪表盘 → 新建仪表盘**：编码 `orders_overview`，名称 `订单总览`；添加组件「区域销售额」（图表类型 `BAR`，Cube `orders_wide_cube`，维度 `region`，指标 `order_amount`），可再加表格组件；保存后点击「预览」。

### 8.5 数据产品、申请与交付

为了演示生产/审核/消费分离，建议至少创建以下账号（可在「用户管理」中创建并分配角色；权限码见第 10 节）：

| 账号（示例） | 建议角色与权限 | 用途 |
|---|---|---|
| `producer` | 产品管理权限（`market:product:create/update/submit/read` + 数据集读） | 创建并提交产品 |
| `reviewer` | `market:product:review`、`market:request:approve/reject` 等 | 审核产品、审批申请（不能审核自己提交的产品/申请） |
| `consumer` | `market:product:read`、`market:request:create/read/cancel`、`market:grant:read`、`market:delivery:query/export`、`menu:market:*` | 申请并消费数据产品 |

1. `producer`（或 admin）在 **产品管理 → 新建产品**：编码 `orders_wide_product`，名称 `订单宽表数据产品`，交付方式同时勾选 `API` 与 `FILE`，绑定数据集 `orders_wide_ds`，允许字段选择 `region`、`status`、`amount`、`order_date`，保存后点击「提交审核」。
2. 以 `reviewer` 登录，在 **产品管理** 点击「审核」→「通过并上架」，产品状态变为 `PUBLISHED`，生成版本快照。
3. 以 `consumer` 登录，打开 **产品目录**，找到产品 →「申请使用」，填写用途与期望到期时间并提交。
4. 以 `reviewer` 登录，在 **申请审批 → 审核队列** 批准申请（可填到期时间/意见）；系统自动生成授权。
5. `consumer` 回到 **产品目录 → 在线查询**：选择字段、筛选/排序，查看结果；或点击「导出 CSV」（FILE 交付）下载文件。可在「授权管理 → 我的授权」查看/撤销授权。
6. 以管理员查看 **审计日志**：可看到 `MKT_PRODUCT_SUBMIT`、`MKT_PRODUCT_REVIEW`、`MKT_APPLICATION_CREATE`、`MKT_APPLICATION_APPROVE`、`MKT_GRANT_CREATE`、`MKT_DELIVERY_QUERY`、`MKT_DELIVERY_EXPORT` 等。

### 8.6 数据权限示例（DENY / MASK）

1. 先用 `public.orders`（物理表）创建一个数据集（例如 `orders_raw_ds`，字段包含 `order_id`、`amount`、`status`、`phone`），用于验证物理表列策略。
2. 在 **系统管理 → 数据策略 → 新建数据策略**：
   - 主体类型 `ROLE`，主体选择 `ANALYST` 角色（先创建该角色及对应用户）；
   - 资源类型 `COLUMN`，资产选择 `public.orders`，列选择 `phone`；
   - 动作 `QUERY`，效果 `MASK`，脱敏方式 `PARTIAL`，启用，保存。
3. 用 `ANALYST` 角色用户登录，在自助探索查询 `orders_raw_ds`：`phone` 列应显示为脱敏值并标注「已脱敏」；再配置一条 `EXPORT` 动作的 `DENY`（或 `MASK`）策略，验证导出结果遵循 EXPORT 策略（DENY 字段不会出现在导出中，MASK 字段按脱敏值导出）。
4. 再为 `ANALYST` 配置 `TABLE`/`DATASET` 级 DENY 或 `COLUMN` 级 DENY，验证字段被隐藏、模板中的引用被过滤、Cube 引用被拒绝等行为。
5. **注意**：MASK 不保护筛选/排序谓词，用户仍能对可见（MASK）字段做过滤/排序并可能推断原值；需要更强保护时使用 DENY 或限制字段可见性。

> 示例中的编码、字段名和名称可替换；页面上的具体可选资源以当前账号权限和实际数据为准。若某一步提示 400/409，请按错误提示检查资源是否存在、数据集是否启用、宽表是否已物化、账号权限是否满足。

---

## 9. 部署、升级与运维入口

本节只列日常使用最相关的信息；完整生产部署见 [deployment.md](development/deployment.md)。

### 9.1 生产镜像与启动

```bash
# 生产 compose 需要显式提供全部密钥与不可变镜像引用（不要使用 :latest）
docker compose -p commonbase-prod --env-file /path/to/commonbase-prod.env \
  -f compose.prod.yml up -d
```

- 启动顺序：`postgres`(healthy) → `db-init`(退出 0) → `backend`（Flyway 用迁移 owner，业务连接用 `commonbase_app`，healthy）→ `db-grants`(退出 0) → `web`。
- 常用环境变量（详见 deployment.md）：

| 变量 | 说明 |
|---|---|
| `COMMONBASE_BACKEND_IMAGE` / `COMMONBASE_WEB_IMAGE` | 不可变镜像引用（建议 `@sha256:<digest>`）；v1.0.0 镜像见发布说明 |
| `POSTGRES_PASSWORD` | 迁移/owner 数据库密码（不要注入 backend 运行环境） |
| `COMMONBASE_APP_DB_PASSWORD` | 运行账号 `commonbase_app` 密码 |
| `COMMONBASE_SECURITY_JWT_SECRET` | JWT 签名密钥（至少 32 UTF-8 字节，生产必须显式设置） |
| `COMMONBASE_SECURITY_BOOTSTRAP_USERNAME` / `_PASSWORD` | 初始管理员凭据（生产必须显式设置；创建后仍需保留配置） |
| `COMMONBASE_SECURITY_BOOTSTRAP_ROLES` | 初始管理员角色，默认 `ADMIN`，必须包含 `ADMIN` |
| `COMMONBASE_GOVERNANCE_CRYPTO_KEY` | 数据源密码加密密钥（至少 32 UTF-8 字节，生产必须显式设置且不得使用开发默认值） |
| `COMMONBASE_WEB_PORT` | Web 入口端口（默认 8080，compose.prod 仅绑定 127.0.0.1） |
| `COMMONBASE_BACKEND_IMAGE_DIGEST` | 注入 `/actuator/info` 的镜像 digest（建议传实际 backend digest） |
| `COMMONBASE_SECURITY_CLIENT_IP_TRUSTED_PROXIES` | 可信反向代理 IP/CIDR（默认空，不信任 `X-Forwarded-For`；放在 TLS/反向代理后时配置） |
| `COMMONBASE_ENGINE_EXTERNAL_DRIVERS_DIRECTORY` / `_FAIL_FAST` | 外部 Hive/Spark/Impala 驱动目录与是否 fail-fast（默认禁用驱动） |

- 健康检查：`GET /healthz`（nginx，200 `ok`）、`GET /actuator/health`（后端，UP）、`GET /actuator/info`（版本、提交、镜像 digest）。
- 生产 compose 的容器均为非 root、`read_only`、`cap_drop: ALL`、`no-new-privileges`；镜像基于固定 digest（后端 `eclipse-temurin:21-jre-jammy`；前端 `nginxinc/nginx-unprivileged:1.31.7-alpine`）。**不要启动多个 backend 实例**（Quartz/调度为单节点设计）。

### 9.2 数据库角色与升级

- **运行账号最小权限**：`commonbase_app` 只有 DML；`audit_log` 仅 `SELECT`/`INSERT`；`flyway_schema_history` 无权限；无 DDL。迁移由 owner 执行（`SPRING_FLYWAY_USER/PASSWORD`）。运行账号不能改删审计，但 owner/DBA 仍可（非 WORM 边界，见第 12 节）。
- **已发布数据库迁移 V1–V15**（只追加，不能改已应用迁移）；新库由 backend 启动自动迁移；升级前请备份。
- 存量旧 owner 单账号部署升级到 DB 角色分离：按 [deployment.md](development/deployment.md) 第 4.3 节 runbook（先 `db-init`→再启动新编排）；无 V16。
- V9 存量先走 V9→V10，再走 V10→V15；V10→V15 升级冒烟已在 `8423e76` jar 通过（V11–V15 未变更）；V9 后旧 `field_bindings` 或 V8/V9 已发布产品需要重新提交审核/发布。
- 升级/恢复前请备份 PostgreSQL 数据卷；生产数据库账号密码轮换与受管 PostgreSQL 演练需按组织流程进行。

### 9.3 日志与排障

- 容器日志：`docker compose -p commonbase-prod logs -f backend web postgres`；后端使用结构化常见 Spring Boot 日志与业务审计（审计写入数据库，可在审计日志页查）。
- 常见启动失败：缺少必填密钥、bootstrap 未包含 ADMIN、JWT secret/治理密钥使用开发默认值（prod 拒绝）、数据库连接/迁移失败、端口冲突、外部驱动 fail-fast 目录错误。按日志中的 `commonbase.*` 提示与 deployment.md 第 8 节处理。
- 审计与登录限流默认使用直接对端 IP；只有配置了 `COMMONBASE_SECURITY_CLIENT_IP_TRUSTED_PROXIES` 才使用 `X-Forwarded-For`，避免伪造 IP 绕过限流/污染审计。
- 升级/变更后核对 `/actuator/info` 的 `git.commit.id`、`build.version`、`app.imageDigest` 与部署的镜像 digest/tag 一致。

---

## 10. 权限码速查

以下列出系统预置的全部权限资源（按模块分组；共 111 项，菜单 27 项 + 操作 84 项，均为 v1.0.0 实际种子）。创建自定义角色时，在「分配权限」树中勾选所需资源；**ADMIN 角色自动拥有全部启用资源**，无需配置。

### 10.1 菜单（MENU）

- 工作台：`menu:dashboard`
- 任务调度：`menu:scheduler`、`menu:scheduler:tasks`
- 数据治理：`menu:governance`、`menu:governance:sources`、`menu:governance:catalog`、`menu:governance:models`、`menu:governance:collections`、`menu:governance:lineage`、`menu:governance:quality`
- 探索分析：`menu:analytics`、`menu:analytics:datasets`、`menu:analytics:explore`、`menu:analytics:cubes`、`menu:analytics:dashboards`
- 数据产品：`menu:market`、`menu:market:catalog`、`menu:market:products`、`menu:market:applications`、`menu:market:grants`
- 系统管理：`menu:system`、`menu:system:users`、`menu:system:roles`、`menu:system:resources`、`menu:system:audit`、`menu:system:org-trees`、`menu:system:data-policies`

### 10.2 系统与安全

- 用户：`system:user:read` 查看用户、`system:user:create` 创建用户、`system:user:update` 更新用户、`system:user:assign-role` 分配用户角色、`system:user:reset-password` 重置用户密码
- 角色：`system:role:read` 查看角色、`system:role:create` 创建角色、`system:role:update` 更新角色、`system:role:assign-resource` 分配角色权限
- 资源：`system:resource:read` 查看菜单权限、`system:resource:create` 创建菜单权限、`system:resource:update` 更新菜单权限、`system:resource:delete` 删除菜单权限
- 审计：`system:audit:read` 查看审计日志
- 组织：`system:org:read` 查看组织架构扩展
- 数据策略：`system:policy:read` 查看数据权限策略、`system:policy:create` 创建数据权限策略、`system:policy:update` 更新数据权限策略、`system:policy:delete` 删除数据权限策略

### 10.3 任务调度

- `scheduler:task:read` 查看调度任务、`scheduler:task:create` 创建调度任务、`scheduler:task:update` 更新调度任务、`scheduler:task:delete` 删除调度任务、`scheduler:task:pause` 暂停调度任务、`scheduler:task:resume` 恢复调度任务、`scheduler:task:trigger` 手动触发调度任务

### 10.4 数据治理

- 数据源：`governance:source:read` 查看数据源、`governance:source:create` 创建数据源、`governance:source:update` 更新数据源、`governance:source:delete` 删除数据源、`governance:source:test` 测试数据源连接、`governance:source:sync` 同步数据源元数据
- 资产与分类：`governance:asset:read` 查看治理资产、`governance:asset:update` 更新治理资产、`governance:classification:read` 查看分类分级、`governance:classification:manage` 管理分类分级
- 模型与宽表：`governance:model:read` 查看模型与宽表、`governance:model:create` 创建模型与宽表、`governance:model:update` 更新模型与宽表、`governance:model:delete` 删除模型与宽表、`governance:wide-table:read` 查看宽表物化记录、`governance:wide-table:build` 物化宽表
- 数据采集：`governance:collection:read` 查看数据采集、`governance:collection:create` 创建数据采集、`governance:collection:update` 更新数据采集、`governance:collection:delete` 删除数据采集、`governance:collection:run` 运行数据采集
- 数据质量：`governance:quality:read` 查看质量规则与结果、`governance:quality:manage` 管理质量规则、`governance:quality:run` 执行质量检查
- 血缘：`governance:lineage:read` 查看血缘、`governance:lineage:manage` 管理血缘

### 10.5 探索分析

- 数据集：`analytics:dataset:read` 查看数据集、`analytics:dataset:create` 创建数据集、`analytics:dataset:update` 更新数据集、`analytics:dataset:delete` 删除数据集、`analytics:dataset:query` 查询数据集、`analytics:dataset:export` 导出数据集
- 查询模板：`analytics:template:read` 查看查询模板、`analytics:template:manage` 管理查询模板
- 多维模型：`analytics:cube:read` 查看多维模型、`analytics:cube:create` 创建多维模型、`analytics:cube:update` 更新多维模型、`analytics:cube:delete` 删除多维模型、`analytics:cube:query` 查询多维模型
- 仪表盘：`analytics:dashboard:read` 查看仪表盘、`analytics:dashboard:create` 创建仪表盘、`analytics:dashboard:update` 更新仪表盘、`analytics:dashboard:delete` 删除仪表盘

### 10.6 数据产品集市

- 产品：`market:product:read` 查看数据产品目录、`market:product:create` 创建数据产品、`market:product:update` 更新数据产品、`market:product:submit` 提交产品审核、`market:product:review` 审核数据产品、`market:product:offline` 下架数据产品
- 申请：`market:request:read` 查看自己的产品申请、`market:request:create` 提交数据产品申请、`market:request:cancel` 取消自己的产品申请、`market:request:approve` 批准数据产品申请、`market:request:reject` 拒绝数据产品申请
- 授权：`market:grant:read` 查看数据产品授权、`market:grant:revoke` 撤销数据产品授权
- 交付：`market:delivery:query` 通过产品查询数据、`market:delivery:export` 通过产品导出文件

### 10.7 参考角色组合

> 角色由管理员按需创建；以下是常用组合示例，不是系统预置角色。最小权限原则：只授予完成职责所需的菜单与操作权限。

| 角色示例 | 适用人群 | 建议权限（配合对应菜单） |
|---|---|---|
| `SYS_ADMIN` / ADMIN | 平台管理员 | 全部系统管理、用户/角色/资源、数据策略、审计；可按需加调度/治理管理权限 |
| `DATA_ENGINEER` | 数据接入/建模工程师 | 数据源（`governance:source:*`，至少 read/create/update/test/sync）、资产（read/update）、分类（read/manage）、模型与宽表（`governance:model:*` + `governance:wide-table:*`）、采集（`governance:collection:*`）、质量（`governance:quality:*`）、血缘（read/manage）、调度任务（read/create/update/trigger/delete）及对应 `menu:governance*` / `menu:scheduler*`；`governance:asset:read` 用于下拉选择 |
| `ANALYST` | 数据分析师 | `menu:dashboard`、`menu:analytics*`、`menu:governance:catalog`（如需看资产）；`analytics:dataset:read/query/export`、`analytics:template:read/manage`、`analytics:cube:read/query`、`analytics:dashboard:read`、`governance:asset:read`、`governance:classification:read`；需要建模时可另给模型权限（注意受信任建模边界） |
| `PRODUCT_MANAGER` | 数据产品管理/上架 | `menu:market*`、`market:product:read/create/update/submit/offline`、`market:request:read/approve/reject`（若兼审批）、`market:grant:read/revoke`、`analytics:dataset:read`、`governance:asset:read`（用于选择字段） |
| `PRODUCT_REVIEWER` | 产品/申请审核人 | `menu:market:products`、`menu:market:applications`、`menu:market:catalog`、`market:product:read/review`、`market:request:read/approve/reject`、`market:grant:read` |
| `CONSUMER` | 数据消费者 | `menu:market`、`menu:market:catalog`、`menu:market:applications`、`menu:market:grants`、`market:product:read`、`market:request:create/read/cancel`、`market:grant:read`、`market:delivery:query`、`market:delivery:export`（不需要分析/治理权限；产品交付按自身身份执行数据策略） |
| `AUDITOR` | 审计/合规查看 | `menu:system`、`menu:system:audit`、`system:audit:read`；可按需只读查看用户/角色/资源/策略/资产 |

> 创建角色时请直接勾选权限资源，避免手工拼写错误；`ROLE_` 前缀为保留命名空间，不能用于权限编码。

---

## 11. 常见问题与排障

| 现象 | 可能原因与处理 |
|---|---|
| 登录返回 401 / 提示用户名或密码错误 | 检查用户名/密码；bootstrap 账号只在首次启动创建；管理员重置密码后使用新密码 |
| 登录返回 429，带 `Retry-After` | 失败次数触发限流（同一用户名+IP 15 分钟 5 次 / 同 IP 50 次）；等待窗口结束或换网络/由管理员排查；成功登录只清用户名+IP 计数 |
| 登录后菜单很少或没有某菜单 | 当前账号角色未分配对应 `menu:*` 与操作权限；管理员在角色管理分配后，让用户刷新认证信息/重新登录。ADMIN 隐含全部启用资源 |
| 直接打开页面提示「缺少 xxx 权限」 | 缺少该页面的 `menu:*` 权限；页面不发业务请求。联系管理员授权 |
| 操作按钮不见了 | 按钮按对应操作权限显示（如 `analytics:dataset:create`、`governance:model:update`）；也可能数据状态不满足（如停用任务不可触发） |
| 接口返回 403 | 功能权限不足，或数据策略 DENY（查询/导出字段/资源）；查看错误消息与数据策略配置 |
| 接口返回 401 | token 过期（默认 1h）、用户被停用、token 被篡改或用户不存在；重新登录或联系管理员启用账号 |
| 操作返回 409 | 常见于：资源被引用不能删除（数据源被资产引用、数据集/字段被 Cube 引用、任务有活动运行、宽表目标被占用）、产品/申请自审批、状态冲突、提交重试冲突等；按提示处理或刷新后重试 |
| 数据策略保存 400（resource/... does not exist） | USER/ROLE 主体 ID 必须是已存在的数字 ID；DATASET/TABLE/COLUMN 资源 ID 必须是存在记录的 UUID；用下拉选择或确认记录存在后再保存。历史遗留只读行不可用 PUT 重写 |
| 数据源测试连接失败 | 检查 JDBC URL、用户名/密码、网络可达性（容器视角的主机名）、数据库白名单；Hive/Spark/Impala 还需外部驱动已加载；查看同步/测试返回的脱敏错误消息 |
| 同步后资产目录为空 | 数据源未启用、schema 选择错误、源库无表、同步失败（查看「同步历史」错误）；系统 schema 会被过滤；确认账号有读取源库元数据权限 |
| Hive/Spark/Impala 查询报 `DRIVER_UNAVAILABLE` | 部署未挂载对应驱动或目录未设置 `COMMONBASE_ENGINE_EXTERNAL_DRIVERS_DIRECTORY`；检查启动诊断日志；核对驱动版本（Spark2 需 Hive JDBC 1.2.1，Spark3 需 2.x，Hive4 需 4.0.1，Impala 需 Cloudera 2.6.33 并确认许可） |
| Spark 2 元数据字段为 null 或看不到分区列 | Spark 2 Thrift Server 回退限制：`nullable` 未知、不报告分区列、索引为空；属预期行为。其他环境（Spark3/Hive）走标准 JDBC 元数据 |
| 数据集无法查询/探索页提示不可用 | 数据集被停用；基座资产停用/失效；逻辑模型缺执行数据源/定义 SQL；宽表未物化；或当前账号被 DENY 了全部字段 |
| 查询结果字段少了 / 显示「已脱敏」 | 数据策略 DENY 会隐藏字段；MASK 会脱敏返回并标注。注意 MASK 不保护筛选/排序谓词 |
| 导出 CSV 失败/字段少 | 需要 `analytics:dataset:export`（或产品的 `market:delivery:export` + FILE 交付 + 有效授权）；DENY 字段不会导出，MASK 字段按脱敏值导出；产品 FILE 导出按 `EXPORT` 字段视图 |
| 产品无法编辑/上架/交付 | 产品仅 `DRAFT`/`OFFLINE` 可编辑；`PUBLISHED` 需先下架；审核人不能审核自己创建/提交的产品；发布后字段快照与数据集不一致会 409，需重新提交/发布；授权必须 ACTIVE 且未过期，产品必须 PUBLISHED 且交付方式匹配 |
| 申请无法审批 | 不能审批自己的申请；产品必须处于已上架状态；期望到期时间已过期会被拒绝；需要 `market:request:approve/reject` 权限 |
| 调度任务立即触发返回冲突 | 任务被停用，或 `DISALLOW` 策略下已有 QUEUED/RUNNING 运行；等待运行结束后重试；不会修改任务定义 |
| 调度任务删除失败（409） | 存在 QUEUED/RUNNING 的活动运行；等待/暂停/取消后再删除 |
| 定时任务没按预期触发 | 检查时区、Cron 6/7 字段、启用/暂停状态、Misfire 策略；查看「下次触发」与运行历史；`DISALLOW` 会阻塞重叠触发；应用重启/时钟变更后由启动恢复/对账处理 |
| 重启后遗留运行显示 FAILED | 周期对账会把无活跃 worker 的陈旧 RUNNING 标记失败并写 ERROR 日志（保守策略，不自动重试以避免副作用重复）；请手动重新触发或等待重试策略 |
| 审计日志页面看不到记录 | 需要 `system:audit:read`；筛选动作必须精确匹配（如 `SCHEDULER_TASK_TRIGGER`）；日期为本地日期且含结束日；审计动作由各操作/后端事件产生 |
| 审计日志被修改/删除？ | 运行账号 `commonbase_app` 无 UPDATE/DELETE/TRUNCATE 权限；但数据库 owner/DBA/超级用户可修改（非 WORM）；审计不可篡改边界见第 12 节 |
| 升级后旧数据产品交付 409 | 旧版本缺少字段绑定快照或数据集字段已变更：重新提交审核/发布产品（生成新版本快照）后再申请/交付；详见 6.1 与 [deployment.md](development/deployment.md) 升级 runbook |
| 页面白屏/接口超时 | 默认请求超时 30s、长操作（查询/导出/物化等）120s；检查 backend/web 日志与网络；刷新页面/重新登录；若 401/403 按登录/权限处理 |
| 需要重置管理员密码 | 由具备 `system:user:reset-password` 权限的管理员在「用户管理」中重置；或按 [deployment.md](development/deployment.md) 的运维流程处理。bootstrap 凭据仅用于首次初始化，不会重置已有用户密码 |

> 说明：管理员密码重置应通过应用 UI/API 进行；生产环境请把 bootstrap 密码保存在密钥管理系统，避免明文留在 shell 历史/env 文件。

---

## 12. 已知限制与边界

以下为 v1.0.0 的如实边界（完整清单见 [v1.0.0 发布说明](releases/v1.0.0.md) 第 6 节与 [deployment.md](development/deployment.md) 第 9 节）；这些不是“配置可开启”的功能：

1. **部署形态**：仅单组织、单实例、单节点；不要启动多个 backend（Quartz 单节点、无集群、无 engine-worker）；多节点、Kubernetes、HA/主备、Phase 9 外部适配器均未开工。
2. **范围外组件**：HBase、Phoenix、列式数据库、Kylin、CDC/增量采集/增量宽表、SeaTunnel 等不在 v1；宽表仅全量重建。
3. **大数据引擎与驱动**：真实验收覆盖 Spark 2.4.8 / Spark 3.4.4 / Hive 4.0.1 / Impala 4.5.3（Spark 3.5/4、Kerberos/SSL/认证、非 default schema 未测）；Spark 2 必须 Hive JDBC 1.2.1 + Hadoop 2.7.3 jars，Spark 3.4 使用 Hive JDBC 2.3.9（3.1.3 交叉通过），Hive 4 使用 Hive JDBC 4.0.1，Impala 使用 Cloudera JDBC 2.6.33.1062（较旧）；Spark 2 元数据回退的 `nullable=null`、不报分区列、索引为空；外部驱动需部署方自备并确认许可。
4. **MySQL/采集/宽表**：MySQL 目标 DATETIME 小数秒会截断（`DATETIME(0)`）；非 InnoDB 仅验证 MyISAM 被拒绝；lctn=2、MySQL 9.x 未测；部分 MySQL 类型（ENUM/SET/TINYTEXT/MEDIUMTEXT/TINYBLOB 等）未逐一真实往返；`TIMESTAMPTZ` 等不兼容组合 fail-closed；采集 APPEND 为至少一次语义；质量/审计对全局 `DriverManager.setLoginTimeout` 仍有既有依赖。
5. **数据策略**：仅列/表/数据集级，无行级安全；`ORG_NODE` 无可创建入口/无存在性校验；资源存在性校验只判存在不判启用/归属；策略版本摘要为 PostgreSQL 原生 O(N) 扫描、64 位截断；`MASK` 不保护筛选/排序谓词（可推断原始值，属已接受设计边界）；遗留不支持行只读，UI 无删除入口（仅 API 删除）；`DataPolicyResourceValidator` SPI 在部分部署中可选（完整应用已装配 analytics/governance validator）。
6. **审计**：最小权限仅限制应用运行账号；数据库 owner/DBA/超级用户可修改、删除、截断或 DROP；无触发器、哈希链、WORM、独立审计库、SIEM、自动归档/保留策略；应用账号可 INSERT 任意审计行；高并发 401 可能放大 `AUTHENTICATION_FAILED` 写入；`token_expired` 依赖框架异常文案；`X-Request-Id` 为客户端提供。审计不记录密码/token/数据值。
7. **认证/账号**：仅用户名+密码 + JWT（无 SSO/LDAP/OIDC/MFA/刷新 token）；无自助注册/找回密码/邮件通知；登录限流为单实例内存计数；无用户/角色删除 API，只能停用；密码策略为长度 12–72 UTF-8 字节 + 非用户名 + 非常见弱密码（无组合规则）；bootstrap 凭据与 JWT/治理密钥必须在每次启动时保持配置。
8. **组织树/数据产品**：无默认组织树 provider；产品/申请无站内信/邮件通知；已发布版本字段快照与数据集不一致时需重新发布；旧版本无快照 fail-closed；产品/版本没有页面删除入口（以下架/重新发布管理）；自审批禁止。
9. **调度**：单节点；无法阻止多进程直连同一数据库；超龄 RUNNING 不自动重试；升级前历史 121–128 字符 cron 行不会自动清理；Quartz 集群、跨节点恢复、任务依赖编排不在 v1。
10. **前端/浏览器**：自动化 E2E 在系统 Chrome 159（Chromium）验证；Firefox/WebKit、移动端未验证；前端初始 bundle 约 1.07 MB（超出 Vite 500 KB 警告，属已知性能提示）；E2E 未接入 CI；登录后菜单/按钮随权限动态显示，若直接访问无权限 URL 会提示缺少权限而非 403 页面。
11. **供应链/许可**：Trivy 仅扫描 OS 包（Trivy Java DB 未下载）；依赖语言层由 OSV + 厂商/CVE 核对覆盖（OSV 存在 Maven 映射缺口）；无 SBOM、镜像签名/provenance；Maven 无 wrapper/依赖锁定/校验和强制；Node 开发镜像非 root/多架构仅开发环境；`apk upgrade` 未固定 APKINDEX 快照，重建后应重新扫描；`THIRD-PARTY-NOTICES.md` 为工程汇总，非法律意见，OS 包未逐项列入。
12. **部署/升级**：容器镜像仅 `linux/amd64`；未在外部受管 PostgreSQL、生产规模数据/HA/备份恢复、DBA 变更窗口演练；V10→V15 升级冒烟在 `8423e76` jar 通过（V11–V15 未变更），最终 GA 镜像仅做新装 DB 角色冒烟；存量旧 owner 升级 runbook 用同一 `docker/db` 脚本验证通过；最终 GA 镜像未单独重跑 V10→V15/存量升级；V9 先升 V10 再升 V15，未单独做 V9→V15 一次性冒烟。GHCR 发布以 Release 运行与 digest 产物为准；本机凭据无 `read:packages`，未独立 `docker pull` GHCR 复核。
13. **其他低优先项**：L/S 级低优先项未逐条处理；无公开 REST API OpenAPI 文档（以代码/页面为准）；本地化仅中文；无移动端适配；无外部通知/告警集成。

---

## 13. 相关文档

- [v1.0.0 发布说明](releases/v1.0.0.md)：GA 声明、验证矩阵、升级/部署注意、已知限制与 GHCR 发布记录
- [生产镜像、版本追溯与发布](development/deployment.md)：数据库角色、启动顺序、环境变量、升级 runbook、供应链与排障
- [环境规划](development/environments.md)：开发/测试/生产环境、测试库门禁、真实环境验收
- [外部 JDBC 驱动加载](development/external-jdbc-drivers.md)：Hive/Spark/Impala 驱动目录、白名单、版本与限制
- [v1 能力清单](requirements/capability-matrix.md)：各阶段能力与验证状态
- [系统与权限底座（Phase 2）](architecture/phase-2.md)、[调度（Phase 3/7）](architecture/phase-3.md)、[数据治理（Phase 4/7）](architecture/phase-4.md)、[计算引擎（Phase 5）](architecture/phase-5.md)、[探索分析（Phase 6）](architecture/phase-6.md)、[数据产品集市（Phase 8）](architecture/phase-8.md)
- [审计与日志设计](architecture/audit-logging.md)
- [数据库建库建表规范](development/database-standards.md)
- [README](../README.md) / [ROADMAP](../ROADMAP.md)

---

**文档维护**：本指南会随版本更新；如页面文案、权限码或行为与文档不一致，以当前部署版本的页面/接口行为与 [v1.0.0 发布说明](releases/v1.0.0.md) 为准，并欢迎提交文档修正。
*** End Patch
