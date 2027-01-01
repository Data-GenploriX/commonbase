# commonbase

**开源通用数据中台 / Open-source general-purpose data platform** · Apache-2.0

commonbase 是 Data-GenploriX 发起的开源通用数据中台，面向**单组织、单实例、单节点**部署。v1 覆盖数据接入/采集、治理、分析、调度与数据产品交付，内置 RBAC、列级数据策略（DENY/MASK）、审计与外部 JDBC 驱动隔离加载。**v1.0.0 GA 已发布（2027-01-01）**。

commonbase is an open-source general-purpose data platform by Data-GenploriX for **single-organization, single-instance, single-node** deployments. v1 covers data ingestion/collection, governance, analytics, scheduling, and data-product delivery, with RBAC, column-level data policies (DENY/MASK), audit logging, and isolated external JDBC driver loading. **v1.0.0 GA was released on 2027-01-01.**

> **v1.0.0 GA**：770 tests / 0 failures / 0 errors / 6 skipped · 前端 175 tests · 浏览器 E2E 12/12 · 真实 Spark/Hive/Impala 与 MySQL 验收通过。详见 [发布说明](docs/releases/v1.0.0.md) 与 [GitHub Release](https://github.com/Data-GenploriX/commonbase/releases/tag/v1.0.0)。

## 文档导航 / Documentation

**开始使用 / Getting started**
- [使用说明（用户指南） / User guide](docs/usage-guide.md)
- [部署、版本追溯与发布 / Deployment, versioning & release](docs/development/deployment.md)
- [开发、测试与生产环境 / Environments](docs/development/environments.md)
- [v1.0.0 发布说明 / v1.0.0 release notes](docs/releases/v1.0.0.md)
- [GitHub Release v1.0.0](https://github.com/Data-GenploriX/commonbase/releases/tag/v1.0.0)

**架构、能力与路线 / Architecture, capabilities & roadmap**
- [架构与模块边界 / Architecture and module boundaries](docs/architecture/commonbase-modules.md)
- [调度 SPI / Scheduler SPI](docs/architecture/scheduler.md)
- [日志与审计 / Logging and audit](docs/architecture/audit-logging.md)
- [v1 能力清单 / v1 capability matrix](docs/requirements/capability-matrix.md)
- [路线图 / Roadmap](ROADMAP.md)

**深入设计 / Detailed design**
- [Phase 2：系统与权限底座 / System and permissions](docs/architecture/phase-2.md)
- [Phase 3：调度模块 / Scheduler](docs/architecture/phase-3.md)
- [Phase 4：数据治理核心 / Governance core](docs/architecture/phase-4.md)
- [Phase 5：计算引擎 / Compute engine](docs/architecture/phase-5.md)
- [Phase 6：探索分析纵向闭环 / Analytics loop](docs/architecture/phase-6.md)
- [Phase 7：调度落地与数据管理高级能力 / Data operations](docs/architecture/phase-7.md)
- [Phase 8：数据产品集市 / Data product marketplace](docs/architecture/phase-8.md)
- [Phase 9：外部适配契约与分布式（规划）/ External adapters and distributed execution (planned)](docs/architecture/phase-9.md)

**开发规范与社区 / Development & community**
- [数据库建库建表规范 / Database standards](docs/development/database-standards.md)
- [外部 JDBC 驱动加载 / External JDBC driver loading](docs/development/external-jdbc-drivers.md)
- [参与贡献 / Contributing](CONTRIBUTING.md) · [安全策略 / Security](SECURITY.md) · [行为准则 / Code of Conduct](CODE_OF_CONDUCT.md)

## 架构 / Architecture

![commonbase 架构](docs/architecture/diagrams/commonbase-modules.png)

[交互式架构图 / Interactive diagram](docs/architecture/diagrams/commonbase-modules.html)

**技术栈 / Stack**：Java 21 · Spring Boot 4.1.4 · Vue 3 · PostgreSQL 16 · Quartz + PostgreSQL JobStore · Spring Security/JWT · Maven · npm。

## 核心能力 / What's inside

| 环节 | v1 能力 |
|---|---|
| 采 / Ingest | PostgreSQL、MySQL、Hive、Spark、Impala 数据源与元数据同步；PostgreSQL/MySQL 批量采集（全量覆盖/追加）、自动建表与类型转换、采集任务调度。 |
| 存 / 管 / Store & govern | 资产目录、分类分级、列/资产血缘、质量规则与检查、逻辑模型/宽表物化；采集/宽表可落地到 PostgreSQL/MySQL；RBAC、列/表/数据集级数据策略（DENY/MASK）、审计。 |
| 算 / Analyze | 数据集、查询模板、自助探索、CSV 导出、Cube 多维聚合、仪表盘（表格/折线/柱状）；PostgreSQL/MySQL 本地执行 + Hive/Spark/Impala 只读查询适配器。 |
| 用 / Consume | 数据产品目录、版本快照/审核/上架/下架、申请审批、授权/撤销/到期、API 查询、FILE CSV 交付。 |
| 底座 / Platform | 单节点任务调度、生产镜像与版本追溯、外部 JDBC 驱动隔离加载、JWT 会话（无 Redis 依赖）。 |

## 快速开始 / Quick start

- **操作指南**：从 [使用说明](docs/usage-guide.md) 开始（登录、系统管理、治理、分析、数据产品、调度、权限码与 FAQ）。
- **本地开发**：`docker compose -f compose.dev.yml up -d`，详见 [环境规划](docs/development/environments.md)。
- **生产部署**：按 [部署与发布](docs/development/deployment.md) 使用不可变镜像 digest、环境变量与 `compose.prod.yml`；v1 仅支持单节点单实例，**不要启动多实例**。

## 发布与制品 / Release & artifacts

- **当前版本**：`v1.0.0`（2027-01-01，Apache-2.0）；[GitHub Release](https://github.com/Data-GenploriX/commonbase/releases/tag/v1.0.0) 提供发布 jar、校验值、镜像 digest 与完整发布说明。
- **验证摘要**：770 tests / 0 failures / 0 errors / 6 skipped（6 个 opt-in 真实验收单独全 PASS）、前端 175 tests、浏览器 E2E 12/12、真实 Spark 2.4.8/3.4.4 + Hive 4.0.1 + Impala 4.5.3、真实 MySQL 8.4.13 验收通过；详见 [v1.0.0 发布说明](docs/releases/v1.0.0.md)。
- **GHCR 镜像**：`ghcr.io/data-genplorix/commonbase/backend` 与 `ghcr.io/data-genplorix/commonbase/web`（`:v1.0.0`、`:sha-…`）。当前为私有组织包，匿名拉取不可用；需有 `read:packages` 权限的凭据登录后拉取，或从源码构建。完整 digest 见发布说明 §4.1 与 Release 附件。

## 范围与边界 / Scope and limitations

- **单组织、单实例、单节点**；不要启动多实例。Phase 9（Quartz cluster、engine-worker、多节点）未开工，当前没有集群模式。
- 采集源/目标仅 PostgreSQL/MySQL；Hive/Spark/Impala 为只读查询与元数据接入；**无 CDC、实时/增量采集、文件/API/Kafka 采集、湖仓存储管理或跨源联邦查询**。
- 数据权限仅列/表/数据集级，**无行级权限**；`MASK` 不保护筛选/排序谓词；审计为应用只追加 + DB 运行账号最小权限，**非 WORM**。
- 无 SSO/MFA、推送式交付/订阅、移动端；交付方式为 API 查询与 CSV 导出。
- 完整限制清单、升级边界与证据见 [v1.0.0 发布说明](docs/releases/v1.0.0.md) 与 [ROADMAP](ROADMAP.md)。

## 参与贡献 / Contributing

欢迎缺陷报告、功能建议、文档改进与代码贡献。开始前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)、[SECURITY.md](SECURITY.md) 与 [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)。**安全漏洞请按 SECURITY.md 私下报告，不要公开提交 issue。**

## English summary

commonbase v1.0.0 is the first GA release of an open-source general-purpose data platform (Apache-2.0) for single-organization, single-instance, single-node deployments. It covers ingestion and collection (PostgreSQL/MySQL/Hive/Spark/Impala), governance (catalog, classification, lineage, quality, models and wide tables), analytics (datasets, self-service exploration, query templates, Cubes, dashboards), scheduling, and data-product delivery (version review, applications/approvals, grants, API/CSV). The platform includes RBAC, column/table/dataset-level data policies (DENY/MASK), audit logging, and isolated external JDBC driver loading.

Verification: 770 backend tests (6 opt-in real-environment tests pass separately), 175 frontend tests, 12/12 browser E2E, and real Spark/Hive/Impala/MySQL acceptance. See the [v1.0.0 release notes](docs/releases/v1.0.0.md) and [GitHub Release](https://github.com/Data-GenploriX/commonbase/releases/tag/v1.0.0).

Limitations: single-node only; no multi-node/Quartz cluster, CDC/incremental ingestion, lakehouse storage management, row-level security, WORM audit, SSO/MFA, or push delivery in v1.0.0. GHCR images are currently private organization packages and require authentication; source and Release assets are public.

## 开源历史与许可 / History & license

- 本仓库自 `v1.0.0` 起以干净根提交导入；旧私有仓库已退役，旧 commit/Release 编号仅作历史溯源。当前发布记录以本仓库 GitHub Release 与 `main` 上的发布说明为准。 / Imported from a clean root commit at v1.0.0; the former private repository has been retired and old commit/Release identifiers are historical references only.
- [Apache License 2.0](LICENSE) · Copyright 2026 Data-GenploriX and contributors · 第三方许可见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
