# Phase 8：数据产品集市

> **第二波 M5/M6a + GA 收尾状态（2027-01-01，v1.0.0 GA 已达成）**：`field_bindings` 升级为 schema v2（物理来源 + 解析列名 + 版本级 binding 指纹），旧快照/旧 PUBLISHED fail-closed 需重新提交发布；catalog 与 delivery 使用同一可用性判定。实现已随第二波 clean verify（684 tests，0 failures/errors/skipped）与最终 clean verify（**770 tests / 0 failures / 0 errors / 6 skipped**，6 skipped 为 opt-in 真实验收测试、单独运行全 PASS）通过；无新增数据库迁移（仍复用 V9 的 `field_bindings` 列）。GA 收尾真实 Spark/Hive/Impala、真实 MySQL、SCA 复扫与许可一致、最终代码浏览器 E2E 12/12 已完成；发布由 tag `v1.0.0` 的 release workflow 执行。

## 目标

完成内部数据产品闭环（单组织、单实例、JWT 身份）：

`产品草稿 → 版本/提审 → 审核上架 → 目录检索 → 申请 → 审批 → 授权 → API/CSV 交付 → 审计`

不做定价、交易、流程引擎、异步下载中心、通知/WebSocket、第三方应用授权/SSO。

## 模块与依赖

- 新增 `commonbase-market` 模块，依赖 `commonbase-analytics`、`commonbase-governance`、`commonbase-system`。
- 产品绑定一个数据集；交付复用 analytics 的 `DatasetQueryService.query/exportCsv`，因此列级 DENY/MASK、CSV 中和、数据源审计全部保留。
- 产品授权只控制“能否通过产品取数”，不覆盖数据集列级数据权限：产品授权 + 数据权限同时生效。
- 不修改 V1–V8 之前的迁移；本阶段新增 `V8__market.sql`。
- 模块不引入 Redis/MQ/流程引擎/文件存储。

## 产品模型

### 状态机

- 产品：`DRAFT` → `PENDING_REVIEW` → `PUBLISHED` → `OFFLINE`
- 提交审核：`DRAFT`/`OFFLINE` → `PENDING_REVIEW`，生成新的不可变版本
- 审核通过：`PENDING_REVIEW` → `PUBLISHED`，该版本成为 `published_version_id`，旧版本 `SUPERSEDED`
- 审核拒绝：`PENDING_REVIEW` → `DRAFT`（无历史发布版本）或 `OFFLINE`（有历史发布版本），版本 `REJECTED`
- 下架：`PUBLISHED` → `OFFLINE`
- 产品编辑只允许在 `DRAFT`/`OFFLINE`；已发布产品要先下架才能重新编辑
- `code` 创建后不可改；当前定义绑定的数据集可在草稿/下架态修改，提交后以版本快照固定
- 当前定义绑定的字段/交付方式在版本中快照
- 版本快照：产品版本保存 `dataset_id`、`field_ids`（允许暴露的数据集字段）、`delivery_mode`，以及 `field_bindings`；已提交版本不可修改。第二波 M5 将 `field_bindings` 升级为 **schema v2 信封**：包含字段顺序（fieldId/fieldName/sourceColumnId/dataType + 有序物理来源 `physicalSources` + 解析列名 `resolvedColumnName`/`resolvedColumnPhysicalName`）与版本级 `binding`（assetType/assetId、执行源、归一化 `definitionSql` 摘要、宽表目标/物化资产/物化关系及 SHA-256 `bindingFingerprint`）；没有数据库迁移，旧 JSON 数组格式保留读取但 fail-closed。
- 发布后数据集字段映射、物理来源、模型执行绑定/定义 SQL 或宽表目标变化时，交付/目录/审批必须与版本快照比对，不一致按稳定 reason（`binding_snapshot_legacy`/`binding_snapshot_invalid`/`binding_mismatch`/`physical_source_mismatch`/`model_binding_mismatch` 等）fail-closed 409 或从目录排除，需重新提交/发布；**旧数组（schema v1）或旧 PUBLISHED 快照需重新提交发布**。名称/描述等展示元数据修改不失效；物理表/视图基座的既有行为不变（其 per-field `physicalSources` 为空，指纹仅覆盖 assetType/assetId）。宽表同目标重建不失效，改目标/定义或物化关系变化会失效；逻辑模型物理来源/执行源/定义 SQL 变化会失效。
- 产品当前定义（草稿态）保存在 `mkt_product`，供编辑和提交使用；目录/交付只读取已上架版本快照

### 权限边界

- 产品目录：`market:product:read`，只返回 `PUBLISHED`
- 产品管理/审核：`market:product:create/update/submit/review/offline`
- 产品管理列表/详情接口要求 `create/update/submit/review/offline` 任一权限（不包含 `product:read`）；消费者只走目录接口（`product:read`）
- 审核人不能审核自己创建/提交的产品（自审批返回 409）
- 产品评审通过即上架；不单独提供绕过审核的直接发布接口
- 产品字段必须是绑定数据集字段；至少一个字段；字段列表/交付模式在发布前校验
- 发布/交付时数据集必须可查询（物理/模型/已物化宽表由 Phase 7 规则决定）；第二波 M6a 让目录可用性与交付校验共用同一来源（`DatasetDefinitionLoader` 的 queryability 判定）：dataset/base/物理来源/source 的 disabled、inactive 或不可用状态在目录、详情、交付、审批中给出一致结论；目录隐藏不可用产品，交付/审批 409 使用同一 reason，目录 total 与结果一致。

## 申请与授权

- 申请：`PENDING` → `APPROVED` / `REJECTED` / `CANCELLED`
- 只允许对 `PUBLISHED` 产品申请；同一用户对同一产品不能同时存在多个 `PENDING` 申请
- 申请人可取消自己的 `PENDING` 申请
- 审批人不能审批自己的申请
- 批准时生成授权：
  - v1 仅 `subject_type=USER`，`subject_id=applicant`
  - `starts_at=now`；到期时间取审批请求的 `expiresAt`，否则申请 `requestedExpiresAt`，否则默认 30 天后；必须晚于当前时间
  - `application_id` 唯一（一个申请最多一个授权）
  - 产品必须仍为 `PUBLISHED` 才能批准；产品已下架时审批应明确失败/拒绝
- 授权状态：
  - 存储 `ACTIVE` / `REVOKED`
  - 到期由 `expires_at` 判定；查看/交付时返回/表现为 `EXPIRED`
  - 撤销立即生效
- 交付校验同时满足：
  - 产品 `PUBLISHED` 且有 `published_version_id`
  - 当前用户有该产品有效授权（ACTIVE、未开始/已过期均不可用）
  - 产品交付模式匹配（API 只能 query，FILE 只能 export）
  - 请求字段/筛选/排序字段都在产品版本的允许字段内
- 不做 ROLE 授权、不手工创建授权（v1 仅审批产生）；不引入通知。

## API（`/api/v1/market`）

统一错误体 `{error,message}`；分页 `{items,total,page,size}`；创建 201；删除/无内容按语义。

### 产品

- `GET /catalog?keyword=&category=&page=&size=` → `PageResult<ProductCatalogView>`（`market:product:read`，仅 PUBLISHED）
- `GET /catalog/{id}` → `ProductCatalogDetailView`（仅 PUBLISHED；字段元数据可按当前用户数据权限过滤/标记）
- `GET /products?keyword=&status=&category=&page=&size=` → `PageResult<ProductView>`（管理权限）
- `GET /products/{id}` → `ProductDetailView`（管理权限；全状态）
- `POST /products` → 201
  - body：`{code,name,description?,category?,tags?,datasetId,fieldIds,deliveryMode}`
  - `deliveryMode`：`API` / `FILE`
  - `fieldIds`：非空、属于 dataset 的字段 UUID 列表
- `PUT /products/{id}` → `ProductDetailView`
  - body：`{name,description?,category?,tags?,datasetId,fieldIds,deliveryMode}`（code 不可改；仅 DRAFT/OFFLINE）
- `POST /products/{id}/submit` → `ProductDetailView`（生成新版本，状态 PENDING_REVIEW）
- `POST /products/{id}/review` body `{decision:"APPROVE"|"REJECT", comment?}` → `ProductDetailView`
  - 审核人权限；自审批 409；决策审批/拒绝；通过即 PUBLISHED
- `POST /products/{id}/offline` → `ProductDetailView`
- 产品视图至少包含：id、code、name、description、category、tags、datasetId、fieldIds、deliveryMode、status、pendingVersionId、publishedVersionId、createdBy、updatedBy、createdAt、updatedAt、version 信息/允许字段（按实现固定）
- 审计：`MKT_PRODUCT_CREATE/UPDATE/SUBMIT/REVIEW/OFFLINE`；detail 不含敏感数据

### 申请

- `POST /applications` body `{productId, purpose, requestedExpiresAt?}` → 201 `ApplicationView`（`market:request:create`）
- `GET /applications/mine?status=&page=&size=` → `PageResult<ApplicationView>`（`market:request:read`，只返回当前用户）
- `POST /applications/{id}/cancel` → `ApplicationView`（`market:request:cancel`，只能取消自己的 PENDING）
- `GET /applications?status=&productId=&page=&size=` → `PageResult<ApplicationView>`（`market:request:approve`，审核队列）
- `POST /applications/{id}/approve` body `{comment?, expiresAt?}` → `ApplicationView`（`market:request:approve`，生成授权）
- `POST /applications/{id}/reject` body `{comment?}` → `ApplicationView`（`market:request:reject`）
- `ApplicationView`：id、productId、productCode、productName、applicant、purpose、requestedExpiresAt、status、reviewer、reviewComment、reviewedAt、createdAt、updatedAt、grantId（批准后）
- 申请/审批审计：`MKT_APPLICATION_CREATE/APPROVE/REJECT/CANCEL`；批准生成授权审计 `MKT_GRANT_CREATE`

### 授权

- `GET /grants/mine?status=&page=&size=` → `PageResult<GrantView>`（`market:grant:read`，仅当前用户）
- `GET /grants?status=&page=&size=` → `PageResult<GrantView>`（仅 `market:grant:revoke`、`market:request:approve` 或 `ROLE_ADMIN`；用于授权管理页；`market:grant:read` 只允许 `/grants/mine`）
- `POST /grants/{id}/revoke` → `GrantView`（`market:grant:revoke`，仅 ACTIVE 可撤销）
- `GrantView`：id、productId、productCode、productName、applicationId、subjectType、subjectId、status（ACTIVE/REVOKED/EXPIRED）、startsAt、expiresAt、grantedBy、revokedBy、revokedAt、createdAt
- 审计：`MKT_GRANT_CREATE/REVOKE`

### 交付

- `POST /products/{id}/query`
  - 权限 `market:delivery:query`；产品 `PUBLISHED` 且 `deliveryMode=API`；当前用户有效授权
  - body：`{fields?, filters?, sort?, page?, size?}`；`fields` 缺省为产品版本全部允许字段；只能使用允许字段（若默认字段中含当前用户 QUERY DENY 列，引擎会 403；目录 `allowedFields` 已隐藏 DENY 字段供前端选择）
  - 服务端调用 `DatasetQueryService.query(datasetId, request, username, auditContext)`；返回 `QueryPageResult`（columns/rows/page/size/truncated）
  - 写 `MKT_DELIVERY_QUERY` 审计；数据源 QUERY/DENY/MASK 审计由 analytics/engine 继续记录
- `POST /products/{id}/export`
  - 权限 `market:delivery:export`；产品 `PUBLISHED` 且 `deliveryMode=FILE`；当前用户有效授权
  - body 同上（page/size 忽略）；返回 `text/csv; charset=UTF-8` + `Content-Disposition`；CSV 中和/脱敏/EXPORT 审计沿用 Phase 5/6（GA 收尾已将前导空白/控制字符后的 `=`/`+`/`-`/`@` 纳入中和；非基础 JDBC 类型导出保真度限制见 [phase-5.md](phase-5.md)）
  - 写 `MKT_DELIVERY_EXPORT` 审计
- 交付不接受裸 SQL；筛选/排序只用 analytics 既有操作符/字段校验
- 无授权/过期/撤销/未生效/产品非 PUBLISHED 返回 403；交付模式不匹配返回 409；字段/筛选/排序越界或 fields 为空返回 400；产品不存在 404；数据集不可查询 409；不得返回数据
- 数据权限为最终权威：即使产品授权有效，列级 DENY 仍拒绝，MASK 仍脱敏
- **MASK filter/sort 推断边界（已接受设计边界）**：交付 API/CSV 的 MASK 仅保护返回结果值；`filters`/`sort` 仍对原始列求值，拥有相应查询/交付权限的用户可对允许字段中的 MASK 列做过滤、排序、分页并观察结果以推断原值。v1 不重写谓词、不宣称抗推断；需要更强保护应在数据策略中配置 DENY 或限制字段/查询权限。详见 [phase-5.md](phase-5.md) 与 [phase-6.md](phase-6.md)。

### 响应口径补充

- `tags` 请求/响应使用 `string[]`。
- 目录产品：`{id,code,name,description,category,tags,datasetId,datasetCode,datasetName,deliveryMode,status,publishedVersionId,versionNo,fieldIds,allowedFields:[{fieldId,fieldName,dataType,description,masked,maskType}],exportAllowedFields:[...],updatedAt}`；只读已上架版本，`allowedFields` 按当前用户 QUERY 过滤 DENY/MASK，`exportAllowedFields` 按 EXPORT 过滤/标记（FILE 产品前端使用后者；后端未返回时前端回退并提示）。
- 管理产品：当前定义 + `pendingVersionId,publishedVersionId,latestVersionNo,latestVersionStatus,publishedVersionNo,createdBy,updatedBy,createdAt,updatedAt,allowedFields`（管理视图全量不过滤）；详情再含 `versions[{id,versionNo,datasetId,fieldIds,deliveryMode,status,submittedBy,submittedAt,reviewedBy,reviewedAt,reviewComment,createdAt}]`。
- `ApplicationView` 含文档字段 + `productStatus`；`GrantView.status` 返回计算后的 `ACTIVE/REVOKED/EXPIRED`。
- 授权到期匹配：`expiresAt` 接受 ISO-8601 偏移或 `Z`。
- CSV 文件名：`product-<code>-v<versionNo>.csv`，带 `X-Export-Max-Rows`。
- 交付成功与失败都写 `MKT_DELIVERY_*` 审计（失败为 failed）；detail 不写敏感值。
- `market:grant:read` 仅用于 `/grants/mine`；管理授权列表使用 `market:grant:revoke` / `market:request:approve` / `ROLE_ADMIN`。

## 数据库（V8）

`V8__market.sql`：

- `mkt_product`
- `mkt_product_version`
- `mkt_product_application`
- `mkt_product_grant`
- 菜单/权限种子：`menu:market:*`、`market:*`

全部表/列/数据库注释齐全；不修改 V1–V7。

`V9__market_version_bindings.sql`：为 `mkt_product_version` 增加 `field_bindings` 文本列，冻结提交审核时的字段到物理列绑定；交付时与当前数据集字段比对，不一致/空快照 fail-closed。

### 版本绑定快照与交付

- **第二波 M5（`field_bindings` schema v2，无新迁移）**：提交审核时从 analytics 数据集定义解析并冻结 `fieldId → fieldName/sourceColumnId/dataType`、按 fieldIds 顺序的有序物理来源 `physicalSources`（assetId + columnId，仅 PHYSICAL_TABLE/PHYSICAL_VIEW 列）及模型/宽表解析列名，并冻结版本级 `binding` 指纹（assetType/assetId、执行源、归一化 definitionSql 摘要、宽表目标配置/物化资产/物化物理关系等）。快照不可变，提交后不再更新。
- 交付/目录/审批解析产品版本时：快照缺失/为空、旧数组 schema v1、schema v2 结构不完整、字段已删除、物理来源或解析列变化、模型执行绑定/定义 SQL 变化、宽表目标/物化状态变化均 fail-closed（409 或目录排除），使用稳定 reason code，不按新映射继续交付/展示。**旧 PUBLISHED 快照需重新提交发布**生成 v2 快照；名称/描述修改不失效。
- 宽表基座：同目标重建且物化关系不变时不失效；改目标/目标配置或 `definitionSql` 变化时失效。物理表/视图基座行为不变（指纹只覆盖 assetType/assetId，`physicalSources` 为空）。
- **第二波 M6a（可用性同源）**：`DatasetDefinitionLoader` 的 queryability 判定同时供交付（`requireQueryable`）与目录（`queryability`）使用；dataset/base/物理来源/source 的 disabled、inactive、缺失、物化关系异常等在各入口给出一致 reason；目录隐藏不可用产品并保持 total 一致，交付/审批返回 409 且 reason 相同。
- 重新下架、编辑/提交、审核通过会生成新版本快照，恢复后按新绑定交付；旧 PUBLISHED 版本在重新提交发布前持续不可用（fail-closed）。
- 数据权限仍按当前数据集的字段路径执行；字段映射变化后不会用旧快照绕过新列的数据策略。
- **升级/重新发布 runbook（L5，GA 收尾）**：存量 V10 → V15 升级冒烟已通过（此前候选 jar，`commonbase_v1_v10_final`，Flyway 应用 V11–V15；V11–V15 未变更；日志 `commonbase-v1-v10-v15-upgrade.log`）；最终 GA 镜像新装 DB 角色冒烟 PASS；DB 角色存量升级 runbook 冒烟 PASS；**最终 GA 镜像未单独重跑 V10→V15 与存量升级**；V9 存量先按 V9→V10 路径到 V10 再走 V10→V15（本轮未单独做 V9→V15 一次性冒烟）；升级不会回填旧快照，旧 `field_bindings` 数组（schema v1）或 V8/V9 时期已发布产品在重新提交审核并发布前持续 fail-closed（目录隐藏/交付 409），需由产品负责人重新提交发布生成 v2 快照；旧快照保留读取但不可交付。详见 [database-standards.md](../development/database-standards.md)、[README](../../README.md)「v1.0.0 GA 验证与已知限制」与 [v1.0.0 发布说明](../releases/v1.0.0.md)。

## 前端

- `/market` 重定向 `/market/catalog`
- `/market/catalog`：已上架产品检索/详情/申请；详情展示允许字段、交付方式；申请弹窗
- `/market/products`：管理列表、新建/编辑草稿、提交审核、审核通过/拒绝、下架；版本/审核意见展示；管理权限控制
- `/market/applications`：我的申请（取消）+ 审核队列（批准/拒绝；批准可填到期时间/意见）
- `/market/grants`：我的授权（到期/撤销状态）；授权管理列表（按权限）与撤销
- 交付入口：
  - API 产品：字段/筛选/分页查询结果表格；仅 `market:delivery:query`
  - FILE 产品：导出 CSV；仅 `market:delivery:export`
- 菜单 `menu:market:*`；按钮按 `market:*` 权限；无权限不请求
- 复用 Element Plus、http.ts、CSV 下载（`requestBlob`）、错误/权限/CSV 限流提示

## 测试与验收

- 产品：CRUD、版本/状态机、提交/审核通过/拒绝/下架、自审批 409、字段/数据集校验、目录仅 PUBLISHED、权限/审计
- 申请：创建/重复 PENDING、取消、审核通过生成 grant、拒绝、自审批 409、产品下架时审批失败
- 授权：默认/指定到期、过期判定、撤销、我的/全部授权、权限
- 交付：API/FILE 模式、字段白名单、筛选/排序白名单、无授权/过期/撤销 403、错误交付模式 409、数据策略 DENY/MASK、CSV 脱敏/中和、审计
- 真实端到端：数据集 → 产品→提交→审核→上架→申请→审批→授权→API 查询→CSV 导出→审计；并验证列级 DENY/MASK 和撤销后拒绝
- 第二波 M5/M6a（已验证：第二波 clean verify 684 tests，0 failures/errors/skipped）：`FieldBindingSnapshotTest`（物理基座/逻辑模型/宽表快照、旧/畸形/不完整快照 fail-closed、有序物理来源指纹）；`ProductModelBindingIntegrationTest`（模型血缘/定义 SQL/执行源冻结；待审版本变更拒绝；宽表同目标重建可用、改定义/目标失效；目录/交付/数据集/来源可用性同源）；`ProductVersionBindingIntegrationTest`（sourceColumnId/别名/类型变化 fail-closed 直至重新发布；旧数组快照 fail-closed；元数据编辑不失效；目录与交付同源 reason）。
- 既有 483 测试继续通过；新增真实 PostgreSQL 集成测试；前端 build；旧品牌 0；注释 0 缺失
- 独立审查后修复高风险；本地提交

## 不做

- 定价、支付、交易、结算
- 流程引擎/Activiti/工单
- 站内通知/邮件/WebSocket
- 异步下载中心/文件存储
- 第三方应用 OAuth/API Key/SSO
- 跨组织/场外流通（Phase 9）
- ROLE 授权、手工授权、外部产品上架
- 标签/客户群
