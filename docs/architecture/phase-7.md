# Phase 7：调度落地与数据管理高级能力

> **v1 收尾/GA 验证状态（2027-01-01，v1.0.0 GA 已达成）**：采集自复制/同源视图目标拒绝、活跃宽表构建删除 409 与执行前目标复核依据最终代码实现整理，已通过第一波 clean verify（557 tests）、Boot 4.1.4 升级后 clean verify（558 tests）、**第二波 clean verify（684 tests，均 0 failures/errors/skipped）**与最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（6 skipped 为 opt-in 真实验收测试，单独运行全 PASS）；第二波 M9（V15 `switch_state`/恢复/元数据恢复/审计）、M10（InnoDB/标识符/类型规则）、M6b（宽表血缘边）已实现并随 clean verify 通过。**GA 收尾真实 MySQL 验收（PASS）**：MySQL 8.4.13 `lctn=0/1` 双容器，`RealMySqlGovernanceIntegrationTest` 5/5（同轮 8/8），新增 `scripts/real-mysql-governance-acceptance.sh`；限制：MySQL 目标 `DATETIME` 小数秒丢失（映射 `DATETIME(0)`）、非 InnoDB 仅测 MyISAM、`lctn=2`/MySQL 9.x 未测、部分类型未逐一往返、部分服务仍用全局 `DriverManager.setLoginTimeout`。SCA 复扫与许可一致通过；浏览器 E2E 12/12；发布由 tag `v1.0.0` 的 release workflow 执行。

## 目标

把 Phase 4 的采集、宽表、质量定义变成可执行能力，并全部接入 Phase 3 调度器；同时把旧 LTS 任务职责盘清、映射到新调度。

完成标准：

- 采集可按调度运行，也可立即运行；采集运行有独立运行记录和审计。
- 宽表可全量物化到目标数据源；物化后可被分析查询使用。
- 逻辑模型可绑定执行数据源；模型/宽表的物理来源列权限不被绕过。
- 质量规则可执行，结果写入 `gov_quality_result`，运行有批次记录。
- 新代码不依赖 LTS；产出旧任务到新 Handler 的映射和下线清单。
- 既有 402 个测试继续通过；新增真实 PostgreSQL 集成测试；前端构建通过。

## 范围决策

- 采集 v1：来源 PostgreSQL/MySQL 物理表/视图；目标 PostgreSQL/MySQL；写入模式 `FULL_OVERWRITE`、`APPEND`；不做 CDC/实时同步；Hive/Spark/Impala 作为后续批次来源。
- 目标表允许自动创建，自动建表必须带表/列注释；字段名沿用来源列名（v1 不做字段改名映射）。
- 宽表 v1 只做全量重建；采用临时表构建 + 成功后切换；不做增量。只允许操作该宽表登记的目标表，目标表被其他用途占用时拒绝。
- 逻辑模型通过 `execution_source_id` + `definition_sql` 绑定执行；宽表物化成功生成/关联物理资产。
- 质量 v1 支持 PostgreSQL/MySQL 上的 `NOT_NULL`、`UNIQUE`、`REGEX`、`RANGE`、`ROW_COUNT`；系统执行身份，不套用普通用户数据权限，结果不返回被检查数据。
- HBase/Phoenix/列式数据库不在 v1（后续评估）；Kylin、CDC、增量采集/宽表、SeaTunnel 不在本阶段；多节点/worker 属 Phase 9（未开工），v1 仅单节点单实例，不要启动多实例。
- LTS：新仓库没有 LTS 实现；本阶段不删除旧系统代码，产出任务映射、切换和下线清单；如后续要改旧系统，再单独确认范围。

## 调度接入

### 手动任务底座

Phase 7 增加 manual-only 调度任务支持：

- `sched_task_definition.cron_expression` 允许为空；空 cron 表示仅手动触发，不注册 Quartz 定时触发器。
- 新增 `ManualTaskService`（scheduler-api）和 `ManualTaskRequest`：
  - `trigger(ManualTaskRequest, actor)` 返回调度 `TaskRun`；
  - 同一个 `taskCode` 复用一个 manual-only 任务定义；
  - 调度器负责创建/校验任务定义、并发策略、运行记录和审计；
  - 业务模块只依赖 `scheduler-api`，不 import Quartz。
- 治理模块提供 `governance.*` Handler，通过 `ManualTaskService` 触发立即运行。
- 定时调度仍由调度任务页/`sched_task_definition` 管理；Phase 7 不为每个定义自动改 cron。

### 新 Handler

- `governance.collection-run`，params：`{"collectionId":"<uuid>"}`
- `governance.wide-table-build`，params：`{"assetId":"<uuid>"}`
- `governance.quality-check`，params：`{"ruleId":"<uuid>"}` 或 `{"assetId":"<uuid>"}`
- 既有 `governance.metadata-sync` 不变。

任务处理器：

- 用 `TaskContext.logger()` 记录摘要，不记录密码、数据值或完整 SQL 参数；
- 用 `TaskContext.runId()` 写运行记录；
- 尊重 `isCancelled`/`isTimedOut`；
- 失败抛出异常让调度器标记运行失败；
- 审计使用系统/触发人摘要，不写入敏感值。

## V7 迁移

`V7__data_operations.sql`：

- `sched_task_definition.cron_expression` 改为可空。
- `gov_asset` 增加：
  - `execution_source_id`：逻辑模型执行数据源
  - `target_schema_name`：宽表目标 schema
  - `materialized_asset_id`/`materialized_at`：宽表物化物理资产关联
- 新表：
  - `gov_collection`
  - `gov_collection_run`
  - `gov_wide_table_build`
  - `gov_quality_check_run`
- 新菜单/权限：
  - `menu:governance:collections`
  - `governance:collection:read/create/update/delete/run`
  - `governance:wide-table:read/build`
  - `governance:quality:run`

所有表/列/数据库注释齐全；不修改 V1–V6。

## 7B 数据采集

### API

- `GET /api/v1/governance/collections?keyword=&enabled=&page=&size=` → `PageResult<CollectionView>`
- `GET /collections/{id}`
- `POST /collections` → 201
  - body：`{code,name,description?,sourceAssetId,targetSourceId,targetSchemaName,targetTableName,writeMode,createTarget?,enabled?}`
  - `sourceAssetId` 必须为启用的物理表/视图；目标数据源必须启用；目标名称、schema 必填。
- `PUT /collections/{id}` → `CollectionView`
  - code 不可改；其余可改；更新后已有运行记录保留。
- `DELETE /collections/{id}` → 204；存在 QUEUED/RUNNING 运行应返回 409；历史运行随定义删除或保留按实现固定并测试。
- `POST /collections/{id}/run` → 201 `CollectionRunView`（调度 runId）
- `GET /collections/{id}/runs?page=&size=` → `PageResult<CollectionRunView>`
- 权限：`governance:collection:read/create/update/delete/run`；审计 CRUD + 运行摘要。
- `CollectionView`：id、code、name、description、sourceAssetId、sourceAssetName、targetSourceId、targetSourceName、targetSchemaName、targetTableName、writeMode、createTarget、enabled、createdAt、updatedAt。
- `CollectionRunView`：runId、collectionId、taskCode、status、rowsRead、rowsWritten、errorMessage、startedAt、finishedAt、createdAt、createdBy。

### 执行语义

- 来源数据读取：按来源物理表/视图的列（active）构造只读 SELECT；值读取使用 JDBC；不使用用户查询接口的列权限。
- **源/目标自复制保护（v1 硬化 H4）**：
  - 同数据源，或同源类型且 JDBC URL 相同（视为同一物理库）时，同 schema/表名的表→表自复制在定义/更新（400）与执行前均拒绝，覆盖 `FULL_OVERWRITE` 与 `APPEND`；标识符比较使用 `JdbcIdentifierRules`：PostgreSQL 精确大小写；MySQL 列名不区分大小写，表/库名按 `lower_case_table_names`（有连接时读取实际值；定义时无连接使用保守的大小写不敏感）。
  - 同源视图→目标表：PostgreSQL 通过 `pg_depend`/`pg_rewrite` 递归依赖探测源视图（含物化视图）是否直接或经视图链引用目标表；引用目标时拒绝，依赖探测失败也保守拒绝。MySQL 因视图依赖元数据不可靠，同源 view→table 一律保守拒绝（即使视图实际未引用目标）；跨数据源不受影响。
  - 执行前在检查/创建/清空/写入任何目标表之前再次复核（视图可能在定义后被 `CREATE OR REPLACE` 替换）；拒绝时记录失败原因且不写目标。
  - 已知边界见「实现补充 · 已知边界」。
- 目标：
  - `FULL_OVERWRITE`：目标表内数据整体替换；写入失败不能让目标表变成半截（使用临时表/事务/清理策略，PG/MySQL 分别处理并测试）。
  - `APPEND`：追加；重试可能重复，文档和 UI 说明不做 exactly-once。
  - `createTarget=true` 且目标不存在：按来源列创建目标表，带表/列注释。
  - 目标已存在：按列名/类型匹配校验；不兼容时报错，不静默丢列。兼容的既有目标表会被 `FULL_OVERWRITE` 在事务内清空并替换数据，`APPEND` 追加；采集定义即是对目标表的明确授权，操作人只应配置确定的目标表。
- 批次读取/写入；记录 rowsRead/rowsWritten；异常写 error_message（脱敏）。
- 采集目标写入后是否自动同步元数据：目标表创建/替换后应允许用户同步目标数据源元数据；是否在任务内自动调用元数据同步需实现并测试（建议：宽表物化后必须自动刷新目标资产；采集可按实现自动刷新目标元数据，至少提供明确步骤）。

## 7C 宽表物化与模型执行

### 宽表 API

- `POST /api/v1/governance/models/{id}/build` → 201 `WideTableBuildView`
  - 仅 WIDE_TABLE；要求 enabled、`definition_sql` 非空、`target_source_id`/`target_schema_name`/`target_table_name` 存在；权限 `governance:wide-table:build`。
- `GET /api/v1/governance/models/{id}/builds?page=&size=` → `PageResult<WideTableBuildView>`；权限 `governance:wide-table:read`（或已有 model:read；按最终控制器固定）。
- `WideTableBuildView`：runId、assetId、taskCode、status、targetSourceId、targetSchemaName、targetTableName、rowsWritten、errorMessage、startedAt、finishedAt、createdAt、createdBy。
- 模型 API 增加 `executionSourceId`、`targetSchemaName`、`materializedAssetId` 视图字段；逻辑模型 `executionSourceId` 可编辑；宽表 `targetSchemaName` 可编辑；`materializedAssetId` 只读。
- 审计：`GOV_MODEL_UPDATE` 记录执行绑定/目标变化；`GOV_WIDE_TABLE_BUILD` 记录运行摘要。
- **活跃宽表构建删除保护（v1 硬化 H5）**：删除模型/宽表前对模型行加 `FOR UPDATE` 锁，并检查 `gov_wide_table_build` 是否存在 `QUEUED`/`RUNNING` 构建；存在则返回 409，终态构建不阻止删除。该锁与构建行插入的外键锁串行化，避免“检查后被并发插入构建行”的竞态。

### 物化语义（v1 全量重建）

- 要求 WIDE_TABLE 目标源为 PostgreSQL/MySQL；`definition_sql` 必须为可读查询；数据库标识符按目标方言引用。
- 目标表归属：
  - 目标表不存在：允许创建。
  - 目标表存在但 `materialized_asset_id` 尚未关联到该表：返回 409，不覆盖未知表。
  - 已关联：允许重建。
- 使用唯一临时表构建；成功后切换/替换目标表；失败清理临时表且保留旧目标表。
- PG 使用事务内 DDL 或等价安全切换；MySQL 使用原子 RENAME TABLE 策略并测试。
- **运行中目标复核（v1 硬化 H5）**：目标归属检查在构建临时表前与切换前各执行一次，并重新读取模型行；若模型已被删除、不再是 `WIDE_TABLE`，或 `targetSourceId`/`targetSchemaName`/`targetTableName` 与启动时不一致，则拒绝继续/切换，旧目标表保持不变（PostgreSQL 切换事务回滚临时表），构建运行记录失败原因。用于兜底绕过 API 的删除或改目标。
- 成功后自动刷新目标数据源元数据（同步目标 schema），查找目标物理资产并写回 `materialized_asset_id`/`materialized_at`；物理资产应可在治理目录看到。
- 目标表/列注释：物化后补充表注释（宽表名称/描述）和列注释（宽表字段说明）；不破坏全局注释规则。
- 构建运行记录写 `gov_wide_table_build`；失败/取消也记录。

### 逻辑模型执行与数据集基座

Phase 6 数据集只允许物理表/视图；Phase 7 扩展：

- LOGICAL_MODEL：
  - 必须有 `execution_source_id` 与 `definition_sql`；查询时按目标执行数据源包装为子查询/视图；
  - 模型字段名映射为子查询输出列；字段权限路径包含模型资产/字段及其物理来源列（来自血缘），确保不能绕开物理列策略。
- WIDE_TABLE：
  - 仅当存在成功物化关联 `materialized_asset_id` 时允许作为数据集基座；
  - 通过物化物理资产/目标表查询；权限路径包含宽表资产/字段及其物理来源列。
- `DatasetDefinitionLoader.requireQueryable`、数据集创建校验、数据集字段来源校验、分析 UI 基座选择同步扩展。
- 大数据/列式模型执行不做（HBase/Phoenix/列式数据库不在 v1，后续评估）；逻辑模型执行数据源先支持引擎支持的类型（PostgreSQL/MySQL 真实测试，其他类型可拒绝）。
- 不改变 Phase 6 的 QueryService/权限校验入口；仍由 engine 执行最终 deny/mask。
- 模型/宽表字段的 `sourceColumnIds` 必须是物理表/视图列；物理来源列权限路径不能依赖用户声明为模型列。模型执行数据源、`definitionSql` 和宽表目标配置属于受信任建模能力，由具备建模权限的用户维护；UI/文档需明确提示，生产环境应限制该权限。

## 7D 质量执行

- 复用现有 `gov_quality_rule`，新增执行：
  - `POST /api/v1/governance/quality/rules/{id}/run` → 201 `QualityCheckRunView`；权限 `governance:quality:run`。
  - `GET /api/v1/governance/quality/check-runs?page=&size=` → `PageResult<QualityCheckRunView>`；权限 `governance:quality:read`。
  - `POST /api/v1/governance/quality/checks`（可选批量）：`{assetId?, ruleIds?}`；至少一个，触发 asset 级/规则集合检查；实现可按阶段支持并固定契约。
- `QualityCheckRunView`：runId、taskCode、assetId、ruleCount、passedCount、failedCount、errorCount、status、message、startedAt、finishedAt、createdAt、createdBy。
- 执行：
  - 用系统执行身份；不套用户列权限；只读访问被检查资产/列；不返回数据值。
  - 生成只读聚合 SQL（预编译/标识符引用），按规则类型计算指标并写 `gov_quality_result`：
    - NOT_NULL：空值数
    - UNIQUE：重复值/重复组
    - REGEX：不匹配数
    - RANGE：越界/边界
    - ROW_COUNT：行数与阈值
  - `ROW_COUNT` 表级规则 columnId 必须空；其他规则必须 columnId。
  - 结果状态 PASSED/FAILED/ERROR；`passed` 与 `metrics` JSON；`run_id` 关联调度运行。
  - 规则不存在/disabled/资产不可查询/不支持的类型：记录 FAILED/ERROR，不产生假通过；是否在调度前拒绝需明确并测试。
  - 失败/异常写批次统计和审计；不泄漏数据值。
- 质量规则/结果查询 API 保持 Phase 4 兼容；前端质量页增加运行与批次记录。

## 7E 旧 LTS 迁移与清理

旧 LTS 执行器在旧代码目录中，已能识别这些职责类别：

- 表采集 / 数据采集 / 通用采集
- 模型采集 / 数据模型
- 主数据更新 / 枚举更新
- 模式管理 / 模型表推送
- 日志文件读取

产出：

- `docs/migration/lts-task-map.md`：旧任务类别 → 新 Handler / 参数 / 触发方式 / 保留或废弃 / 验证方法。
- `docs/migration/lts-retirement.md`：旧 LTS 入口停用、双跑/只读校验、数据/任务核对、回滚、下线顺序。
- 新仓库扫描：无 LTS 依赖/类/配置；新调度 handler 清单覆盖仍保留的职责。
- 旧系统代码/部署清理属于旧仓库改造，本阶段不直接改旧系统；清单给出执行项。

## 前端

- `/governance/collections`：采集列表、创建/编辑/删除、启停、立即运行、运行历史；来源资产/目标数据源选择；写模式/自动建表提示。
- `/governance/models`：逻辑模型执行数据源选择；宽表 `targetSchemaName` 配置；物化按钮、构建状态/历史；物化后的物理资产提示。
- `/governance/quality`：规则立即运行；检查批次历史；结果页兼容。
- `/analytics/datasets`：基座资产选择扩展：物理表/视图、可查询逻辑模型、已物化宽表；展示可查询性原因。
- 调度任务页：展示 manual-only 任务（无 cron）时不要崩溃；业务页面通过 `ManualTaskService` 触发，不要求用户手动建任务。
- 菜单/按钮按 V7 权限码控制；无权限不请求；错误体 `{error,message}`。

## 测试与验收

- 既有 402 个测试继续通过。
- 调度：
  - manual-only 任务可创建、触发、运行、审计；无 cron 不注册 Quartz；定时任务回归；创建/更新/取消/并发。
- 采集：
  - 真实 PostgreSQL → PostgreSQL 全量/追加、自动建表注释、目标已存在、失败状态、重复运行、权限/审计、调度运行。
  - v1 硬化 H4（已验证：第一波 clean verify 557 tests 与 Boot 4.1.4 升级后 clean verify 558 tests，均 0 failures/errors/skipped）：同源表自复制与同源视图引用目标在定义时 400、执行前拒绝（含视图被替换场景）、MySQL 同源 view→table 保守拒绝、跨数据源允许；标识符规则按 `JdbcIdentifierRules`（MySQL 表名按 `lower_case_table_names`）。
- 宽表/模型：
  - 全量物化、临时表、失败保留旧表、目标归属 409、元数据刷新/物化资产关联、重建；逻辑模型执行数据源、数据集基座、物理列权限路径。
  - v1 硬化 H5（已验证：第一波 clean verify 557 tests 与 Boot 4.1.4 升级后 clean verify 558 tests，均 0 failures/errors/skipped）：`QUEUED`/`RUNNING` 构建期间删除模型返回 409、终态可删；运行中模型被绕过 API 删除或改目标时构建拒绝切换并保留旧目标。
  - 第二波 M9/M10/M6b（已验证：第二波 clean verify 684 tests，0 failures/errors/skipped）：V15 `switch_state` 迁移与恢复（`WideTableRecoveryAndLineageIntegrationTest`：PENDING 物理表核验通过才认领、外部/缺失表不认领、COMMITTED 标记收尾、lookup-first 元数据恢复、触发/恢复拒绝审计）；M10 MySQL InnoDB/未知引擎 fail-closed、PG/MySQL 标识符与类型映射单元测试；M6b 血缘边幂等/改目标替换/恢复后补写；采集拒绝与恢复审计。**GA 收尾真实 MySQL 8.4.13 验收已通过**：`RealMySqlGovernanceIntegrationTest` 5/5（同轮 8/8；`lctn=0/1`），覆盖 PG↔MySQL/MySQL→MySQL 采集类型、大小写、非 InnoDB 拒绝、宽表物化/切换/归属/409；日志 `commonbase-v1-real-mysql.log`，脚本 `scripts/real-mysql-governance-acceptance.sh`。
- 质量：
  - 五种规则 PASS/FAIL/ERROR、指标、批次、调度运行、权限/审计。
- LTS 文档和扫描检查。
- 测试库/开发库注释 0 缺失；旧品牌 0；前端 build 通过。
- 测试 schema/表/列必须带注释并清理。

## 并行建议

- 调度 manual-only + ManualTaskService：调度模块
- 采集 + 质量执行：治理模块（可并行）
- 宽表物化 + 模型执行 + 分析基座：治理 + analytics（可并行）
- 前端与后端并行
- LTS 映射/下线文档可并行
- 最终 root 集成、全量 verify、真实 E2E、审查与提交

## 不做

- 增量采集/CDC、字段改名映射、实时同步
- 宽表增量构建、列式/大数据目标物化
- Hive/Spark/Impala 采集源（后续批次）
- HBase/Phoenix/列式数据库不在 v1（后续评估）；Kylin 不做
- 质量行级/复杂自定义规则
- 旧系统代码删除（由旧系统单独变更）
- SeaTunnel；多节点/worker、集群属 Phase 9（未开工），v1 不支持

## 实现补充（最终口径）

### 调度与运行

- manual-only 任务 `cron_expression` 为空，不注册 Quartz 定时触发器；调度页显示“仅手动”；暂停/恢复返回 409。
- `ManualTaskService` 只复用 manual-only 任务；同 taskCode 已存在 cron 任务时返回冲突，不按 cron 任务参数执行。调度任务页的 `scheduler:task:trigger` 属受信任权限，不应授予不可信用户。
- 采集/宽表/质量运行入口传入默认任务超时 3600s；采集源 SELECT 默认 300s（受任务 timeout 上限约束）；质量查询 30s；宽表目标 DDL/DML 按任务 timeout/默认 3600s 设置查询超时。
- 启动时治理侧恢复：遗留的 QUEUED/RUNNING `gov_collection_run`、`gov_quality_check_run`、`gov_wide_table_build` 会按进程启动时间标记 FAILED/CANCELLED 并写入中断摘要，不误伤启动后新运行。

### 采集

- 来源 SELECT 标识符按方言引用，读取 active 列；目标 PG/MySQL 连接通过 DataSourceConnectionResolver。
- **采集自复制（v1 硬化 H4）**：定义/更新时校验，执行前再次校验；同源或同类型同 JDBC URL 的物理源下，同表自复制与同源视图引用目标表均拒绝；MySQL 同源 view→table 保守拒绝；PostgreSQL 依赖探测失败也拒绝；跨数据源允许。`FULL_OVERWRITE`、`APPEND` 同样适用。
- 既有目标表允许存在：先做列名/类型兼容校验；`FULL_OVERWRITE` 在事务内 DELETE+INSERT（PG/MySQL InnoDB），失败回滚保留旧数据；自动建表带表/列注释；`APPEND` 为 at-least-once，重复/重试可能重复数据。
- 采集目标元数据不自动刷新；运行后由用户同步目标数据源元数据。`createTarget` 自动建表是目标表出现的推荐方式。

### 宽表与模型

- **宽表构建删除保护（v1 硬化 H5）**：删除模型/宽表时对模型行 `FOR UPDATE` 并检查 `gov_wide_table_build` 的 `QUEUED`/`RUNNING`，存在返回 409；仅终态构建不阻止删除。构建器在临时表构建前与切换前重新读取模型行并校验仍存在、仍为 `WIDE_TABLE`、目标配置未变，否则拒绝切换并保留旧目标表（兜底绕过 API 的删除/改目标）。
- 宽表构建：目标表归属为“已物化资产 natural key 匹配”或“本宽表存在针对该目标的 SUCCEEDED 构建记录”；切换提交后先将构建行持久化为 SUCCEEDED/归属标记，再 best-effort 刷新目标元数据并回写 `materialized_asset_id`。元数据刷新失败只写重试 warning，不把数据构建降级为 FAILED；重试可恢复关联。
- 目标库 SQLException 只保留自生成摘要和 SQLState，不保存原始错误消息/cause，避免把数据值/密码带入日志、审计或调度错误。
- 物化输出列必须与声明模型字段集合完全一致（缺列/额外列均失败）。
- 模型/宽表字段 `sourceColumnIds` 只允许物理表/视图列；历史模型→模型血缘在 analytics 侧递归展开到物理列，环/无物理来源/超过 16 层 fail-closed 409。
- 模型/宽表数据集执行源动态解析：`ana_dataset.source_id` 是创建时快照，列表/详情/查询使用基座当前执行源/物化源；源变更后既有数据集可继续使用。
- **受信任建模边界**：`definitionSql` 可读取执行源中未在字段 `sourceColumnIds` 声明的物理列；数据权限只覆盖已声明的物理来源列。模型执行数据源、定义 SQL、宽表目标配置属于 `governance:model:*` 受信任建模能力，必须限制授予；UI 已明确提示。

### 第二波：宽表切换状态与恢复（M9，V15）

- `gov_wide_table_build.switch_state`（V15）：空=未进入切换或 V15 前旧记录；`PENDING`=已持久化切换意图（目标表可能已切或未切，恢复时按物理表核对）；`COMMITTED`=已确认切换成功并与 SUCCEEDED 一起写入，`switched_at` 仅此时写入；`ABORTED`=未切换或未认领目标。进入 PENDING 要求构建行仍为 RUNNING。
- 切换即视为数据提交：MySQL `RENAME TABLE` 成功后即使取消/超时到达，也按已切换处理，不把运行改记 CANCELLED/FAILED；驱动报错时按物理表判断是否已切换，无法判断则保留 PENDING 待后续恢复。
- 启动恢复按 `switch_state` 分类处理：`RUNNING+COMMITTED` 收尾为 SUCCEEDED；`PENDING` 通过只读 `WideTableTargetInspector` 检查目标表是否存在、表/列注释与列集合是否与预期宽表匹配——证明匹配才认领并转 SUCCEEDED（`verified_target_shape`/`swap_table_present`/`committed_marker`），缺失/外部/不匹配表一律 ABORTED 且不修改目标表；目标数据源不可用或目标无法检查时保留 PENDING，等待后续恢复重试；V15 前遗留 RUNNING 无 switch_state 仍按旧逻辑失败/取消并审计 `interrupted_legacy`。
- 元数据恢复：SUCCEEDED 但 `materialized_asset_id` 为空的宽表，启动时 lookup-first 查找目标物理资产（找到则直接关联，不触发额外 metadata sync；找不到再按需同步），成功后回写 `materialized_asset_id`/`materialized_at` 并补写血缘边；不重建数据、不认领未知表。元数据刷新失败仍不把已切换的数据构建降级为 FAILED。
- 审计：切换后立即写 `GOV_WIDE_TABLE_BUILD` + `stage=switched`，元数据完成后写 `stage=completed`；恢复写 `stage=recovery` 与稳定 reason code（如 `verified_target_shape`、`target_unverified`、`target_absent`、`target_uninspectable` 等）；触发被拒也写稳定 reason code；不记录驱动原始消息或数据值。启动恢复/触发对账写系统 actor（`system:wide-table-recovery`）。
- 取舍：PENDING 恢复采用**保守认领**（证据不足不认领）；不可检查时保留 PENDING 可能让该构建行在多次重启后才收敛；目标表切换与应用库标记跨库仍非原子，见已知边界。

### 第二波：MySQL 目标约束、标识符与类型规则（M10）

- **采集 MySQL 目标引擎**：既有采集目标表必须是 InnoDB；通过 `information_schema.tables` 读取 engine，非 InnoDB 拒绝（FULL_OVERWRITE/APPEND 依赖事务 DML，非事务引擎可能留下半写目标）；engine 读取失败/未知/不可读一律 fail-closed；宽表 MySQL 临时表与采集 MySQL 建表显式 `ENGINE=InnoDB`。
- **标识符规则（`JdbcIdentifierRules`）**：PostgreSQL 标识符精确大小写；MySQL 列名始终不区分大小写，表名/库名按服务器 `lower_case_table_names`（0 区分，1/2 不区分）；有 MySQL 连接时读取 `@@lower_case_table_names` 的实际值用于 DDL/DML/归属/自复制判断，无法读取时 fail-closed；定义期无连接的比较使用保守的大小写不敏感。覆盖采集、宽表物化与自复制守卫；MySQL 表被存为不同大小写时使用实际名做后续操作。
- **类型映射（PG→MySQL）**：`TEXT` → `LONGTEXT`（旧目标已存在的 `TEXT` 仍兼容接受，不强制迁移）；`BIT(n)` 保留宽度（MySQL `BIT(n)`），多位 `BIT` 映射到 PostgreSQL 目标时明确拒绝而非丢位；`TIMESTAMP WITH TIME ZONE`/`TIMESTAMPTZ` 与 `TIME WITH TIME ZONE` 映射到 MySQL 时明确拒绝并给出转 `TIMESTAMP/TIME WITHOUT TIME ZONE` 的指引，不再静默丢时区；`unsigned` 整数明确拒绝并提示；`DATETIME/TIMESTAMP` 等既有映射保留；列类型兼容校验按方言与实际目标类型，不做静默截断。
- **边界/真实验收（2027-01-01）**：MySQL 8.4.13（`lower_case_table_names=0/1`）真实验收 PASS（`RealMySqlGovernanceIntegrationTest` 5/5，同轮 8/8；日志 `commonbase-v1-real-mysql.log`）。**已知限制**：MySQL 目标 `DATETIME` 小数秒会丢失（现有映射 `DATETIME(0)`）；非 InnoDB 仅实测 MyISAM；`lower_case_table_names=2`、MySQL 9.x 未测；部分 MySQL 类型未逐一真实往返；JDBC URL 显式设置 `tinyInt1isBit=false`/`yearIsDateType=false`；`QualityExecutionService`/`AbstractJdbcMetadataConnector` 仍使用全局 `DriverManager.setLoginTimeout`；MySQL 同源 view→table 仍保守拒绝；`lower_case_table_names` 读取依赖连接权限。

### 第二波：宽表血缘边（M6b）

- 构建成功且物化资产生成/关联后，为每个 active 宽表字段写一条 COLUMN→COLUMN 血缘边（origin `WIDE_TABLE`）：宽表字段列 → 物化目标表对应物理列；同时保留声明来源边。
- 幂等与替换：同目标重建幂等（先清理本宽表生成的物化血缘边再重建）；改目标替换旧目标列边；删除资产/列时清理相关边；元数据恢复后补写。
- **trusted modeling 边界不变**：不强制宽表字段必须声明物理来源列；字段权限路径仍包含宽表字段及其已声明的物理来源列，血缘边用于可见性与追溯，不改变 trusted modeling 的权限边界说明。
- 验证：`WideTableRecoveryAndLineageIntegrationTest` 覆盖同目标重建幂等、改目标替换、恢复后补写与删除清理；真实 MySQL 8.4.13 的宽表物化/切换/归属/409 已在 `RealMySqlGovernanceIntegrationTest` 中通过（限制见上）。

### 质量

- 支持规则：`NOT_NULL`、`UNIQUE`、`REGEX`（params.pattern）、`RANGE`（params.min/max）、`ROW_COUNT`（params.min/max，兼容 minRows/maxRows）。
- 系统只读执行，不套用户列权限；结果只写指标/摘要，不写被检查数据值；规则 FAILED 是正常检查结论，存在 ERROR 时运行失败。

### 已知边界

- 真实 MySQL 8.4.13（`lctn=0/1`）已验收通过（`RealMySqlGovernanceIntegrationTest` 5/5；同轮 8/8），但 `lctn=2`、MySQL 9.x、权限/版本差异与部分类型未覆盖；DATETIME 小数秒丢失、非 InnoDB 仅 MyISAM 等限制见上。
- 第二波 M10：MySQL 目标引擎判定、`lower_case_table_names` 实测、PG→MySQL 类型映射在单元测试/SQL 断言、PostgreSQL 集成与真实 MySQL 8.4.13 中验证；**限制**：定义期无连接时表名比较采用保守大小写不敏感，可能比实际更严格；`lctn=2`/MySQL 9.x 未测。
- 第二波 M9：PENDING 恢复只在物理表可检查且与预期宽表结构/注释匹配时才认领；外部表/缺失表不认领；不可检查时保持 PENDING 待后续恢复；目标表跨库切换与标记非原子仍是边界，恢复采用保守策略。
- 采集自复制保护：PostgreSQL 函数体内间接引用不在 `pg_depend` 中（不识别）；同库但 JDBC URL 写法不同（参数顺序、主机别名等）不识别为同一物理源；MySQL 同源 view→table 一律保守拒绝（可能比实际需要更严格）；视图定义在定义校验后被替换由执行前复核兜底。
- 宽表构建保护：仅 `QUEUED`/`RUNNING` 构建阻止删除；绕过 API 的删除/改目标由构建器切换前复核兜底，但“切换前复核”与最终 `RENAME` 之间仍存在极小窗口（跨库切换无法完全原子）。
- 宽表目标表切换与应用库构建标记跨库，无法完全原子；当前把成功标记放在切换后的紧邻应用库写入，启动恢复处理遗留 RUNNING 行。
- 采集/宽表手动任务未增加请求级幂等键；同步调度/重试可能重复，APPEND 需要业务侧接受 at-least-once。
- 旧 LTS 代码/部署不在当前仓库，本阶段只产出映射和下线清单，不删除旧系统代码。
