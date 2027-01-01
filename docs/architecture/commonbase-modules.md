# commonbase 架构与模块边界

> 交互式图：[commonbase 模块边界与部署形态](diagrams/commonbase-modules.html)
>
> 图中 `engine-worker`、`HBase`、`Phoenix` 等标注属于 Phase 9 或后续规划，**不在 v1**；v1 仅单节点单实例。

> **v1 部署口径（重要）**：v1 仅支持**单组织、单实例、单节点**部署；**不要在当前版本启动多实例**。Quartz cluster、engine-worker、多节点验证属 Phase 9，**尚未开工**；当前版本没有这些能力，也不存在通过配置开启的集群/多实例模式。

## 1. 总体架构

commonbase 采用**模块化单体**：默认一个 Spring Boot 进程 + PostgreSQL，按业务域拆 Maven 模块；模块间只通过公开服务接口交互，禁止跨模块直接写表。v1 为**单组织、单实例、单节点**部署，不支持多实例/集群部署；Quartz cluster、engine-worker 与多节点验证是 Phase 9 的未开工规划。

## 2. 核心模块

| 模块 | 职责 | 关键边界 |
|---|---|---|
| `commonbase-app` | 启动、配置装配、统一 REST 入口 | 不含业务逻辑 |
| `commonbase-system` | 用户、角色、权限、数据权限、组织、审计日志 | 身份、策略决策与轻量审计 |
| `commonbase-governance` | 数据管理与元数据/目录 | 数据源、采集、模型、目录、宽表、质量（标签/客户群 v1 后评估） |
| `commonbase-analytics` | 自助探索 + 多维探索 | 分析消费侧，共用查询/结果/导出内核 |
| `commonbase-market` | 数据产品集市 | 产品目录、申请审批、授权、API/CSV 交付，不承载查询执行 |
| `commonbase-engine` | 查询执行与引擎适配 | 不承载业务规则；只负责执行与适配 |
| `commonbase-scheduler-api` | 调度 SPI 与执行引擎契约 | 业务模块只依赖 API，不 import Quartz |
| `commonbase-scheduler` | 默认 Quartz 实现 | 通过 API 被装配，可替换其他实现 |

后续：`commonbase-plugin-api`（插件契约）目前只做规划，不急着单独建工程。

外部适配器（其他调度器、SeaTunnel、外部流通平台）由外部厂商/社区/项目集成方实现，采用独立模块、独立发布，不进入 core 主仓依赖；core 只维护公开 SPI、Fake/契约测试、适配器文档和 sandbox 边界（见 `docs/architecture/phase-9.md`）。这些契约与外部适配属 **Phase 9（尚未开工）**，不在 v1。

### `commonbase-governance` 内部包边界

- `source` / `collection`：数据源与采集
- `model` / `catalog` / `lineage`：模型、资产目录、血缘
- `wide-table` / `quality`

对外通过 `CatalogService` / `ModelService` / `CollectionService` / `LineageService` 等模块服务 API 交互，不暴露内部 repository/entity。

### `commonbase-analytics` 内部包边界

- `selfservice`：数据集、字段、临时加工、取数模板
- `olap`：Cube、维度指标、仪表盘、报表
- `query`：共享查询/结果/导出内核

### 边界约束

- 模块只通过公开 API 交互，不允许直接依赖其他模块的 DAO；
- 每个模块拥有自己的表与仓储，共用 PostgreSQL 实例；
- 认证、权限、审计由 `commonbase-system` 提供横切契约；
- 审计日志使用 `commonbase-system` 的 `AuditService`，应用运行日志使用标准 SLF4J/Logback，不引入全局自研 Logger；
- 列级权限是横切能力，覆盖查询、预览、导出、缓存和审计；
- v1 只有 `commonbase-engine` 的进程内本地执行；Phase 9 规划的远端 `engine-worker` 尚未实现，当前没有可用的远程执行接口/模块交付。

## 3. 运行时形态

### 单节点（v1 唯一支持形态）

- 一个 Spring Boot 进程 + PostgreSQL
- engine 本地执行
- Quartz + PostgreSQL JobStore（非集群：`isClustered=false`，`SchedulerCapabilities` 声明 `cluster=false`）
- H1 运行时 `QuartzSingleNodeGuard` 拒绝 `org.quartz.jobStore.isClustered=true`（启动 fail-fast）；但不能阻止多个独立进程，单实例部署约束不变
- JWT 认证；Redis 可选，默认不装
- 无 ZooKeeper / MQ 也能运行
- 单节点生产镜像/Compose、`/actuator/info` 版本追溯与发布流程见 [`deployment.md`](../development/deployment.md)（H2 本地镜像冒烟 PASS；GA 收尾：DB 运行账号最小权限、依赖/镜像 SCA 复扫与许可一致、notices 入制品、最终 GA 镜像 prod 冒烟 PASS；GHCR 由 tag `v1.0.0` 的 release workflow 发布；公开仓库 Release #2 成功（镜像与 digest 见发布说明），私有归档阶段的 Release #1 保留为历史记录）；Hive/Spark/Impala 外部驱动见 [`external-jdbc-drivers.md`](../development/external-jdbc-drivers.md)（默认不打包驱动；真实 Spark2.4.8/3.4.4、Hive4.0.1、Impala4.5.3 已验收；Spark3.5/4、Kerberos/SSL、非 default schema 未测）
- **v1 仅此形态：单节点单实例；不要启动多实例**

### Phase 9 规划：集群 / 远程执行（未开工，v1 不可用）

以下内容只是 Phase 9 规划，**当前版本不具备，也没有可通过配置开启的开关；不要把 v1 部署成多实例**：

- Quartz cluster（PostgreSQL 行锁互斥）与多节点调度/reconcile
- 独立 `engine-worker` 模块/服务与远程执行协议（Worker 注册/路由/取消/超时等）
- 多节点验证（多 Web 节点 + engine-worker + Quartz cluster）

详见 [`phase-9.md`](phase-9.md)（Phase 9 未开工）。

## 4. 引擎执行

- `commonbase-engine` 负责查询执行、超时、取消、结果流、数据质量和导出执行；
- v1 仅**进程内本地执行**，直接连接外部数据引擎；
- v1 引擎范围以 Phase 5 为准：PostgreSQL/MySQL 本地执行 + Hive/Spark/Impala 适配器；**HBase、Phoenix、列式数据库不在 v1，后续评估**；
- Hive/Spark/Impala 默认构建不打包外部 JDBC 驱动；**M15 外部驱动加载已交付**（默认禁用；目录 + 硬编码白名单 + 隔离类加载 + `DriverShim` + 启动诊断；默认 warn-only，可 fail-fast；真实驱动已在 Spark 2.4.8/3.4.4、Hive 4.0.1、Impala 4.5.3 完成查询/元数据/guard 验收；Spark2 metadata 回退 nullable=null、无分区列/索引；见 [`external-jdbc-drivers.md`](../development/external-jdbc-drivers.md) 与 [`phase-5.md`](phase-5.md)）；**Spark 2 兼容是 v1 要求**，H7 的 Spark 2（非嵌套）/ Spark 3+、4（嵌套）双模式校验已实现并通过第一波、Boot 4.1.4 与第二波 clean verify，且真实 Spark 2.4.8 验收通过；Spark3.4 服务端接受 nested/raw 而 guard 保守拒绝；Spark 3.5/4、Kerberos/SSL、非 default schema 未测；
- 独立 `engine-worker` 属 Phase 9（未开工），v1 不可用，当前不能切换到远程执行；
- 引擎不承担业务语义，查询规则留在 `commonbase-analytics` / `commonbase-governance`。

## 5. v1 范围决定

- 部署：单组织、单实例、单节点（不做多租户）；**不要启动多实例**；Quartz cluster、engine-worker、多节点验证属 Phase 9（未开工），不在 v1；
- 技术栈：Java 21 + Spring Boot 4.1.4（已升级并验证，提交 `c2de13b`）；Spring Boot 4.1 升级纳入本轮 v1 并作为 **GA 门禁**，4.1.4+ 为最低安全版本（后续可评估 4.2.1，不选 4.0.x/不停在 4.1.3）；
- v1 不做：流程/Activiti、SSO/应用授权、通知/下载/WebSocket、实时看板；
- 引擎：HBase/Phoenix/列式数据库不在 v1，后续评估；HBase/Phoenix 本轮只修文档、不实现；Kylin 等旧 REST 引擎不做；
- Spark：必须兼容 Spark 2；H7 已实现 Spark 2（非嵌套）/ Spark 3+、4（嵌套）双模式校验（含 `escapedStringLiterals` 两种模式）与 raw string 拒绝，已通过第一波、Boot 4.1.4 升级后与第二波 clean verify（557/558/684 tests，均 0 failures），并在真实 Spark 2.4.8（Hive JDBC 1.2.1 + Hadoop 2.7.3）通过验收；Spark 3.5/4、Kerberos/SSL、非 default schema 与 Spark2 metadata 回退限制（nullable=null、无分区列/索引）保留；
- 日志：操作/审计日志进入 `commonbase-system`；应用运行日志走 SLF4J/Logback；不采用全局单例 Logger、RabbitMQ 日志链路或 HDFS/Impala 日志检索；
- 标签/客户群：v1 完成后评估，当前只保留数据集/宽表/查询/调度/权限等基础能力；
- 列级权限：列不可见 + 列脱敏，行级权限保留接口；数据策略 UI 已实现（M4，V11 菜单 `menu:system:data-policies`；USER/ROLE、DATASET/TABLE/COLUMN、QUERY/EXPORT、DENY/MASK；ORG_NODE/PREVIEW/行级策略不做；V11–V15 迁移见 database-standards）。
