# Phase 4：数据治理核心

## 目标与边界

打通“数据源 → 元数据同步 → 稳定资产/列 → 目录 → 分类分级 → 模型/宽表 → 血缘/质量”的治理主线。Phase 4 只做治理侧定义、元数据、目录和接口，不执行用户查询、不物化宽表、不执行质量规则；这些分别在 Phase 5/7 接入 engine 与 scheduler。

## 已冻结的口径

- 数据源先支持 **PostgreSQL、MySQL（JDBC）**；Hive/Spark/Impala 适配器由 Phase 5 承接（当前适配器代码与契约测试已有；M15 外部驱动加载已交付，并已在真实 Spark 2.4.8/3.4.4、Hive 4.0.1、Impala 4.5.3 验收通过；Spark 2/3+/4 双模式校验已实现并通过第一波、Boot 4.1.4 与第二波 clean verify；真实 Spark 2.4.8 验收通过；Spark 3.5/4、Kerberos/SSL、非 default schema 未测）。**HBase、Phoenix、列式数据库不在 v1，后续评估**；Kylin 等旧 REST 引擎不做。
- 适配器结构：
  - `MetadataConnector` 统一 SPI + capability；
  - `AbstractJdbcMetadataConnector` 公共 JDBC 实现（连接、DatabaseMetaData、类型映射、注释读取）；
  - `JdbcDialect` 处理 PostgreSQL/MySQL 方言差异；
  - 大数据组件后续复用 JDBC 父类或独立实现，不复制一套 JDBC 逻辑；不使用“反射仿 Hibernate”。
- 资产/列使用**稳定 UUID**：物理对象按 `source + schema + table` / `asset + column` 重同步时保持 ID；源端删除标记失效、不物理删除；物理改名视为旧资产失效 + 新资产建档。
- 分类分级只做元数据，不做权限强制；权限决策在 Phase 6。
- 宽表、质量规则只做定义/结果模型；质量执行、宽表物化在 Phase 5/7。
- 数据库建表/建列必须有注释（见 `docs/development/database-standards.md`）。
- 所有管理操作接 `AuditService`，权限使用 `@PreAuthorize` 和资源 code；菜单、权限、审计字段不出现敏感信息。
- 组织树/部门字段继续不做；组织树接口按 Phase 2 预留。

## 预置迁移

`commonbase-app/src/main/resources/db/migration/V5__governance.sql` 已由 root 预先写好，不要修改；字段不够先联系 root：

- `gov_data_source`、`gov_metadata_sync_run`
- `gov_asset`（物理表/视图、逻辑模型、宽表统一资产）
- `gov_column`（物理列/逻辑字段统一稳定 UUID）
- `gov_asset_index`（物理主键/索引）
- `gov_classification`、`gov_classification_assignment`
- `gov_lineage_edge`
- `gov_quality_rule`、`gov_quality_result`
- 种子：4 个敏感级别 L1–L4、治理菜单、治理权限资源。

## 模块与包边界

`commonbase-governance` 依赖 `commonbase-system`、`commonbase-scheduler-api`、Spring Web/JPA/Validation 和 MySQL JDBC 驱动（root 已加 POM）。

- 4A（数据源/元数据/资产目录/分类分级）：
  - `governance.connector`、`governance.source`、`governance.metadata`、`governance.catalog`、`governance.classification`
  - 可使用 JPA 映射 `gov_data_source`、`gov_asset`、`gov_column`、`gov_asset_index`、`gov_classification`、`gov_classification_assignment`、`gov_metadata_sync_run`
- 4B（模型/宽表/血缘/质量）：
  - `governance.model`、`governance.lineage`、`governance.quality`
  - **不要新建 `gov_asset`/`gov_column` 的 JPA 实体**，通过 `JdbcTemplate` 读写共享资产/字段表，避免重复实体映射；血缘/质量表可用自己的 JPA 或 JdbcTemplate。
- 控制器统一放各自包内，权限、错误体沿用 Phase 2 约定，不复制一套全局异常处理。

## 适配器与连接

- `MetadataConnector` 能力：
  - `testConnection`；
  - `listSchemas`；
  - `readMetadata(schema)`：表/视图、列、类型、可空、默认值、注释、主键、索引。
- `MetadataConnectorRegistry` 根据 `sourceType` 分派；当前支持 PostgreSQL、MySQL。
- `JdbcDialect` 至少处理：
  - 系统 schema 过滤；
  - schema/database 语义；
  - 标识符大小写；
  - 注释读取；
  - 主键/索引查询；
  - 类型名归一化。
- 连接 URL 只允许小写前缀 `jdbc:postgresql://`、`jdbc:mysql://`（大小写严格匹配，`JDBC:POSTGRESQL://` 等会被拒绝）；禁止在 URL 内写密码（`password=` 查询参数或 `user:pass@host` 形式均拒绝）。
- 连接/查询超时：
  - 打开连接前为 URL 追加缺失的 `connectTimeout` / `socketTimeout` 默认值（PostgreSQL 单位为秒：`10` / `30`；MySQL 单位为毫秒：`10000` / `30000`）；URL 中已显式给出的参数优先，不覆盖；
  - `DriverManager` 登录超时不超过连接超时（默认 10 秒）；
  - 连接校验、schema 列表、注释、主键/索引等所有 Statement 设置 30 秒查询超时；元数据 `DatabaseMetaData` 读取受 socket 超时约束。
- PostgreSQL 元数据：`DatabaseMetaData.getTables` 同时请求 `TABLE`、`PARTITIONED TABLE`、`VIEW`、`MATERIALIZED VIEW`；分区表映射为 `PHYSICAL_TABLE`，物化视图映射为 `PHYSICAL_VIEW`，与注释查询的 `relkind` 范围（`r`/`p`/`v`/`m`/`f`）保持一致。MySQL 使用 `TABLE`/`VIEW`。
- 密码加密：
  - 配置 `commonbase.governance.crypto-key`（环境变量 `COMMONBASE_GOVERNANCE_CRYPTO_KEY`），原始 UTF-8 ≥32 字节，经 SHA-256 派生 AES-256 密钥；
  - AES/GCM/NoPadding，随机 12 字节 IV；密文格式 `v1:<base64(iv||ciphertext)>`；
  - 接口/审计/日志永不返回或记录明文密码；只返回 `hasPassword`；
  - dev 可用默认开发密钥，生产必须覆盖：任一 active/default profile 名称包含 `prod` 且仍在使用 `application.yml` 中的开发默认密钥时，应用启动失败并给出明确错误（要求设置 `COMMONBASE_GOVERNANCE_CRYPTO_KEY`）；其他环境使用默认密钥时输出显著 WARN 日志。

## API

基础路径 `/api/v1/governance`；分页 `{items,total,page,size}`；错误体 `{error,message}`。

### 4A 数据源

- `GET /source-types`（`governance:source:read`）→ `{items:[{sourceType,label,capabilities:[...]}]}`
- `GET /data-sources?page=&size=&keyword=&sourceType=&enabled=`（read）→ 分页 `DataSourceView`
- `POST /data-sources`（create）请求：`{code,name,sourceType,jdbcUrl,username,password,description,enabled}` → 201
- `GET /data-sources/{id}`（read）→ `DataSourceView`
- `PUT /data-sources/{id}`（update）请求：`{name,jdbcUrl,username,password?,description,enabled}` → `DataSourceView`；`password` 省略/空表示不变；code、sourceType 不可改
- `DELETE /data-sources/{id}`（delete）→ 204；被资产/宽表目标引用时 409
- `POST /data-sources/{id}/test`（test）→ 200 `{success,message,latencyMs}`；失败也返回 200，错误脱敏
- `GET /data-sources/{id}/schemas`（read）→ `{items:["public", ...]}`
- `POST /data-sources/{id}/sync`（sync）请求可选 `{schemas:["public"]}` → 201 `MetadataSyncRunView`；同步失败也记录 run 并返回 run（status=FAILED），源禁用返回 409
- `GET /data-sources/{id}/sync-runs?page=&size=`（read）→ 分页 `MetadataSyncRunView`

补充：

- 同步失败原因（连接/读取失败、请求了不存在的 schema、物理资产 code 与已有资产冲突等）都会记录为 run `FAILED` 并在 `errorMessage` 中给出脱敏、截断后的原因，接口仍返回 201 + run。
- `GET /data-sources/{id}/schemas` 在无法连接源端时返回 502 `{error:"connector_error",message}`。
- 公共错误体仍为 `{error,message}`（`bad_request` / `not_found` / `conflict` / `connector_error`）。

`DataSourceView`：

```json
{
  "id": 1,
  "code": "demo-pg",
  "name": "演示 PostgreSQL",
  "sourceType": "POSTGRESQL",
  "jdbcUrl": "jdbc:postgresql://postgres:5432/commonbase",
  "username": "commonbase",
  "hasPassword": true,
  "description": "...",
  "enabled": true,
  "lastSyncAt": null,
  "lastSyncStatus": null,
  "lastSyncMessage": null,
  "createdAt": "...",
  "updatedAt": "..."
}
```

`MetadataSyncRunView`：`{id, sourceId, status, requestedSchemas:[...], startedAt, finishedAt, tableCount, columnCount, errorMessage, requestedBy}`。

### 4A 目录/资产

- `GET /assets?page=&size=&keyword=&assetType=&sourceId=&active=&enabled=&classificationId=`（`governance:asset:read`）→ 分页 `AssetView`
- `GET /assets/{id}`（read）→ `AssetDetailView`
- `PUT /assets/{id}`（`governance:asset:update`）请求 `{name,description,enabled}` → `AssetView`

`AssetView`：

```json
{
  "id": "uuid",
  "assetType": "PHYSICAL_TABLE",
  "code": "demo-pg.public.orders",
  "name": "orders",
  "description": "...",
  "sourceId": 1,
  "sourceCode": "demo-pg",
  "sourceType": "POSTGRESQL",
  "sourceName": "演示 PostgreSQL",
  "schemaName": "public",
  "physicalName": "orders",
  "definitionSql": null,
  "targetSourceId": null,
  "targetTableName": null,
  "sourceComment": "订单表",
  "enabled": true,
  "active": true,
  "lastSeenAt": "...",
  "columnCount": 8,
  "classifications": [],
  "createdAt": "...",
  "updatedAt": "..."
}
```

`AssetDetailView` = `AssetView` + `{columns:[ColumnView], indexes:[AssetIndexView]}`。

`AssetView.columnCount` 统计该资产在 `gov_column` 中保存的**全部列/字段**（包含 `active=false` 的失效列/字段），与 `AssetDetailView.columns` 返回的集合一致；`classifications` 是该资产自身的分类分级（列级分类在 `ColumnView.classifications` 中）。

`ColumnView`：`{id,assetId,name,physicalName,ordinalPosition,dataType,nullable,defaultValue,expression,sourceComment,description,active,lastSeenAt,classifications,createdAt,updatedAt}`。

`AssetIndexView`：`{name,primaryKey,unique,columnNames:[...]}`；主键行固定使用 `name="PRIMARY"`（`primaryKey=true`），其余为源端索引名，`columnNames` 按索引列顺序排列。

### 4A 分类分级

- `GET /classifications?kind=&enabled=`（`governance:classification:read`）→ `{items:[ClassificationView]}`
- `POST /classifications`（manage）→ 201
- `PUT /classifications/{id}`（manage）→ 200
- `DELETE /classifications/{id}`（manage）→ 204；仍被分配时 409
- `GET /classification-assignments?targetType=&targetId=`（classification:read）→ `{items:[ClassificationView]}`
- `PUT /classification-assignments`（manage）请求 `{targetType:"ASSET"|"COLUMN",targetId,classificationIds:[1,2]}`，整体替换该目标的分类；返回 `{items:[ClassificationView]}`

`ClassificationView`：`{id,code,name,kind,rank,description,enabled,createdAt,updatedAt}`。

### 4B 模型/宽表

- `GET /models?page=&size=&keyword=&assetType=&enabled=`（`governance:model:read`）→ 分页 `ModelView`
- `GET /models/{id}`（read）→ `ModelDetailView`
- `POST /models`（create）→ 201 `ModelDetailView`
- `PUT /models/{id}`（update）→ `ModelView`
- `DELETE /models/{id}`（delete）→ 204；有质量规则时 409；删除清理字段、血缘、分类分配
- `POST /models/{id}/fields`（update）→ 201 `ModelFieldView`
- `PUT /models/{id}/fields/{fieldId}`（update）→ `ModelFieldView`
- `DELETE /models/{id}/fields/{fieldId}`（update）→ 204；有质量规则时 409

`ModelView`：`{id,assetType,code,name,description,enabled,definitionSql,targetSourceId,targetTableName,createdAt,updatedAt}`。

`ModelFieldView`：`{id,assetId,name,dataType,expression,description,ordinalPosition,active,sourceColumnIds:[uuid],createdAt,updatedAt}`。

`POST /models` 请求：

```json
{
  "code": "orders_model",
  "name": "订单模型",
  "assetType": "LOGICAL_MODEL",
  "description": "...",
  "enabled": true,
  "definitionSql": "select ...",
  "targetSourceId": null,
  "targetTableName": null,
  "fields": [
    {
      "name": "order_id",
      "dataType": "BIGINT",
      "expression": "o.id",
      "description": "...",
      "sourceColumnIds": ["column-uuid"]
    }
  ]
}
```

- `assetType` 仅 `LOGICAL_MODEL`/`WIDE_TABLE`；code 创建后不可改，且在 `gov_asset` 中全局唯一（与物理资产、其他模型/宽表共享唯一约束）。创建时 code 与已有资产冲突返回 409，错误消息包含已存在资产的 `assetType`（`asset code already exists: <code> (existing assetType: <type>)`）。
- 宽表可使用 `targetSourceId`/`targetTableName` 记录未来目标；只记录不物化（`targetSourceId` 必须指向已存在的数据源）。`PUT /models/{id}` 对这两个字段按属性是否出现区分语义：请求 JSON 省略该属性=保持原值；显式传 `null`（或 `targetTableName` 传空字符串）表示清空。其余可变字段 `name`/`description`/`enabled`/`definitionSql` 省略或 `null`=保持原值，`description`/`definitionSql` 传空字符串=清空；`code`/`assetType` 不可通过更新修改（传入忽略）。
- 字段 `sourceColumnIds` 创建/更新时写入/替换 `COLUMN→COLUMN` 血缘（origin=MODEL_MAPPING 或 WIDE_TABLE）；源列必须存在。
- 模型字段的 `id` 是 `gov_column.id`，稳定不变。

### 4B 血缘

- `GET /lineage/assets/{assetId}?direction=UPSTREAM|DOWNSTREAM|BOTH&depth=3`（`governance:lineage:read`）→ `{nodes:[AssetLineageNode],edges:[LineageEdgeView]}`
- `GET /lineage/columns/{columnId}?direction=UPSTREAM|DOWNSTREAM|BOTH&depth=3`（read）→ `{nodes:[ColumnLineageNode],edges:[LineageEdgeView]}`
- `POST /lineage/edges`（`governance:lineage:manage`）请求 `{sourceType,sourceId,targetType,targetId,description}` → 201 `LineageEdgeView`；origin 固定 MANUAL
- `DELETE /lineage/edges/{id}`（manage）→ 204
- `LineageEdgeView`：`{id,sourceType,sourceId,targetType,targetId,origin,description,createdAt}`
- `AssetLineageNode`：`{id,assetType,code,name}`；`ColumnLineageNode`：`{id,name,assetId,assetCode,assetName}`。
- 资产级图包含手工资产边和由列级 MODEL_MAPPING/WIDE_TABLE 边推导出的资产边；列级图包含列边。深度上限 5。
- 不做 SQL 解析；深度/环路防护由服务保证。

### 4B 质量

- `GET /quality/rules?page=&size=&assetId=&columnId=&ruleType=&enabled=`（`governance:quality:read`）→ 分页 `QualityRuleView`
- `GET /quality/rules/{id}`（read）→ `QualityRuleView`
- `POST /quality/rules`（`governance:quality:manage`）→ 201
- `PUT /quality/rules/{id}`（manage）→ 200
- `DELETE /quality/rules/{id}`（manage）→ 204
- `GET /quality/results?ruleId=&status=&page=&size=`（read）→ 分页 `QualityResultView`

`QualityRuleView`：`{id,assetId,columnId,name,ruleType,params,severity,enabled,description,createdAt,updatedAt}`。
`QualityResultView`：`{id,ruleId,runId,status,passed,metrics,message,checkedAt}`。

- ruleType：`NOT_NULL`、`UNIQUE`、`REGEX`、`RANGE`、`ROW_COUNT`；severity：`ERROR`/`WARN`/`INFO`。
- `ROW_COUNT` 是表级规则，columnId 必须为空；其他规则需 columnId 且属于 assetId。
- Phase 4 不提供质量执行 API，结果表由 Phase 5/7 检查执行写入。

### 权限与审计

- 权限码/菜单已由 V5 种子提供：`governance:source:*`、`governance:asset:*`、`governance:classification:*`、`governance:model:*`、`governance:lineage:*`、`governance:quality:*`。
- 审计动作：
  - `GOV_DATA_SOURCE_CREATE/UPDATE/DELETE/TEST/SYNC`
  - `GOV_ASSET_UPDATE`
  - `GOV_CLASSIFICATION_CREATE/UPDATE/DELETE/ASSIGN`
  - `GOV_MODEL_CREATE/UPDATE/DELETE`
  - `GOV_MODEL_FIELD_CREATE/UPDATE/DELETE`
  - `GOV_LINEAGE_MANUAL_ADD/DELETE`
  - `GOV_QUALITY_RULE_CREATE/UPDATE/DELETE`
- `resourceType` 如 `data_source`、`asset`、`classification`、`model`、`lineage_edge`、`quality_rule`；detail 不写密码、token、敏感参数。

## 元数据同步语义

- 同步范围：默认同步源端所有非系统 schema；也可请求指定 schemas。
- 识别物理资产 `(source_id, schema_name, physical_name)` 和物理列 `(asset_id, physical_name)`：
  - 存在则更新元数据、`last_seen_at`、`active=true`，保持 UUID；
  - 新对象创建新 UUID；
  - 本次未出现的旧表/列置 `active=false`，不删除；再次出现可按原 natural key 恢复（如已存在旧行）。
  - 物理列按 `physical_name` 匹配，逻辑 `name` 在重同步时保留；资产 `name`/`description` 是业务字段，同步不覆盖。
- 物理资产 `asset_type` 为 `PHYSICAL_TABLE`/`PHYSICAL_VIEW`；`description` 是业务描述，源端注释放 `source_comment`。
- 主键/索引写入 `gov_asset_index`；同步时整体替换该 asset 的索引元数据。
- 同步记录 `gov_metadata_sync_run`，更新数据源 `last_sync_*`；异常截断/脱敏。
- 同步是可重入的；并发同步同一数据源要串行化：使用 PostgreSQL 会话级 advisory lock（`pg_advisory_lock`），等待上限为 `commonbase.governance.sync-lock-timeout`（默认 60 秒，可按环境覆盖），超时返回 409。
  - 无论是否成功获取锁，finally 都会执行 `SET lock_timeout = DEFAULT`，避免会话级超时参数污染连接池；
  - 解锁失败（或 `lock_timeout` 重置失败）时丢弃/中止该连接，绝不把仍持有会话锁的连接归还连接池。
- 事务一致性：
  - 同步前先以独立事务写入 RUNNING 记录，保证失败也有记录；
  - 元数据写入（资产/列/索引/失效标记）、run `SUCCEEDED`、数据源 `last_sync_*` 更新和审计 `GOV_DATA_SOURCE_SYNC`（success）在**同一事务**提交；审计写入失败会使整个事务回滚；
  - 失败路径（包括上述审计失败导致回滚）使用**独立事务**将 run 标记 `FAILED` 并更新数据源 last_sync；失败审计在 FAILED 状态提交后再写入，审计失败不会回滚已提交的 FAILED 状态，但会向上抛出；
  - 启动时（单节点假设，`ApplicationReadyEvent`）将所有陈旧 RUNNING sync run 标记 `FAILED`（`interrupted: application restarted ...`），并清理对应数据源过期的 last_sync 摘要；获取到某数据源的同步锁后，也会先关闭该数据源遗留的 RUNNING run；
- 物理资产 code 与已有资产（如逻辑模型/宽表）冲突时，同步以明确错误失败：`cannot create physical asset '<schema>.<table>': asset code already exists: <code> (existing assetType: <type>)`，不产生半成品资产。
- 调度器任务处理器：`governance.metadata-sync`，params 为 `{"sourceId": 1, "schemas": ["public"]}`；使用 `TaskContext.log` 记录摘要。

## 前端页面

- `/governance` 重定向到 `/governance/sources`；5 个菜单：
  - `/governance/sources`：数据源列表/新增/编辑/启停/删除、测试连接、选择 schema 并同步、同步历史。
  - `/governance/catalog`：资产列表搜索/筛选、详情抽屉（列、索引、分类分级）、编辑资产、分类分级管理和分配。
  - `/governance/models`：逻辑模型/宽表列表与编辑、字段管理（含来源列 sourceColumnIds；可先用 UUID/选择列表，确保可用）、创建/删除。
  - `/governance/lineage`：选择资产查看资产级上下游图/边列表，支持方向/深度；可做简单手工边/删除。
  - `/governance/quality`：质量规则 CRUD、结果查询。
- 菜单/路由权限：`menu:governance:*`；按钮按对应 `governance:*` 权限码显示。
- 数据源密码字段输入后不回显；编辑留空表示不修改。
- 继续使用现有 Element Plus、动态菜单、API 封装、401 处理和 Vite HMR；不伪造数据。

## 验收与测试

- 数据源：CRUD、密码加密/不回显、测试连接、schemas、同步、同步失败记录、删除保护、审计/权限。
- 元数据同步：真实 PostgreSQL 测试 schema（测试中创建带注释的样例表/列，含分区表与物化视图），重复同步 UUID 保持、删除标失效、表注释/列注释/类型/主键/索引、视图；连接超时、锁等待超时后的会话清理、审计失败回滚、陈旧 RUNNING 恢复、物理资产 code 冲突错误均有测试；测试结束清理样例 schema 与测试自建账号/角色。
- 密钥门禁：profile 名称包含 `prod` 且仍使用开发默认密钥时启动失败；其他环境使用默认密钥输出 WARN；单元测试覆盖。
- 目录/分类：资产搜索、详情、分类/分级管理、分类分配、失效/恢复。
- 模型：逻辑模型/宽表创建、字段稳定 ID、字段 sourceColumnIds、血缘生成、删除保护、分类/业务校验。
- 血缘：资产/列上下游查询、深度、手工边增删、模型边生成、无 SQL 解析。
- 质量：规则 CRUD/校验、结果查询、权限/审计。
- 数据库：V5 所有表/列注释检查；测试 schema 的表/列也必须加注释。
- 前端 `npm run build` 通过；现有 Phase 2/3 的 171 个测试继续通过；CI 无 Redis 启动通过。
- 不新增外部数据服务；PostgreSQL 测试数据源复用测试 PostgreSQL；GA 收尾已在真实 MySQL 8.4.13（`lctn=0/1`）完成验收（`RealMySqlGovernanceIntegrationTest` 5/5，同轮 8/8；限制见 [phase-7.md](phase-7.md)）。

## v1 第二波补充（2026-12-31，已验证）

- **V14（M14）治理侧索引**：`gov_metadata_sync_run(source_id)`、`gov_asset(target_source_id)`、`gov_classification_assignment(classification_id)`、`gov_quality_rule(column_id)`、`gov_quality_result(run_id)` 索引；**未给 `gov_quality_result.run_id` 加 FK**（质量读模型测试直接造结果行、历史结果可能早于批次行），质量结果仍按 run_id 查询并补索引；取舍详见 [`database-standards.md`](../development/database-standards.md)。
- **V15（M9）/M10/M6b**：宽表构建切换状态 `PENDING/COMMITTED/ABORTED`、物理表核验恢复、元数据恢复、切换/拒绝审计、宽表→物化物理列血缘边、MySQL InnoDB/大小写/类型映射规则均属采集/宽表执行侧，见 [`phase-7.md`](phase-7.md)；标识符规则统一使用 `JdbcIdentifierRules`（PG 精确大小写；MySQL 列不区分大小写、表/库按 `lower_case_table_names`）。
- **V11/V13** 属系统/数据策略菜单与乐观锁，见 [`phase-2.md`](phase-2.md)；**V12** 属调度，见 [`phase-3.md`](phase-3.md)。
- 第二波 clean verify：`commonbase_v1_wave2_final` 上 684 tests / 0 failures/errors/skipped；V1–V15 空库迁移成功；**GA 收尾真实 MySQL 8.4.13（`lctn=0/1`）验收 PASS**（`RealMySqlGovernanceIntegrationTest` 5/5；限制见 [phase-7.md](phase-7.md)）。
- GA 收尾（2027-01-01，v1.0.0 GA 已达成）：最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（6 skipped 为 opt-in 真实验收，单独运行全 PASS）；真实 Spark 2.4.8/3.4.4、Hive 4.0.1、Impala 4.5.3 与 MySQL 8.4.13 验收 PASS；SCA 复扫与许可一致、浏览器 E2E 12/12、最终 GA 镜像 prod 冒烟 PASS；发布由 tag `v1.0.0` 的 release workflow 执行。详见 [v1.0.0 发布说明](../releases/v1.0.0.md)。

## 不做

- 用户查询执行、SQL 执行、宽表物化、质量规则执行（Phase 5/7）
- Hive/Spark/Impala 适配（Phase 5 适配器代码与契约测试已有；M15 外部驱动加载已交付并在真实 Spark 2.4.8/3.4.4、Hive 4.0.1、Impala 4.5.3 验收通过；Spark 3.5/4、Kerberos/SSL、非 default schema 未测）；HBase/Phoenix/列式数据库不在 v1，后续评估；Kylin 不做
- 完整 SQL 血缘解析
- 列级权限强制、数据探索/仪表盘（Phase 6）
- 数据采集任务、数据产品集市
