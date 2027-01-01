# Roadmap

当前阶段：**Phase 8 已完成，v1 核心功能闭环；v1.0.0 GA 已达成（2027-01-01）**。本地全部 GA 门禁通过：最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（6 个 skipped 为显式 opt-in 真实验收，单独运行全 PASS）、真实 Spark 2.4.8/3.4.4 + Hive 4.0.1 + Impala 4.5.3、真实 MySQL 8.4.13、SCA 复扫与许可一致、浏览器 E2E 12/12、最终 GA 镜像 prod 冒烟 PASS；发布由 tag `v1.0.0` 触发 release workflow 构建并推送 GHCR。**Phase 9（外部适配与分布式）未开工**。

本路线图不绑定日期；每个阶段以验收标准结束，先完成第一条端到端纵向闭环，再扩展广度。

> **v1 部署口径：** v1 仅单组织、单实例、单节点部署；**不要在当前版本启动多实例**。Quartz cluster、engine-worker、多节点验证属 Phase 9，尚未开工，当前版本没有相应能力或配置开关。

## Phase 0：能力对等清单与口径

- [x] 初始化仓库与项目文档基线
- [x] 冻结 v1 能力清单：流程/SSO/应用授权/通知/下载/WebSocket/实时看板不进入 v1；标签/客户群 v1 后评估
- [x] 确定列级权限口径：列不可见/脱敏、策略继承、显式拒绝、缓存隔离
- [x] 许可证：Apache-2.0
- [x] 重写口径：按功能逻辑全新实现，不搬旧代码；新页面/代码/文档不出现旧系统的 logo、品牌标识和客户信息
- [x] 部署与版本基线：v1 单组织单实例；Java 21 + Spring Boot 3.x
  - 后续 v1 收口决定：Spring Boot 4.1 升级纳入本轮 v1 并作为 GA 门禁；**4.1.4 已完成升级并合入（`c2de13b`）**，验证见「v1 硬化与 GA 门禁」

## Phase 1：工程骨架

- [x] 隔离的 Docker 开发环境（PostgreSQL + Maven/JDK 21 + Node 24）
- [x] 多模块 Maven 骨架（Java 21 + Spring Boot 3.5.16，7 个模块）
- [x] 最小可启动后端 + Actuator 健康检查
- [x] Spring Boot 3.5.16 + JPA + REST 基础配置
- [x] PostgreSQL + Flyway（V1 baseline）
- [x] JWT / Spring Security 基础认证
- [x] Vue3 前端壳
- [x] CI 与单节点无 Redis 启动验证
- [x] 品牌与配置清理检查：无旧系统 logo、标识、客户信息、旧配置/密钥

## Phase 2：系统与权限底座

- [x] 建库/建表/建列全部有注释（V2/V3；全局规则见 `docs/development/database-standards.md`）
- [x] 用户、角色、菜单、RBAC（数据库登录、每请求校验、ADMIN 全部启用资源）
- [x] 数据权限与列级策略模型（DENY/MASK、显式拒绝优先；行级权限仅留接口）
- [x] 组织树预留 SPI 与入口（无组织树表、无 CRUD/导入实现，支持多树/多对多扩展）
- [x] 权限决策接口与执行点契约（`PermissionEvaluator`；真实查询强制在 Phase 6 验收）
- [x] 权限测试用例（列不可见/脱敏、显式拒绝优先、角色并集、ORG_NODE 扩展、policyVersion 缓存隔离基础）
- [x] 轻量审计日志（PostgreSQL `audit_log`）与标准应用日志配置

## Phase 3：调度模块

- [x] `commonbase-scheduler-api`（任务模型、SPI、能力声明）
- [x] 默认实现：Quartz 2.5.2 + PostgreSQL JobStore
- [x] Fake backend 与契约测试
- [x] 任务状态、重试、幂等、日志接口
- [x] 调度权限/审计与 Vue3 任务管理页面
- [x] QRTZ 表与调度业务表/列注释（V4）

## Phase 4：数据治理核心

- [x] 数据源与连接管理（PostgreSQL/MySQL JDBC，MetadataConnector + JDBC 基类/方言，密码加密）
- [x] 元数据同步、模型、目录、分类分级、血缘
- [x] 稳定资产/列 UUID（失效/恢复，不物理删除物理元数据）
- [x] 宽表定义与数据质量规则/结果模型基础（实际物化/执行在 Phase 5/7）
- [x] 治理权限/审计、V5 迁移、治理前端页面

## Phase 5：计算引擎

- [x] `commonbase-engine` 本地适配（PostgreSQL/MySQL；Hive/Spark/Impala 查询适配器）
- [x] 查询执行、超时、取消、结果流
- [x] CSV 导出（XLSX 后补）
- [x] 列级权限校验与 NULL/PARTIAL 脱敏钩子
- [x] 大数据元数据适配器：Hive/Spark/Impala（**HBase/Phoenix/列式数据库不在 v1，后续评估**）

> **交付口径（v1 收口）**：Hive/Spark/Impala 适配器代码、方言/注册/能力契约测试已有；**M15 外部驱动加载已交付并在真实 Spark 2.4.8/3.4.4、Hive 4.0.1、Impala 4.5.3 完成验收**（默认禁用/白名单/隔离加载/DriverShim/诊断；默认构建不打包驱动；真实驱动由部署方提供）；**Spark 2 兼容是 v1 要求**，H7 实现 Spark 2（非嵌套）/ Spark 3+、4（嵌套）双模式及 `escapedStringLiterals` 两种模式校验，第一波（557 tests）、Boot 4.1.4 后（558 tests）与第二波（684 tests）clean verify 均通过（0 failures/errors/skipped），并经真实 Spark 2.4.8 验收；Spark 2 metadata 回退 nullable=null、不报分区列/索引；Spark 3.5/4、Kerberos/SSL、非 default schema 未测。详见 [README「v1 收口决定」](README.md#v1-收口决定2026-12-31)、[phase-5.md](docs/architecture/phase-5.md) 与 [external-jdbc-drivers.md](docs/development/external-jdbc-drivers.md)。

## Phase 6：探索分析纵向闭环

- [x] `commonbase-analytics` 自助探索（数据集、查询模板、受控查询与 CSV 导出）
- [x] `commonbase-analytics` 多维探索/仪表盘（Cube、ECharts 表格/折线/柱状）
- [x] 第一条端到端验收：
  登录 → 数据源 → 元数据/模型 → 列级授权 → 查询 → 脱敏/拒绝 → 导出 → 审计

## Phase 7：调度落地与数据管理高级能力

- [x] 采集、宽表、质量任务接入调度（manual-only + cron 任务）
- [x] 采集执行（PostgreSQL/MySQL 来源/目标、全量/追加、自动建表、运行记录/审计）
- [x] 宽表物化（临时表切换、目标归属保护、元数据刷新/物化资产关联、失败保留旧表）
- [x] 逻辑模型执行绑定与数据集基座扩展（物理来源列权限路径）
- [x] 质量规则执行（五类规则、批次、结果写入/审计）
- [x] 旧系统依赖 LTS 的任务职责映射、迁移和下线清单（新仓库无 LTS 依赖）

## Phase 8：数据产品集市

- [x] 数据产品模型、版本快照与目录
- [x] 上架审核、检索、申请、审批、授权
- [x] API/文件交付与审计（字段绑定快照、QUERY/EXPORT 字段视图、列级权限）
- [x] 定价/交易后置（v1 不做）

## Phase 9：外部适配契约与分布式（未开工，v1 之后）

- [ ] 阶段状态：**未开工**；以下均为 v1 之后的规划，不在 v1 范围。v1 仅单节点单实例，**不要启动多实例**
- [ ] 外部适配契约：稳定 `SchedulerBackend` / `JobRuntime` / `Plugin API`，提供 Fake、契约测试、适配器开发文档和 sandbox 边界
- [ ] 场外流通插件边界与场内基础设施 sandbox 适配层（core 提供插件契约与 sandbox；真实外部调度器、SeaTunnel、外部流通平台适配器由外部生态/项目方实现，不进入 core 主仓）
- [ ] Quartz cluster、engine-worker、多节点验证（当前版本不支持）

## v1 硬化与 GA 门禁（2026-12-31，2027-01-01 更新）

| 事项 | v1 决定 | 当前状态 |
|---|---|---|
| 单节点/单实例（H1） | 文档统一为 v1 仅单节点单实例；运行时 guard 拒绝 Quartz `isClustered=true`；Quartz cluster、engine-worker、多节点验证属 Phase 9（未开工）；**不要启动多实例** | 文档已修正；第二波 H1 运行时 guard 已实现并随 clean verify 通过（`22e89f8`）；**无法阻止多进程，单实例部署约束不变** |
| HBase/Phoenix/列式数据库 | 只修文档、不实现；**不在 v1，后续评估**；v1 引擎以 Phase 5 为范围 | 文档已修正（本轮） |
| B1/B2 安全硬化 | ROLE_ 权限码命名空间 + 生产默认凭据/启动门禁（V10） | 已验证：第一波 clean verify 557 tests，0 failures/errors/skipped；V10 空库迁移与 **V9→V10 存量库升级演练**均已验证（dev 库副本，未触碰源库；Flyway 1..10、健康 200、admin 登录/me 成功）；浏览器 E2E 12/12（最终 GA jar） |
| H4/H5 治理 | 采集自复制保护 + 活跃宽表构建删除 409 | 已验证：第一波 clean verify 557 回归通过（0 failures） |
| H6 调度 | Quartz 启动延后到 startup recovery 完成 | 已验证：第一波 clean verify 557 回归通过；Boot 4.1.4 后 clean verify 558 tests 全绿（含 Spring Test 上下文 restart 的 autoStartup 恢复修复与 `recoveryRestoresAutoStartupForLaterContextRestarts`） |
| H7/M11 引擎 | Spark 双模式校验 + 引擎健壮性 | 已验证：第一波 557、Boot4 后 558、第二波 684 clean verify 全绿；**真实 Spark 2.4.8/3.4.4、Hive 4.0.1、Impala 4.5.3 验收 PASS**；Spark 3.5/4、Kerberos/SSL、非 default schema 未测 |
| H8 前端 | 会话来源统一 + Vitest 测试框架 | 已验证：前端 11 文件/175 tests、type-check、build 通过；浏览器 E2E **12/12**（最终 GA jar，Chrome 159）；初始 chunk >500 kB 警告保留 |
| 第二波硬化（M4/M7/M8/H9/M3/M1/M2/M14/M15/M5/M6/M9/M10） | 数据策略 UI、调度暂停/快照、安全加固、测试库门禁+CI、外部驱动、集市冻结、治理恢复/类型/血缘；V11–V15 | 已验证：第二波 clean verify **684 tests** 全绿；前端 **145 tests** + build；V1–V15 空库迁移成功；M14 fresh smoke 本地通过（H2 镜像冒烟）；真实大数据/MySQL/外部驱动/浏览器 E2E 已在 GA 收尾通过（见 GA 收尾行） |
| H2 生产镜像/版本追溯/M14 fresh smoke | 后端 JRE 镜像 + 前端 nginx 镜像（digest 固定/非 root/read_only/prod profile）、`compose.prod.yml`、`release.yml`、`deployment.md`、`/actuator/info` | 已验证（本地镜像冒烟 PASS，`commonbase_v1_h2_smoke`；Flyway V1–V15、health 200、SPA/安全头、login/`/me` ADMIN、info 字段、无凭据/公开 dev 凭据 fail-closed）；**最终 GA 镜像 prod 冒烟 PASS**（DB 角色/权限、健康、安全头、许可、版本追溯、审计）；`release.yml` 已配置，GHCR 由 tag `v1.0.0` 的 release workflow 构建推送（私有归档阶段的 Release #1 成功，digest 见发布说明）；release 镜像须干净 tag 构建 |
| GA 收尾（真实环境/MySQL/SCA/安全调度策略前端/DB 角色/升级） | Spark2/3、Hive4、Impala、M15 真实驱动与 Spark2 metadata 回退；MySQL 8.4.13；SCA 修复与许可；bootstrap/JWT 审计/M7/M8/M4 校验/前端 L4；DB 最小权限；升级 runbook | **已完成（2027-01-01）**：最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（6 个 opt-in 真实验收单独全 PASS）；Spark2.4.8/3.4.4/Hive4.0.1/Impala4.5.3 PASS；MySQL 5/5 PASS；SCA 复扫与许可一致（web 0/0/0/0、backend 0/0/87/26、依赖层无未修复 C/H/M、103 jar = 7 自有 + 96 第三方 + 50 npm）；调度 100 tests、策略 103+16、前端 175 tests、E2E 12/12；最终 GA 镜像 prod 冒烟 PASS；DB 角色新装/存量 runbook 冒烟 PASS；V10→V15 此前候选 jar PASS；GHCR 由 tag `v1.0.0` release workflow 发布。已知限制见下 |
| Spark 2 兼容 | v1 必须兼容 Spark 2；H7 实现 Spark 2（非嵌套）/ Spark 3+、4（嵌套）+ 默认/遗留 `escapedStringLiterals` 双模式校验，raw string 拒绝 | 已实现并随第一波 557、Boot4 后 558、第二波 684 clean verify 通过；**真实 Spark 2.4.8（Hive JDBC 1.2.1 + Hadoop 2.7.3）PASS**；Spark3.4 服务端接受 nested/raw 而 guard 保守拒绝；Spark2 metadata 回退 nullable=null、无分区列/索引；Spark 3.5/4、Kerberos/SSL、非 default schema 未测 |
| 数据策略 UI（M4） | 纳入 v1；USER/ROLE 主体、DATASET/TABLE/COLUMN 资源、QUERY/EXPORT、DENY/MASK；V11 菜单 | **已实现并验证**（`72d2d0e` + V11；`/system/data-policies`、`menu:system:data-policies`；旧/不支持行只读；ORG_NODE/PREVIEW/行级策略不做；前端 175 tests/build + E2E 12/12 通过）；GA 收尾增加严格枚举/格式/存在性校验与 contentDigest；旧非法行 PUT 重写 400、DELETE 允许 |
| Spring Boot 4.1 升级 | 纳入本轮 v1，并作为 **GA 门禁**；目标 4.1.4+ 作为最低安全版本（后续可评估 4.2.1），不选 4.0.x，不能停在受 CVE-2026-59458 影响的 4.1.3 | **已完成并验证**（`c2de13b` 合入；clean verify 558 tests/0 failures/errors/skipped；Boot 4.1.4/Framework 7.0.12/Security 7.1.4/Tomcat 11.0.30/Hibernate 7.4.18/Flyway 12.4.0/Quartz 2.5.2；GA 收尾覆盖 Logback 1.6.8/Jackson 3.1.10 修复 SCA 中危，Boot parent 保持 4.1.4；web 基础镜像升级后复扫 0/0/0/0；最终 GA 制品复扫与许可一致性通过） |
| Hive/Spark/Impala 外部驱动加载（M15） | 目录/白名单/隔离加载/DriverShim/诊断；默认 warn-only，可 fail-fast；默认构建不打包驱动 | **已实现并在真实 Spark2.4.8/3.4.4、Hive4.0.1、Impala4.5.3 验收通过**（`e5e9191` + 真实驱动版本组合）；默认构建不打包；Spark2 需 Hive JDBC 1.2.1 + Hadoop 2.7.3；Impala 驱动需自备并确认许可；真实认证/SSL/非 default schema 与 Spark 3.5/4 未测；见 [external-jdbc-drivers.md](docs/development/external-jdbc-drivers.md) |
| v1 GA | 以上门禁全部通过后发布 v1.0.0 GA | **已达成（2027-01-01）**：最终 clean verify **770/0/0/6**（6 skipped 为 opt-in 真实验收，单独全 PASS）；最终 GA 镜像 prod 冒烟 **PASS**；浏览器 E2E **12/12**；SCA/许可复扫通过；真实 Spark/Hive/Impala、MySQL 验收 PASS；升级边界与已知限制保留；公开仓库 Release #2（tag `v1.0.0`）成功：GHCR backend `sha256:9805bd21…`、web `sha256:7e88c640…`（见发布说明）；私有归档阶段 Release #1 为历史记录 |

**第一波验证证据（2026-12-31）**：

- 后端最终 `mvn clean verify`（专用库 `commonbase_v1_sec`）BUILD SUCCESS（含打包/repackage）：**557 tests，0 failures/errors/skipped**；日志 `commonbase-v1-sec-verify2.log`。
- 前端 `npm test` **66/66** 通过、`npm run build` 通过（Lead 独立重跑）；未包含真实浏览器 E2E。
- **V9→V10 存量库升级演练（通过）**：dev 库 `commonbase`（V1–V9）仅复制到专用库 `commonbase_v1_upgrade`（未触碰源库、源库仍为 V9），用第一波 jar（Boot 3.5.16）以显式 dev profile 启动；Flyway 应用 V10 成功（`flyway_schema_history` 到 1..10），`/actuator/health` 200，`admin` 登录与 `/auth/me` 成功（admin + ADMIN）。
- 第一波提交：`7e13742`（安全 B1/B2）、`61526ee`（引擎 H7/M11）、`d3bb869`（治理 H4/H5）、`f01f4ea`（调度 H6）、`4b5e049`（前端 H8）、`f9a0541`（文档）；均未 push。
- GA 收尾补齐（2027-01-01）：真实 Spark/Hive/Impala、真实 MySQL、SCA 修复、浏览器 E2E 已完成，v1.0.0 GA 已达成；发布由 tag `v1.0.0` 的 release workflow 执行。见「GA 收尾验证与已知限制」。

**Boot 4.1.4 验证证据（2026-12-31）**：

- **合入**：`c2de13b build: upgrade Spring Boot to 4.1.4` fast-forward 合入 `v1-hardening`（70 文件：7 POM、17 main Java、46 test Java；未改 docs/V1–V10/前端/CI）；未 push。
- **全量验证**：专用库 `commonbase_v1_boot4` 上 `mvn clean verify` BUILD SUCCESS：**558 tests，0 failures/errors/skipped**（103 个测试类，耗时 12:34）；jar 66,133,822 bytes（20:15:39）；日志 `commonbase-v1-boot4-verify.log`；跨上下文定向 18/18 通过。
- **实际依赖（fat jar）**：Boot 4.1.4、Framework 7.0.12、Security 7.1.4、Tomcat 11.0.30、Jackson databind 3.1.9、Hibernate ORM 7.4.18.Final、Validator 9.1.6、Flyway 12.4.0、Quartz 2.5.2、Nimbus 10.9.1、PostgreSQL 42.7.15、MySQL Connector/J 26.10.0、Logback 1.5.38、Micrometer 1.17.4、HikariCP 7.0.2、Spring Data JPA 4.1.4；无 Boot 3/Framework 6/Security 6/Tomcat 10/Hibernate 6/Flyway 11/Jackson 2 databind 残留。
- **SCA**：OSV 抽检 26 关键包 none；核对 Spring 4.1.4/7.0.12/Security 7.1.4 公告修复线覆盖。该结论为 Boot4 阶段结果；完整 SCA/依赖树/镜像复扫已在 GA 收尾完成（见「GA 收尾验证与已知限制」）。
- **V1–V9→V10 存量库升级冒烟（Boot4/Flyway 12，通过）**：dev 库 `commonbase`（仍 V1–V9，未触碰）只读复制到 `commonbase_v1_boot4_v9`；Boot4 jar + dev profile 启动：Flyway 12.4.0 validate 10 migrations 并应用 V10 成功（history 1..10）；health 200；admin 登录与 `/auth/me` 成功（ADMIN）；health 响应新增 `groups` 字段；当时 `/actuator/info` 仍为 `{}`，H2 已补版本追溯（见下节）。
- **GA 收尾补齐（2027-01-01）**：Boot4 阶段列出的 SCA、MySQL、Spark、E2E 等已在 GA 收尾完成，v1.0.0 GA 已达成；见「GA 收尾验证与已知限制」。

**第二波验证证据（2026-12-31）**：

- 后端：全新库 `commonbase_v1_wave2_final` 上 `mvn -B -ntp clean verify` BUILD SUCCESS：**684 tests，0 failures/errors/skipped**（耗时 14:24；jar 66,236,019 bytes；日志 `commonbase-v1-wave2-verify2.log`）；V1–V15 空库迁移全部成功；首轮 3 个失败修复后定向复验 22/22。
- 前端：`npm test` 9 文件/145 tests 全过、`npm run type-check`、`npm run build` 通过（Lead 独立重跑）。
- 第二波提交：`72d2d0e`（M4+V11）、`b130d1e`（M7/M8+V12）、`22e89f8`（H1）、`cace2f0`（H9/M3/M1/M2+V13）、`8a1944f`（M14+V14+CI）、`4ca5661`（M9/M10/M6b+V15）、`e5e9191`（M15）、`8affdf4`（M5/M6a）；均未 push。
- 模块结果：M4 数据策略 UI 已实现（USER/ROLE、QUERY/EXPORT、DENY/MASK、V11）；M7/M8 DB `paused` 期望态 + 运行快照（V12），pause 仅抑制 cron；H1 运行时拒绝 Quartz `isClustered=true`；H9 用户 ADMIN 集合写操作按 ADMIN 行锁、M3 乐观锁 409（V13）、M1 密码策略+登录限流、M2 可信代理/403 独立审计/审计 append-only+DB 最小权限；M14 测试库硬门禁+CI `backend-test`/`backend-smoke`/`frontend`（**M14 fresh smoke 本地通过 H2 镜像冒烟**）+ V14；M9 宽表 `switch_state` 恢复/元数据恢复/切换审计（V15）、M10 采集 MySQL InnoDB/大小写/类型映射、M6b 宽表血缘边；M15 外部驱动加载（真实 Spark2/3/Hive4/Impala 验收已通过）；M5/M6a 集市快照 schema v2+指纹、旧快照 fail-closed、catalog/delivery 可用性同源；M14/V14 取舍见 database-standards。
- GA 收尾补齐（2027-01-01）：真实 Spark/Hive/Impala、真实 MySQL、SCA 修复与浏览器 E2E 已完成，v1.0.0 GA 已达成；发布由 tag `v1.0.0` 的 release workflow 执行。见「GA 收尾验证与已知限制」。

**H2 与 M14 fresh smoke 验证证据（2026-12-31）**：

- **交付物**：`Dockerfile`（JRE 21、digest 固定、UID/GID 10001、只含 JRE + 已测试 jar）、`docker/web.Dockerfile` + `docker/nginx.conf`（H2 当时为 nginx-unprivileged 1.27-alpine digest 固定、UID/GID 101、SPA + `/api`/`/actuator` 反代；GA 收尾已升级为 1.31.7-alpine，见「GA 收尾验证」）、`.dockerignore`、`compose.prod.yml`、`.github/workflows/release.yml`、[docs/development/deployment.md](docs/development/deployment.md)；两镜像均 `read_only` + `tmpfs /tmp` + `cap_drop: ALL` + `no-new-privileges`，运行于 prod profile。
- **本地镜像冒烟（PASS，日志 `commonbase-v1-h2-smoke.log`）**：本地 `commonbase-backend:local` / `commonbase-web:local`（本次由 task-78 工作树构建；正式 release 镜像须干净 tag 构建）+ 一次性库 `commonbase_v1_h2_smoke`（prod profile + 非默认密钥）：Flyway V1–V15 成功；backend/web/postgres healthy；经 nginx `/actuator/health` 200 UP（`groups`）、SPA root/login fallback/assets 200、安全响应头（CSP/X-Content-Type-Options/X-Frame-Options/Referrer-Policy/Permissions-Policy）、`/api/v1/auth/login` 200、`/me` 200 ADMIN（permissions 111）。
- **`/actuator/info` 实测（200，不再 `{}`）**：`build.version=0.1.0-SNAPSHOT`、`build.time`、`git.commit.id=8affdf4eb319b5036856fb4c7be68124b15f19e3`（完整 40 位）、`git.branch`、`app.imageDigest=sha256:a6a247…`（由部署 env `COMMONBASE_BACKEND_IMAGE_DIGEST` 注入，非镜像自证）。
- **prod 镜像 fail-closed**：无凭据启动 exit 1；公开开发默认凭据启动 exit 1（数据库可达时验证）。
- **GA 收尾补齐（2027-01-01）**：真实 Spark/MySQL/Impala、SCA 修复、最终 SCA 复扫与浏览器 E2E 已完成，v1.0.0 GA 已达成；GHCR 发布由 tag `v1.0.0` 的 release workflow 执行；公开仓库 Release #2 成功（镜像与 digest 见发布说明），私有归档阶段 Release #1 为历史记录；release 镜像由 tag commit 构建，digest 与校验值以 Release 产物为准。

**GA 收尾验证与已知限制（2027-01-01，v1.0.0 GA 已达成）**：

- **最终验证与 GA 结论**：最终 `mvn -B -ntp clean verify`（全新库 `commonbase_v1_ga_final`，9 模块）BUILD SUCCESS：**770 tests / 0 failures / 0 errors / 6 skipped**（12:03 min）；6 个 skipped 为 `RealBigDataEnvironmentTest` 1 + `RealMySqlGovernanceIntegrationTest` 5，均为显式 opt-in 真实验收测试，已分别单独运行 PASS。首次 run1 的 2 个契约测试失败源于写死 1/2/3 月 cron 跨年，仅改测试为动态未来三月后 run2 通过，两套契约各 18/18。最终前端 175 tests、type-check、build 通过；E2E 12/12；最终 GA 镜像 prod 冒烟 PASS；真实大数据、真实 MySQL、SCA 复扫与许可均通过；**v1.0.0 GA 已达成（2027-01-01）**。发布由 tag `v1.0.0` 触发 release workflow；公开仓库 Release #2 成功（镜像与 digest 见发布说明），私有归档阶段 Release #1 为历史记录。正式发布说明见 [docs/releases/v1.0.0.md](docs/releases/v1.0.0.md)。
- **真实大数据**：Spark 2.4.8（自建 Java 8 镜像；Hive JDBC 1.2.1 + Hadoop 2.7.3）、Spark 3.4.4（Hive JDBC 2.3.9；3.1.3 交叉）、Hive 4.0.1（JDBC 4.0.1）、Impala 4.5.3（Cloudera JDBC 2.6.33.1062）四环境 PASS；M15 真实驱动由生产 loader 加载。Spark2 metadata 回退 `SHOW TABLES IN` + `DESCRIBE [TABLE|FORMATTED]`，`nullable=null`、不报分区列、索引为空；`SparkMetadataFallbackTest` 4/4 + `RealBigDataEnvironmentTest` 1/1（单独运行 5 tests 0/0/0，environments executed=4 failures=0）。限制：Spark 3.5/4、Kerberos/SSL、非 default schema 未测；Spark3 服务端接受 nested/raw 而 H7 guard 保守拒绝；Spark2 需 Hive JDBC 1.2.1；Impala 驱动需自备并确认许可。日志 `commonbase-v1-real-spark-hive.log`。
- **真实 MySQL**：8.4.13 `lctn=0/1` 双容器，`RealMySqlGovernanceIntegrationTest` 5/5（同轮 8/8）PASS；覆盖 PG↔MySQL/MySQL→MySQL 采集类型、大小写、非 InnoDB 拒绝、宽表物化/切换/归属/409；新增 `scripts/real-mysql-governance-acceptance.sh`。限制：DATETIME 小数秒丢失（映射 DATETIME(0)）、非 InnoDB 仅测 MyISAM、`lctn=2`/MySQL 9.x 未测、部分类型未逐一往返、部分服务仍用全局 `DriverManager.setLoginTimeout`。日志 `commonbase-v1-real-mysql.log`。
- **SCA/供应链/许可**：基线报告识别 web 基础镜像 EOL（3 Critical/75 High）、Logback 1.5.38/Jackson-core 3.1.9 两个 Medium 与 LICENSE/NOTICE 缺口；已升级 web 基础镜像为 nginx-unprivileged 1.31.7-alpine（Alpine 3.24.2 + `apk upgrade`），根 POM 覆盖 Logback 1.6.8/Jackson BOM 3.1.10（Boot 4.1.4 不变）。最终复扫：依赖 **103 jar = 7 自有 + 96 第三方 Maven 组件**（4 个升级，无增删），OSV 103 包 0 命中 + 厂商/CVE 交叉核对**无未修复 Critical/High/Medium**；web Trivy **0/0/0/0**（Alpine 3.24.2，71 包）；backend **0/0/87/26**（Ubuntu 22.04，143 包，可接受）；notices 覆盖 96 个第三方组件 + 7 个自有模块 + **50 个 npm 生产包**，7 个 copyleft 义务提示；`META-INF/LICENSE`/`THIRD-PARTY-NOTICES.md` 与仓库、jar、两镜像一致；Actions 40 位 SHA、npm audit 0。**限制**：Trivy Java DB 重试超时，仅扫 OS 包，语言层由 OSV+厂商覆盖；OSV Maven 映射缺口；无 SBOM/签名/provenance；Maven wrapper/依赖锁、Node dev 镜像 root/x64（仅开发）、APKINDEX 未固定、法律审查未完成；最终 GA 制品 hash 见 SCA 报告，最终 tag 工件 hash 在重建后记录于 SCA 报告与发布记录。
- **安全/调度/策略/前端 L4**：M1 bootstrap roles 必须含 ADMIN；M2 401 `AUTHENTICATION_FAILED`（missing_token/token_invalid/token_expired/user_unavailable，独立事务、请求级去重、不记录 token）；M7 cron 120；M8 手动触发原子性 + 周期性 stale-run 对账（stale QUEUED 重投/递进、stale RUNNING→FAILED+ERROR 解除阻塞、在途 token 保护）；M4 策略严格枚举与引用存在性校验（USER/ROLE 正整数且存在、DATASET/TABLE/COLUMN UUID 且存在、ORG_NODE 不校验；旧行可读可评估、UI 只读无删除、PUT 重写旧非法行 400、DELETE 允许）；`contentDigest` 为 PG 原生全字段 SHA-256（O(N)、64 位截断）。前端 11 文件/175 tests、type-check、build 通过；E2E **12/12 passed / 0 failed / 0 flaky / 0 skipped**（系统 Chrome 159、最终 GA jar）；初始 chunk 约 1,067 kB 警告保留。
- **审计 DB 最小权限**：`compose.prod.yml` 的 `db-init`/`db-grants` 将迁移 owner 与运行账号 `commonbase_app` 分离（`COMMONBASE_APP_DB_PASSWORD`；Flyway 用 `SPRING_FLYWAY_*`）；`audit_log` 对运行账号仅 `SELECT`/`INSERT`，`flyway_schema_history` 无权限，无 DDL。最终 GA 镜像 prod-profile 全新库冒烟 PASS（`commonbase-v1-ga-final-smoke.log`）；新装/旧 owner 升级冒烟 PASS（`commonbase-v1-audit-roles.log`；无 V16）。**边界**：owner/DBA/超级用户仍可改删、运行账号可 INSERT 任意审计行、无触发器/哈希链/WORM/SIEM/自动保留；受管 PostgreSQL、生产 DBA 窗口与生产规模备份恢复未验证。存量 runbook 见 [deployment.md](docs/development/deployment.md) 第 4.3 节。
- **L1/L2**：L1 旧类型/服务名已修正并核对，低优先残余为 V7 `rule_ids` 注释（实际 BIGINT）、V4 `cron_expression` 缺 NULL=manual-only（V7 改为可空但未补注释）、注释测试仅 V4/V5。CSV 公式中和覆盖前导空白/控制字符后的 `=`/`+`/`-`/`@`（`CsvFormatTest` 5/5，包含在最终 clean verify）；非基础 JDBC 类型导出保真度有限；MASK 不抗 filter/sort 推断（已接受边界）；审计无自动保留，DBA 手工处理，无 WORM/SIEM。
- **L5 升级 runbook**：最终 clean verify 在全新库验证 V1–V15 全部迁移成功；存量 V10 → V15 升级冒烟通过（此前候选 jar；`commonbase-v1-v10-v15-upgrade.log`，V11–V15 未变更）；**最终 GA 镜像未单独重跑 V10→V15 与存量升级**；最终 GA 镜像新装 DB 角色冒烟 PASS；DB 角色存量升级 runbook 冒烟（旧 owner → `db-init` → 新 backend，使用同一 `docker/db` 脚本）PASS；V9 先走 V9→V10 再走 V10→V15（未单独做 V9→V15 一次性冒烟）；旧 `field_bindings` 数组/V8-V9 已发布产品需重新提交发布；V11–V15 按序应用并先备份；DB 角色分离无 schema 迁移；Phase 9 testkit 未发布（`FakeSchedulerBackend`/`SchedulerBackendContractTest` 在 app test 源集）。
- **发布与已知限制**：GHCR 发布由 tag `v1.0.0` 的 release workflow 执行；公开仓库 Release #2 成功（镜像与 digest 见发布说明），私有归档阶段 Release #1 为历史记录；最终 GA 镜像未单独重跑 V10→V15 与存量升级；Spark 3.5/4、Kerberos/SSL/非 default schema、MySQL DATETIME/MyISAM/lctn=2/9.x、Trivy Java DB/SBOM/签名、受管 PostgreSQL/生产 DBA 窗口、低优先 L/S、多节点/Phase 9 等限制保留。完整清单见 [docs/releases/v1.0.0.md](docs/releases/v1.0.0.md) 第 6 节。

## 当前里程碑

**v1.0.0 GA 已达成（2027-01-01）；Phase 9（外部适配与分布式）未开工**：Phase 6 先完成第一条包含列级权限的端到端业务闭环，Phase 7 补齐采集/宽表/质量，Phase 8 完成数据产品集市与交付；第一波 557 tests、Boot4 后 558 tests、第二波 684 tests 均全绿，最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（6 个 opt-in 真实验收单独全 PASS）；前端 66→175 tests/build；H2 本地镜像冒烟与 M14 fresh smoke PASS；真实 Spark 2.4.8/3.4.4、Hive 4.0.1、Impala 4.5.3、MySQL 8.4.13 验收 PASS；最终 GA 镜像 prod 冒烟 PASS；SCA 复扫与许可一致；浏览器 E2E 12/12；DB 角色/V10→V15 升级冒烟 PASS。发布由 tag `v1.0.0` 触发 release workflow；公开仓库 Release #2 成功，镜像与 GHCR digest 见发布说明（私有归档阶段 Release #1 为历史记录）。

## v1 后评估

以下能力不进入 v1，待核心闭环完成后另行设计：

- 标签 / 客户群（数据模型、计算、动态/静态群、快照）
- 流程 / Activiti 与审批
- SSO / 第三方应用授权
- 通知 / 下载 / WebSocket 推送
- 实时看板
- 多租户（集团共用 / SaaS）
- 数据产品定价、交易、结算
- HBase / Phoenix / 列式数据库适配（本轮仅修文档，不实现；后续评估）
