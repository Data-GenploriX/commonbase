# Phase 6：探索分析纵向闭环

## 目标

Phase 6 完成 v0.1 的第一条可验收业务闭环：

`登录 → 数据源 → 元数据/模型 → 列级授权 → 查询 → 脱敏/拒绝 → CSV 导出 → 审计`

并进行基础多维探索和仪表盘。Phase 6 结束前不宣称 v0.1 可用。

## 范围决策（实现口径）

- 6A 数据集先绑定**可执行的物理表/物理视图**（`PHYSICAL_TABLE` / `PHYSICAL_VIEW`）。
  - Phase 4 的 `LOGICAL_MODEL` / `WIDE_TABLE` 仍主要是治理定义：逻辑模型没有统一执行数据源绑定，宽表尚未物化；本阶段不假装可查询。模型/宽表执行接入与 Phase 7 物化一起做。
  - 多表关联可通过源端物理视图实现。
- 6A 字段直接映射治理列并支持字段显示别名；**不开放任意 SQL 表达式计算字段**（避免表达式引用未绑定列绕过权限）；计算字段留到后续阶段。字段别名同时是查询结果列名，统一限制为最多 **63 UTF-8 字节**（PostgreSQL 标识符上限），超过返回 400，避免超长别名在不同数据源被截断/冲突。
- 6A 做普通明细查询、筛选、排序、分页、查询模板、CSV 导出。
- 6B 做 Cube（维度/指标/聚合查询）与仪表盘（表格/折线/柱状，ECharts），基于 6A 数据集。
- HBase/Phoenix/列式数据库不在 v1（后续评估）；行级权限、质量执行、采集/宽表物化不在本阶段。
- 继续遵守：不引入 Redis、不新增自研 Logger、数据库表/列/数据库注释齐全、无旧品牌、不伪造数据。
- Phase 6 不新增自定义数据库迁移序号冲突：迁移为 `V6__analytics.sql`。

## 模块边界

- `commonbase-analytics` 依赖 `commonbase-engine`、`commonbase-governance`、`commonbase-system`。
- `commonbase-analytics` 负责：
  - 数据集、字段、查询模板、Cube、仪表盘定义
  - 服务端 SQL 生成、字段映射、权限路径构建
  - 通过 `QueryService` 执行查询/导出（不直接访问外部数据源）
  - 通过 `CatalogService` / 仅读 JDBC 查询治理资产与列
  - 不直接写 `gov_*` 表；不复制权限评估逻辑
- `commonbase-engine` 负责执行、流式结果、超时/取消、DENY/MASK、CSV、审计。
- 前端只新增分析页面；治理页面保持 Phase 4 行为。

## 权限资源与菜单

V6 已种子：

- 菜单：`menu:analytics`、`menu:analytics:datasets`、`menu:analytics:explore`、`menu:analytics:cubes`、`menu:analytics:dashboards`
- API 权限：
  - `analytics:dataset:read|create|update|delete|query|export`
  - `analytics:template:read|manage`
  - `analytics:cube:read|create|update|delete|query`
  - `analytics:dashboard:read|create|update|delete`

控制器使用 `@PreAuthorize`；列表/详情/查询返回字段按当前用户数据权限过滤/标记；`DENY` 字段不返回。

## 数据权限路径（冻结）

对数据集字段：

```
[ResourceRef("DATASET", datasetId),
 ResourceRef("TABLE", assetId),
 ResourceRef("COLUMN", sourceColumnId)]
```

- 数据策略可绑定到 DATASET、TABLE（物理资产 UUID）或 COLUMN（治理列 UUID）。
- 查询/导出时每个涉及的列都生成 `QueryColumnBinding`：
  - SELECT 字段：`outputName` 为数据集字段名；
  - 仅用于筛选/排序的字段：`outputName = null`（DENY 仍拒绝）；
  - `resourcePath` 使用上面的路径。
- **MASK 的 filter/sort 推断边界（已接受设计边界）**：MASK 仅保护返回列/CSV 输出值；筛选/排序谓词仍对原始列求值，拥有查询权限的用户可以对 MASK 字段做等值/范围/排序/分页并观察返回结果，从而推断被脱敏原值。`outputName=null` 的筛选/排序绑定会评估策略并写 `POLICY_MASK`，但不会对谓词脱敏。v1 不重写谓词、不宣称抗推断；需要更强保护应配置 DENY 或限制查询权限/不暴露该字段。数据集查询/导出、模板、Cube 与集市交付均复用该链路；详见 [phase-5.md](phase-5.md)。
- 数据集详情对当前用户用 QUERY action 评估每个字段：
  - DENY：不返回该字段；
  - MASK：返回该字段并设 `masked=true`、`maskType`；
  - ALLOW：正常。
- 导出由 `QueryService.exportCsv` 用 EXPORT action 重新评估，不能被 QUERY 结果绕过。
- 查询响应中 columns 的 `masked` 来自引擎结果列；不返回敏感原值。
- 写侧（字段同步保护）：`PUT /datasets/{id}` 带 `fields` 时，若当前用户对现有任一字段按上述完整路径评估 QUERY 为 DENY，则整个 `fields` 同步被拒绝（409，提示字段被数据策略隐藏）；隐藏字段不得被误删或改写。仅更新 `name/description/enabled` 的纯元数据请求不受此限制。
- 写侧（字段引用物理列）：创建/更新字段时，对目标列按 `[ResourceRef("TABLE", assetId), ResourceRef("COLUMN", sourceColumnId)]`（不含 DATASET 段）评估 QUERY，DENY 返回 403，阻止拥有 `analytics:dataset:create/update` 的用户把被拒绝的物理列加入数据集。
- **DATASET 级策略边界（已知限制）**：DATASET 级策略是“数据集范围”策略，绑定在具体数据集 UUID 上，只在查询/导出/详情/字段同步（完整路径）中生效；它不能阻止拥有 `analytics:dataset:create` 的用户基于同一物理资产创建新数据集，或引用未被 TABLE/COLUMN 级策略拒绝的物理列。要约束数据集构建者，必须配置 TABLE 或 COLUMN 级策略；本阶段不在 V6/建表层面实现创建期数据权限。
- 被 Cube 引用的字段：`sourceColumnId` 不可变更（409），`name/description` 仍可修改；删除仍返回 409。
- V6 的 `ana_dataset_field(dataset_id, name)` 唯一约束为大小写敏感；应用层按大小写不敏感判重，并在更新/删除时对数据集行加 `SELECT ... FOR UPDATE` 锁，串行化同一数据集的字段同步，避免并发产生仅大小写不同的重复字段（不改 V6；不同数据集之间的字段名互不影响）。

## 数据库（V6）

表：`ana_dataset`、`ana_dataset_field`、`ana_query_template`、`ana_cube`、`ana_cube_dimension`、`ana_cube_measure`、`ana_dashboard`、`ana_widget`。

约束与注释见 `V6__analytics.sql`。本阶段不修改 V5 或治理/引擎表。

## 6A API（`/api/v1/analytics`）

统一错误体 `{error,message}`；分页 `{items,total,page,size}`；创建返回 201；删除返回 204。

### 数据集

- `GET /datasets?keyword=&enabled=&page=&size=` → `PageResult<DatasetView>`
- `GET /datasets/{id}` → `DatasetDetailView`（字段按当前用户数据权限过滤）
- `POST /datasets` → 201
  - body：`{code,name,description,assetId,enabled?,fields:[{name,description?,dataType?,sourceColumnId}]}`
  - `name`（字段别名）≤ 63 UTF-8 字节；`sourceColumnId` 必须属于基座资产且有效；当前用户对目标 `[TABLE, COLUMN]` 路径为 QUERY DENY 时返回 403。
- `PUT /datasets/{id}` → `DatasetDetailView`
  - body：`{name?,description?,enabled?,fields?}`；code、assetId 不可改
  - `fields` 存在时同步字段：带 `id` 表示保留/更新已有字段；不带 `id` 新增；缺失的旧字段删除。字段被 Cube 引用时删除返回 409。
  - 当前用户对现有任一字段 QUERY 评估为 DENY 时，整个 `fields` 同步返回 409；目标列 `[TABLE, COLUMN]` 路径 DENY 返回 403（详见“数据权限路径”）。
  - 被 Cube 引用的字段不允许变更 `sourceColumnId`（409）；`name/description` 仍可改。
  - 字段 `sourceColumnId` 必须属于当前基座资产。
  - `ANA_DATASET_CREATE/UPDATE` 审计 detail 记录 `fieldAddedCount/fieldUpdatedCount/fieldRemovedCount` 及 `fieldAdded/fieldUpdated/fieldRemoved` 的 `fieldId:sourceColumnId` 列表（超过 1000 字符有界截断并标注剩余数量）。
- `DELETE /datasets/{id}` → 204；被模板/Cube 引用时的语义由实现统一为 409/级联并在测试中固定；至少被 Cube 引用必须 409。
- `POST /datasets/{id}/query`
  - body：`{fields:[fieldId...], filters?:[{fieldId,operator,value?}], sort?:[{fieldId,direction}], page?:1, size?:50}`
  - operator：`EQ`、`NE`、`GT`、`GTE`、`LT`、`LTE`、`LIKE`、`IN`、`IS_NULL`、`IS_NOT_NULL`
  - `fields` 必填非空，字段必须属于数据集；重复字段、未知字段 400。
  - 响应：`{columns:[{name,typeName,jdbcType,masked}], rows:[[...]], page, size, truncated}`
  - 查询始终走 `QueryService.execute` + `QueryAction.QUERY`。
  - `size` 1..200，且不得超过引擎 `commonbase.engine.max-rows`（默认 1000）；超过时返回 400，避免引擎静默截断导致返回短页。
- `POST /datasets/{id}/export`
  - body：`{fields:[...], filters?, sort?}`；返回 `text/csv; charset=UTF-8`，附 `Content-Disposition`。
  - 走 `QueryService.exportCsv` + `QueryAction.EXPORT`；CSV 使用 Phase 5 脱敏/中和/审计。GA 收尾将公式中和扩展到前导空白/控制字符后的 `=`/`+`/`-`/`@`（`CsvFormatTest` 5/5，包含在最终 clean verify 中）；非基础 JDBC 类型导出保真度限制见 [phase-5.md](phase-5.md)（仅 BigDecimal plain、byte[] Base64，其余 `String.valueOf`）。
- **导出上限**：沿用引擎默认 `commonbase.engine.max-rows=1000`（本阶段不修改引擎默认值）；超过上限的行不会进入 CSV。成功响应通过 `X-Export-Max-Rows` 响应头暴露本次上限；是否截断由引擎在 `EXPORT` 审计 detail 中记录 `truncated=true/false`。前端探索页提示“最多导出 1000 行，超出请缩小筛选范围”，并在响应头存在时显示实际上限。
- 数据集查询/导出必须使用预编译参数构造筛选值；只对白名单字段、白名单操作符构建 SQL；SQL 标识符按方言加引号。

### 查询模板

- `GET /templates?datasetId=&keyword=&page=&size=` → `PageResult<QueryTemplateView>`
- `GET /templates/{id}` → `QueryTemplateView`
- `POST /templates` → 201
  - body：`{datasetId,name,description?,definition}`；definition 是 JSON 对象，含 `fields`、`filters`、`sort`，校验字段存在
- `PUT /templates/{id}` → `QueryTemplateView`
  - body：`{name?,description?,definition?}`
- `DELETE /templates/{id}` → 204
- 权限：`analytics:template:read` / `analytics:template:manage`；审计动作：`ANA_TEMPLATE_CREATE/UPDATE/DELETE`。
- 模板只保存查询方案，不执行 SQL，不改变数据权限。
- **返回边界（按当前用户过滤）**：模板读取（list/get 以及 create/update 响应）按当前用户 QUERY 数据权限过滤 `definition`：被 DENY 的字段从 `fields` 移除，引用这些字段的 `filters`/`sort` 项同时移除；MASK 字段保留；已不属于数据集的过期字段 ID 也移除。数据库存储的 `definition` 不变，真正查询/导出时仍由引擎重新评估；模板端点权限仍只要求 `analytics:template:read/manage`（不额外要求 `analytics:dataset:read`），这是本阶段固定的边界。

## 6B API（`/api/v1/analytics`）

### Cube

- `GET /cubes?keyword=&enabled=&page=&size=` → `PageResult<CubeView>`
- `GET /cubes/{id}` → `CubeDetailView`
- `POST /cubes` → 201
  - body：`{code,name,description?,datasetId,enabled?,dimensions:[{name,fieldId,description?}],measures:[{name,fieldId,aggregation,description?}]}`
  - `aggregation`：`SUM`、`COUNT`、`AVG`、`MIN`、`MAX`
  - 维度/指标字段必须属于 Cube 的 dataset；名称唯一；至少一个维度或指标（实现可要求维度非空，需测试固定）。
- `PUT /cubes/{id}` → `CubeDetailView`
  - body：`{name?,description?,enabled?,dimensions?,measures?}`；code、datasetId 不可改
  - dimensions/measures 数组带 `id` 保留/更新，不带 `id` 新增；缺失旧项删除。被 `ana_widget` 配置引用时删除不作级联，查询时按缺少维度/指标返回 400（实现需有明确错误）。
- `DELETE /cubes/{id}` → 204；被仪表盘组件引用时返回 409。
- `POST /cubes/{id}/query`
  - body：`{dimensions:[dimensionId...], measures:[measureId...], filters?:[{fieldId,operator,value?}], page?:1, size?:50}`
  - 维度/指标必须属于该 Cube；至少一个维度或指标；过滤字段必须是 Cube 所属数据集的字段。
  - SQL 生成：维度 GROUP BY，指标聚合；预编译过滤；走 `QueryService`，复用列权限/脱敏/审计。
  - 响应同数据集查询：`{columns, rows, page, size, truncated}`。
  - 查询结果列名使用维度/指标名称；columns `masked` 来自引擎。
- 权限：`analytics:cube:read/create/update/delete/query`；审计 CRUD 动作 `ANA_CUBE_CREATE/UPDATE/DELETE`。

### 仪表盘

- `GET /dashboards?keyword=&enabled=&page=&size=` → `PageResult<DashboardView>`
- `GET /dashboards/{id}` → `DashboardDetailView`（含 widgets，按 positionY/positionX 排序）
- `POST /dashboards` → 201
  - body：`{code,name,description?,enabled?,widgets?:[{title,chartType,cubeId,dimensions:[dimensionId...],measures:[measureId...],positionX?,positionY?,width?,height?}]}`
  - `chartType`：`TABLE`、`LINE`、`BAR`
  - 校验 cube 存在/启用、维度/指标属于 cube。
- `PUT /dashboards/{id}` → `DashboardDetailView`
  - body：`{name?,description?,enabled?,widgets?}`；widgets 带 `id` 保留/更新，不带 `id` 新增，缺失旧项删除；code 不可改。
- `DELETE /dashboards/{id}` → 204。
- 仪表盘不提供额外查询接口：前端逐个组件调用 Cube 查询 API，权限/脱敏/审计由 Cube 查询走 `QueryService`。
- 权限：`analytics:dashboard:read/create/update/delete`；审计 `ANA_DASHBOARD_CREATE/UPDATE/DELETE`。

## 前端

新增 `/analytics` 重定向 `/analytics/datasets`；子页面：

- `/analytics/datasets`：数据集列表、新建、编辑、字段管理、模板管理（可抽屉/弹窗）
- `/analytics/explore`：选数据集、选字段/筛选/排序、查询、表格结果、加载/保存模板、导出 CSV
- `/analytics/cubes`：Cube 列表、维度/指标配置、查询预览
- `/analytics/dashboards`：仪表盘列表、编辑组件、预览（ECharts：表格/折线/柱状）
- 菜单来自 `/me` 的 `menu:analytics:*`；按钮按对应 `analytics:*` 权限码控制；无页面权限不请求。
- 基座资产选择只列 `PHYSICAL_TABLE` / `PHYSICAL_VIEW`（来自治理资产 API）。
- 数据集详情字段应按后端过滤后的字段显示；脱敏字段标注。
- CSV 导出通过带 Authorization 的 POST 下载；不使用裸 SQL 输入框。
- 图表建议引入 ECharts；若安装/构建受阻需报告并采用可用替代，不得伪造完成。

## 审计

- 数据集/模板/Cube/仪表盘 CRUD：`ANA_DATASET_*`、`ANA_TEMPLATE_*`、`ANA_CUBE_*`、`ANA_DASHBOARD_*`
- 数据集字段同步另记录 added/updated/removed 的 `fieldId:sourceColumnId`（有界）；导出上限/截断见 `X-Export-Max-Rows` 与引擎 `EXPORT` 审计的 `truncated`。
- 查询/导出：由 Phase 5 引擎记录 `QUERY`/`EXPORT`、`POLICY_DENY`、`POLICY_MASK`
- 审计 detail 不放 SQL 参数、密码、结果值。

## 测试与验收

- 既有 339 个测试继续通过。
- 6A：
  - 数据集 CRUD/字段稳定 ID/字段删除保护/查询模板 CRUD/definition 校验
  - 真实 PostgreSQL 物理表数据集查询：字段、筛选（各操作符）、排序、分页、空结果、`truncated`、参数绑定
  - DENY/MASK：受限用户查询；DENY 字段不在详情和查询；MASK 结果/导出一致
  - CSV 导出：权限、脱敏、表头/行、审计
  - 真实端到端闭环：创建/准备数据源→元数据/资产→数据集→用户/角色/策略→查询→脱敏/拒绝→导出→审计
  - SQL 注入/非法字段/非法操作符/越权字段校验
  - 写侧保护：隐藏字段存在时 fields 同步 409、纯元数据更新仍可成功；Cube 引用字段 sourceColumnId 不可改（409）但可改名；创建/更新字段对 TABLE/COLUMN 路径 DENY 返回 403；DATASET 级策略的范围边界有测试固定
  - 字段别名 63 UTF-8 字节上限（新增/重命名/多字节）；字段同步审计含 added/updated/removed 的 `fieldId:sourceColumnId`
  - 模板返回 definition 按当前用户过滤隐藏字段/筛选/排序；MASK 字段保留；存储不变
- 导出响应头 `X-Export-Max-Rows` 与 `EXPORT` 审计 `truncated`；`QueryPageExecutor` 对超引擎 maxRows 的分页返回 400
- GA 收尾边界：MASK 不抗 filter/sort 推断（已接受设计边界）；CSV 公式中和覆盖前导空白/控制字符（5/5，包含在最终 clean verify 中）；非基础 JDBC 类型导出保真度有限；审计无自动保留/归档（见 [audit-logging.md](audit-logging.md)）
  - 测试 schema/表/列带注释并清理
- 6B：
  - Cube CRUD、维度/指标校验、聚合查询（SUM/COUNT/AVG/MIN/MAX）、过滤、分页、权限/脱敏
  - 仪表盘 CRUD、widget 校验、删除保护、组件配置
- 前端：`npm run build` 通过；治理页面回归可用；旧品牌扫描 0。
- **GA 收尾前端 L4（2026-12-31/2027-01-01）**：HTTP 默认 30s 超时（长请求显式 120s + AbortSignal）；按 `expiresIn` 定时清理过期会话；用户菜单键盘可访问（Enter 打开、方向键/Escape、键盘刷新认证信息与退出）；`submitForm` 锁前移；`VITE_API_BASE_URL` 同源/CORS 说明已明确（默认同源部署，跨源需自行配置 CORS）。Vitest **11 文件/175 tests**、type-check、build 通过；初始 chunk 约 1,067 kB 仍有 >500 kB 警告。真实浏览器 Playwright（系统 Chrome 159，最终 GA jar）**12/12** 通过：登录/401/429 限流/刷新/退出、会话过期、多标签登出同步与 token 替换、数据策略 CRUD+双击单 POST+遗留只读行+翻页竞态、只读账号/403、键盘菜单、22 页面冒烟。未覆盖 Firefox/WebKit、非本地部署与 CSP 全路径。
- 无 Redis 启动；测试库/开发库表列注释 0 缺失。

## 不做

- 逻辑模型/宽表的执行绑定/物化（Phase 7）
- 任意计算字段/自由 join SQL
- 行级权限执行
- XLSX 导出
- 实时看板/通知/下载中心
- 质量执行、采集、数据产品/交易
- engine-worker/多节点/集群（Phase 9，未开工；v1 仅单节点单实例）
- 旧 REST 引擎适配
- HBase/Phoenix/列式数据库（不在 v1，后续评估）
