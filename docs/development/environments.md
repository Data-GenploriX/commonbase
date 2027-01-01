# 开发、测试、生产环境规划

> **v1 收尾/GA 文档状态（2027-01-01，v1.0.0 GA 已达成）**：本文的安全默认值门禁、显式 dev profile、V10–V15 迁移、测试库门禁与真实环境验收依据最终代码/证据整理；第一波 clean verify 557 tests、Boot 4.1.4 后 558 tests、第二波 **684 tests（均 0 failures/errors/skipped）**；最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（6 个 skipped 为 opt-in 真实验收，单独运行全 PASS），前端 66→175 tests/build；**H2 生产镜像、`/actuator/info` 版本追溯与 M14 fresh smoke 已在本地镜像冒烟通过**（详见 [deployment.md](deployment.md)）。**GA 收尾已完成**：真实 Spark 2.4.8/3.4.4、Hive 4.0.1、Impala 4.5.3、真实 MySQL 8.4.13、SCA 复扫与许可一致、安全/调度/策略/前端 L4、浏览器 E2E 12/12 与最终 GA 镜像 prod 冒烟均通过。发布由 tag `v1.0.0` 触发 release workflow 构建并推送 GHCR；公开仓库 Release #2 成功（镜像与 digest 见发布说明），私有归档阶段 Release #1 为历史记录。已知限制见下节与 [v1.0.0 发布说明](../releases/v1.0.0.md)。

## 隔离原则

所有 commonbase 环境使用独立的 Docker Compose project、网络、卷、容器名前缀和端口，不共享现有项目的 compose/网络/数据库。

| 环境 | Compose project | 网络 | 数据卷前缀 | PostgreSQL 端口 | 后端端口 | 前端端口 | 状态 |
|---|---|---|---|---|---|---|---|
| dev | `commonbase-dev` | `commonbase-dev-net` | `commonbase-dev-*` | `55432` | `18080` | `15173` | 现在搭 |
| test | `commonbase-test` | `commonbase-test-net` | `commonbase-test-*` | `55433` | `28080` | `25173` | 第一个可运行版本出现后搭 |
| prod | `commonbase-prod` | `commonbase-prod-net` | `commonbase-prod-*` | 不对宿主机暴露 | 仅经反向代理 | 仅经反向代理 | 生产镜像/compose 已提供并通过本地镜像冒烟与最终 GA 镜像 prod 冒烟（见 [deployment.md](deployment.md)）；GHCR 由 tag `v1.0.0` 的 release workflow 发布（公开仓库 Release #2 成功，镜像与 digest 见发布说明；私有归档阶段 Release #1 为历史记录） |

> **v1 部署口径**：v1 仅支持单组织、单实例、单节点部署；**不要启动多个后端实例指向同一个数据库**，也不要按多节点/集群方式部署。Quartz cluster、engine-worker、多节点验证属 Phase 9，**尚未开工**，不在 v1。

## 第一波、Boot 4.1.4、第二波与 H2 验证证据（2026-12-31，历史）

- **后端**：最终 `mvn clean verify`（专用库 `commonbase_v1_sec`）BUILD SUCCESS（含打包/repackage）：**557 tests，0 failures/errors/skipped**；日志 `commonbase-v1-sec-verify2.log`。
- **前端**：`npm test` **66/66** 通过、`npm run build` 通过（Lead 独立重跑）；测试基于 Node 环境 + 浏览器行为替身，未包含真实浏览器 E2E。
- **V9→V10 存量库升级演练（通过）**：dev 库 `commonbase`（V1–V9）**仅复制**到专用库 `commonbase_v1_upgrade`（源库未改动、仍为 V9），用第一波 jar（Boot 3.5.16）以显式 dev profile 启动；Flyway 应用 V10 成功（`flyway_schema_history` 到 1..10），`/actuator/health` 200，`admin` 登录与 `/auth/me` 成功（admin + ADMIN）。
- **Boot 4.1.4 升级（2026-12-31，已合入 `c2de13b`）**：`commonbase_v1_boot4` 上 `mvn clean verify` BUILD SUCCESS：**558 tests，0 failures/errors/skipped**（103 个测试类；日志 `commonbase-v1-boot4-verify.log`）；fat jar 实测 Boot 4.1.4/Framework 7.0.12/Security 7.1.4/Tomcat 11.0.30/Jackson 3.1.9/Hibernate 7.4.18/Flyway 12.4.0/Quartz 2.5.2。OSV 抽检 26 关键包 none + Spring 公告修复线核对；GA 收尾已补 Logback 1.6.8/Jackson 3.1.10、web 基础镜像升级并复扫 0/0/0/0，最终候选制品复扫与许可一致性通过。V1–V9→V10 用 Boot4/Flyway 12 在 `commonbase_v1_boot4_v9` 升级冒烟通过（dev 源库未触碰；Flyway 12.4.0 validate 10 migrations、应用 V10 成功；health 200；admin 登录/me 成功）；`/actuator/health` 响应新增 `groups` 字段；当时 `/actuator/info` 仍为 `{}`，H2 已补版本追溯（见下）。
- **第二波（2026-12-31，已验证）**：全新库 `commonbase_v1_wave2_final` 上 `mvn -B -ntp clean verify` BUILD SUCCESS：**684 tests，0 failures/errors/skipped**（耗时 14:24；jar 66,236,019 bytes；日志 `commonbase-v1-wave2-verify2.log`）；V1–V15 空库迁移全部成功；前端 `npm test` 9 文件/145 tests、`npm run type-check`、`npm run build` 通过（Lead 独立重跑）。第二波提交：`72d2d0e`（M4+V11）、`b130d1e`（M7/M8+V12）、`22e89f8`（H1）、`cace2f0`（H9/M3/M1/M2+V13）、`8a1944f`（M14+V14+CI）、`4ca5661`（M9/M10/M6b+V15）、`e5e9191`（M15）、`8affdf4`（M5/M6a）；均未 push。
- **H2 生产镜像、版本追溯与 M14 fresh smoke（2026-12-31，本地镜像冒烟 PASS）**：本地镜像 `commonbase-backend:local`（固定 digest `eclipse-temurin:21-jre-jammy`、UID/GID 10001、`read_only`、prod profile、已构建 jar）与 `commonbase-web:local`（固定 digest `nginxinc/nginx-unprivileged:1.27-alpine`、UID/GID 101、`read_only`）；配套 `Dockerfile`、`docker/web.Dockerfile`、`docker/nginx.conf`、`.dockerignore`、`compose.prod.yml`、`.github/workflows/release.yml`。冒烟使用一次性库 `commonbase_v1_h2_smoke`（非 dev；prod profile + 非默认密钥）：Flyway V1–V15 成功；backend/web/postgres healthy；经 nginx `/actuator/health` 200 UP（`groups`）、SPA root/login fallback/assets 200、安全响应头（CSP / X-Content-Type-Options / X-Frame-Options / Referrer-Policy / Permissions-Policy）、`/api/v1/auth/login` 200、`/me` 200 ADMIN（111 permissions）；`/actuator/info` 200 且含 `build.version=0.1.0-SNAPSHOT`、`build.time`、`git.commit.id=8affdf4eb319b5036856fb4c7be68124b15f19e3`（完整 40 位）、`git.branch`、`app.imageDigest=sha256:a6a247…`（由部署 env `COMMONBASE_BACKEND_IMAGE_DIGEST` 注入，非镜像自证）；无凭据/公开 dev 凭据下 prod 镜像均 fail-closed exit 1。日志 `commonbase-v1-h2-smoke.log`；本地镜像构建于 task-78 工作树，**发布镜像须从干净 tag 重新构建**。部署命令与语义见 [deployment.md](deployment.md)；Hive/Spark/Impala 外部驱动交付见 [external-jdbc-drivers.md](external-jdbc-drivers.md)。
- **第一波提交**：`7e13742`（安全 B1/B2）、`61526ee`（引擎 H7/M11）、`d3bb869`（治理 H4/H5）、`f01f4ea`（调度 H6）、`4b5e049`（前端 H8）、`f9a0541`（文档）；均未 push。
- **GA 收尾补齐（2027-01-01）**：真实 Spark/Hive/Impala、真实 MySQL、SCA 修复、浏览器 E2E、最终 clean verify 与最终 GA 镜像 prod 冒烟均已完成，v1.0.0 GA 达成；GHCR 发布由 tag `v1.0.0` 的 release workflow 执行，公开仓库 Release #2 成功（镜像与 digest 见发布说明）；私有归档阶段 Release #1 为历史记录。本地 M14 fresh smoke 已 PASS，CI fresh smoke 已配置。见「GA 收尾验证与已知限制」。

## GA 收尾验证与已知限制（2027-01-01，v1.0.0 GA 已达成）

> **v1.0.0 GA 已达成（2027-01-01）**：最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（全新库 `commonbase_v1_ga_final`，9 模块 SUCCESS；6 skipped 为显式 opt-in 真实验收，单独运行全 PASS）；前端 175 tests、type-check、build；真实 Spark 2.4.8/3.4.4、Hive 4.0.1、Impala 4.5.3 与 MySQL 8.4.13 验收 PASS；SCA 复扫与许可一致；浏览器 E2E **12/12**；最终 GA 镜像 prod 冒烟 **PASS**。发布由 tag `v1.0.0` 触发 release workflow 并推送 GHCR，公开仓库 Release #2 成功（镜像与 digest 见发布说明）；私有归档阶段 Release #1 为历史记录。正式发布说明见 [v1.0.0.md](../releases/v1.0.0.md)。

- **真实大数据与 M15**：Spark 2.4.8（自建 Java 8 镜像；Hive JDBC 1.2.1 + Hadoop 2.7.3）、Spark 3.4.4（Hive JDBC 2.3.9；3.1.3 交叉）、Hive 4.0.1（JDBC 4.0.1）、Impala 4.5.3（Cloudera JDBC 2.6.33.1062）均完成 CREATE（带注释）/INSERT/SELECT/SHOW/guard/元数据/DROP；真实驱动由生产 loader 加载。Spark2 metadata 回退 `SHOW TABLES IN` + `DESCRIBE [TABLE|FORMATTED]`，`nullable=null`、不报分区列、索引为空；定向 `SparkMetadataFallbackTest` 4/4 + `RealBigDataEnvironmentTest` 1/1（5 tests 0/0/0，environments executed=4；全量 verify 中该 1 个测试因 opt-in 计为 skipped，单独运行 1/1 PASS）。限制：Spark 3.5/4、Kerberos/SSL、非 default schema 未测；Spark2 需 Hive JDBC 1.2.1；Impala 驱动需自备并确认许可；Spark3 服务端接受 nested/raw 而 H7 guard 保守拒绝。日志 `commonbase-v1-real-spark-hive.log`。
- **真实 MySQL**：MySQL 8.4.13 `lctn=0/1` 双容器；`RealMySqlGovernanceIntegrationTest` 5/5（同轮 8/8）PASS（全量 verify 中该 5 个测试因 opt-in 计为 skipped，单独真实 MySQL 运行 5/5 PASS）；覆盖 PG↔MySQL/MySQL→MySQL 采集类型、大小写、非 InnoDB 拒绝、宽表物化/切换/归属/409；新增 `scripts/real-mysql-governance-acceptance.sh`。限制：DATETIME 小数秒丢失（映射 DATETIME(0)）、非 InnoDB 仅测 MyISAM、`lctn=2`/MySQL 9.x 未测、部分类型未逐一往返、部分服务仍用全局 `DriverManager.setLoginTimeout`。日志 `commonbase-v1-real-mysql.log`。
- **SCA/供应链/许可**：基线报告识别 web 基础镜像 EOL（3 Critical/75 High）、Logback 1.5.38/Jackson-core 3.1.9 两个 Medium、LICENSE/NOTICE 缺口；已升级 web 基础镜像为 nginx-unprivileged 1.31.7-alpine（Alpine 3.24.2 + `apk upgrade`），根 POM 覆盖 Logback 1.6.8/Jackson BOM 3.1.10（Boot 4.1.4 不变；`BootstrapAdminInitializerTest` 3/3 + prod 启动冒烟通过）；`THIRD-PARTY-NOTICES.md` + 生成脚本，LICENSE/notices 入 jar `META-INF/`、backend `/app/licenses/`、web `/licenses/`；Actions 40 位 SHA、npm audit 0。**最终候选复扫**：依赖 **103 jar = 7 自有 + 96 第三方 Maven 组件**（4 个升级，无增删）；OSV 103 包 0 命中 + 厂商/CVE 交叉核对**无未修复 Critical/High/Medium**；web Trivy **0/0/0/0**（Alpine 3.24.2，71 包，非 EOSL）；backend **0/0/87/26**（Ubuntu 22.04，143 包，可接受）；notices 覆盖 96 个第三方组件 + 7 个自有模块 + 50 个 npm 生产包，7 个 copyleft 义务提示；`META-INF/LICENSE`/notices 与仓库、jar、两镜像一致。**边界**：Trivy Java DB 重试超时，仅扫 OS 包，语言层由 OSV+厂商覆盖；OSV Maven 映射缺口；无 SBOM/签名/provenance；Maven wrapper/依赖锁、Node dev 镜像 root/linux-x64（仅开发）、APKINDEX 未固定、法律审查未完成；最终 GA 制品 hash 见 SCA 报告，最终 tag 工件 hash 在重建后记录于 SCA 报告与发布记录。
- **安全/调度/策略/前端 L4**：bootstrap roles 必含 ADMIN；401 `AUTHENTICATION_FAILED`（4 种 reason，独立事务/请求级去重/不记录 token）；M7 cron 120；M8 手动触发原子性 + 周期性 stale-run 对账（stale QUEUED 重投/递进、stale RUNNING→FAILED+ERROR 解除阻塞、在途 token 保护）；M4 策略严格枚举/引用存在性校验（旧行可读可评估、UI 只读无删除、PUT 重写旧非法行 400、DELETE 允许）；`contentDigest` 为 PG 原生全字段 SHA-256（O(N)、64 位截断）；前端 30s/120s 超时、expiresAt 定时清理、键盘菜单、submitForm 锁；175 tests、type-check、build、最终代码 E2E **12/12** 通过；最终 clean verify **770/0/0/6** 通过。

- **审计 DB 最小权限（已实现；新装 + 存量升级冒烟 PASS）**：`compose.prod.yml` 新增一次性 `db-init`/`db-grants`（脚本在 `docker/db/`），迁移 owner（`POSTGRES_USER`/`POSTGRES_PASSWORD`，Flyway 用 `SPRING_FLYWAY_USER/PASSWORD`）与应用运行账号 `commonbase_app`（`COMMONBASE_APP_DB_PASSWORD`）分离；运行账号对 `audit_log` 仅 `SELECT`/`INSERT`，`flyway_schema_history` 无权限，无 DDL。新库 `commonbase_v1_audit_roles_smoke` 与旧 owner 单账号部署升级 `commonbase_v1_audit_roles_upgrade` 均 PASS（日志 `commonbase-v1-audit-roles.log`：UPDATE/DELETE/TRUNCATE 报 `permission denied`，SELECT/INSERT 与业务写入正常；无新迁移/V16）；**最终 GA 镜像 prod-profile 全新库冒烟 PASS**（`audit_log` UPDATE/DELETE/TRUNCATE 拒绝、`flyway_schema_history` 无权限、DDL 被拒、`sys_user` UPDATE 允许，15 个迁移成功）。**边界**：这是应用运行账号最小权限，不是 WORM/数据库层不可篡改；owner/DBA/超级用户仍可改删、TRUNCATE/DROP；运行账号可 INSERT 任意审计行；无触发器/哈希链/独立审计库/SIEM/自动保留；受管 PostgreSQL、生产 DBA 窗口与生产规模备份恢复未验证。存量部署 runbook 见 [deployment.md](deployment.md) 第 4.3 节。
- **L1/L2 边界**：`scheduler.md`/`commonbase-modules.md` 的旧类型名/服务名已修正，docs 未再发现把旧名当作现行类型的描述；低优先残余为 V7 `rule_ids` 注释（实际 BIGINT）、V4 `cron_expression` 缺 NULL=manual-only（V7 改为可空但未补注释）、注释测试仅覆盖 V4/V5。CSV 公式中和已覆盖前导空白/控制字符后的 `=`/`+`/`-`/`@`（`CsvFormatTest` 5/5，包含在最终 clean verify）；非基础 JDBC 类型导出保真度有限（仅 `BigDecimal` plain、`byte[]` Base64，其余 `String.valueOf`）；MASK 不抗 filter/sort 推断（谓词仍对原始列求值，属于已接受设计边界）；审计无自动保留/归档，需 DBA 手工处理，无 WORM/SIEM。详见 [README](../../README.md)、[phase-5.md](../architecture/phase-5.md)、[phase-6.md](../architecture/phase-6.md)、[audit-logging.md](../architecture/audit-logging.md)。
- **升级 runbook（L5）**：最终 clean verify 在全新库验证 V1–V15 迁移通过；存量 V10 → V15 升级冒烟通过（此前候选 jar，Flyway 应用 V11–V15；V11–V15 未变更）；最终 GA 镜像新装 DB 角色冒烟 PASS；DB 角色存量升级 runbook 冒烟（旧 owner → `db-init` → 新 backend，使用同一 `docker/db` 脚本）PASS；**最终 GA 镜像未单独重跑 V10→V15 与存量升级**；**V9 存量先按 V9→V10 路径到 V10 再走 V10→V15；本轮未单独做 V9→V15 一次性冒烟**；旧 `field_bindings` 数组（schema v1）或 V8/V9 已发布产品需重新提交发布（在此之前目录隐藏/交付 409）；V11–V15 按序应用并先备份；DB 角色分离无 schema 迁移（runbook 见 [deployment.md](deployment.md) 第 4.3 节）；Phase 9 testkit 未发布（`FakeSchedulerBackend`/`SchedulerBackendContractTest` 在 `commonbase-app` test 源集）。

## 安全默认值与 profile 门禁（v1 硬化）

- **基础配置不携带公开默认凭据**：`application.yml` 中 JWT secret、bootstrap username/password 默认为空；公开开发默认值只放在 `application-dev.yml`。
- **只有显式 dev/test profile 才允许开发默认值**：仅当激活/默认 profile 名称包含 `dev` 或 `test`，且不包含 `prod` 时，才可使用开发默认 JWT secret / bootstrap 密码。默认 profile（未设置 `SPRING_PROFILES_ACTIVE`）以及 `staging`/`uat`/`sandbox` 等非 dev/test profile 均拒绝公开开发默认值；任一 profile 名称包含 `prod`（如 `prod`、`production`、`cn-prod`）时一律拒绝，即使同时激活了 dev/test。
- **缺失或仍用公开默认值即启动失败**：`SecurityDefaultsGuard` 在启动时检查 JWT secret、bootstrap username、bootstrap password；任一缺失，或 JWT secret / bootstrap 密码在非 dev/test（或任何 prod）环境仍为公开开发默认值，应用拒绝启动并给出明确错误。
- **首次初始化后仍须保持配置**：该门禁每次启动都会执行，与 `sys_user` 是否已有用户无关。bootstrap 凭据只在首次初始化（`sys_user` 为空）时创建管理员；初始化完成后，`COMMONBASE_SECURITY_BOOTSTRAP_USERNAME` / `COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD` 与 `COMMONBASE_SECURITY_JWT_SECRET` 仍必须保持配置，不要在首次运行后删除这些环境变量，否则应用无法启动。
- **生产/默认 profile 必需环境变量**：
  - `COMMONBASE_SECURITY_JWT_SECRET`：至少 32 UTF-8 字节，作为 HS256 原始字节使用；不得使用公开开发默认值。
  - `COMMONBASE_SECURITY_BOOTSTRAP_USERNAME`、`COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD`：首次初始化管理员账号/密码。
  - `POSTGRES_PASSWORD`（迁移 owner）与 `COMMONBASE_APP_DB_PASSWORD`（运行账号 `commonbase_app`）：生产 compose 必须提供且两者不同；owner 仅用于 Flyway（`SPRING_FLYWAY_*`）/`db-init`/`db-grants`/DBA，backend datasource 使用 `commonbase_app`；详见 [deployment.md](deployment.md) 第 3–4 节。
  - 可选：`COMMONBASE_SECURITY_BOOTSTRAP_DISPLAY_NAME`、`COMMONBASE_SECURITY_JWT_TTL`。
  - 数据源密码加密密钥沿用 `COMMONBASE_GOVERNANCE_CRYPTO_KEY`：含 `prod` 的 profile 仍使用开发默认密钥时启动失败；生产/共享环境必须显式配置。
- **第二波安全运行参数（M1/M2）**：`COMMONBASE_SECURITY_CLIENT_IP_TRUSTED_PROXIES` 默认空，即不信任 `X-Forwarded-For`，审计与登录限流使用直连对端地址；配置可信代理 IP/CIDR 后按 XFF 自右向左跳过可信跳，malformed XFF 整链回退直连。登录限流：`COMMONBASE_SECURITY_LOGIN_MAX_FAILURES_PER_USER_IP`（默认 5）、`COMMONBASE_SECURITY_LOGIN_MAX_FAILURES_PER_IP`（默认 50）、`COMMONBASE_SECURITY_LOGIN_WINDOW`（默认 15m）、`COMMONBASE_SECURITY_LOGIN_MAX_ENTRIES`（默认 10000）；对应维度设为 0 可关闭；计数器在内存中，单实例重启清零，不依赖 Redis。密码策略固定：≥12 字符、≤72 UTF-8 字节、不得等于用户名、拒绝小弱口令列表、无复杂度组合规则（创建/重置/bootstrap 同策略）。
- **审计与 DB 运行角色（M2 + GA 收尾）**：403 `ACCESS_DENIED` 在独立事务中审计（审计失败不影响 403 响应）；bootstrap 创建写 `BOOTSTRAP_ADMIN_CREATE`；401 认证失败以独立事务写 `AUTHENTICATION_FAILED`（`missing_token`/`token_invalid`/`token_expired`/`user_unavailable`；请求级去重、不记录 token；高并发可放大 audit_log、`token_expired` 依赖框架文案、`X-Request-Id` 由客户端提供）；`bootstrap.roles` 必须包含 `ADMIN`，否则启动失败。审计边界为应用只追加写入 + DB 运行账号最小权限（`compose.prod.yml` 的 `db-init`/`db-grants` 已落地 `commonbase_app`：`audit_log` 仅 `SELECT`/`INSERT`，无 UPDATE/DELETE/TRUNCATE；owner/DBA/超级用户仍可改删，运行账号可 INSERT 任意审计行；v1 不做触发器/哈希链/WORM；见「GA 收尾」与 [deployment.md](deployment.md) 第 4 节）。
- **生产/共享环境不要设置 `SPRING_PROFILES_ACTIVE=dev`**，也不要把开发默认账号或密钥带入共享环境；生产配置与密钥独立注入、不进 Git（沿用本文件约定）。
- **V10 迁移与已有 `ROLE_` 资源码审核**：`V10__security_hardening.sql` 为 `sys_resource.code` 增加 CHECK 约束 `ck_sys_resource_code_reserved_role_prefix`，拒绝以 `ROLE_` 开头（不区分大小写、忽略前导空白）的资源权限编码；服务层创建/改名该类 code 返回 400，认证转换层忽略资源权限中的保留前缀 authority 作为纵深防御。**已有部署在升级前必须审核 `sys_resource`**：如存在匹配 `^[[:space:]]*role_`（不区分大小写）的 code，先重命名/删除再应用 V10，否则迁移会失败；标准种子/测试数据使用冒号分隔编码，不含该前缀。V10 为追加迁移，不修改 V1–V9；空库迁移与已有 V1–V9 库升级演练均已验证（后者为 dev 库副本演练，未触碰源库；Flyway 1..10、健康 200、admin 登录/me 成功）。

约定：

- 不执行 `docker compose down -v` 清理别的环境；每个环境单独 compose 文件；
- test/prod 不复用 dev 的数据库、卷、容器或端口；
- production 建议独立宿主机；至少不能与 dev 共享 Docker daemon 的数据卷；
- 生产数据、密码、内网地址不进 Git，使用部署环境自己的 `.env`/secret。

## dev（本次先搭）

`compose.dev.yml`：

- `commonbase-dev-postgres`：postgres:16，映射 `127.0.0.1:55432`，库/用户/密码用于本地开发；
- `commonbase-dev-maven`：Maven 3.9 + Temurin JDK 21，项目目录挂载到 `/workspace`，Maven 缓存放独立 volume；环境变量显式设置 `SPRING_PROFILES_ACTIVE=dev`（仅本地开发）；
- `commonbase-dev-node`：Node 24 工具容器（由 `docker/dev/node.Dockerfile` 基于已有 Maven/JDK 镜像构建），给 Vue3/pnpm 用，映射 `127.0.0.1:15173:5173`；
- 无 Redis；需要缓存时再按需启动；
- 不接触已有的 spark / stats-postgres 等容器。

> **已有开发容器**：`SPRING_PROFILES_ACTIVE=dev` 是 `compose.dev.yml` 中 `maven` 服务新增的环境变量。此前已启动的 `commonbase-dev-maven` 容器不会自动获得它，需重建 compose 服务后生效（例如 `docker compose -f compose.dev.yml up -d`；必要时加 `--force-recreate maven`），仅重启旧容器不生效。

常用命令：

```bash
docker compose -f compose.dev.yml up -d
docker compose -f compose.dev.yml exec maven mvn -v
docker compose -f compose.dev.yml exec -T maven mvn -B -ntp -DskipTests package
docker compose -f compose.dev.yml exec node sh -lc 'corepack pnpm --version'
docker compose -f compose.dev.yml down
```

后端从 Maven 容器启动（监听 `127.0.0.1:18080`）：

```bash
docker compose -f compose.dev.yml exec -T maven \
  mvn -B -ntp -pl commonbase-app -am spring-boot:run
```

开发环境默认值（仅显式 `dev` profile 生效，来自 `application-dev.yml`，均为公开值，**禁止用于共享/生产环境**；`sys_user` 为空时由 `commonbase.security.bootstrap.*` 创建管理员，之后认证走数据库）：

- 用户名：`admin`
- 密码：`admin-dev-password`
- JWT 使用 `application-dev.yml` 中的公开开发默认密钥（仅 dev/test 允许）；可用 `COMMONBASE_SECURITY_JWT_SECRET`、`COMMONBASE_SECURITY_JWT_TTL` 等环境变量覆盖

生产/默认 profile 必须显式设置 `COMMONBASE_SECURITY_JWT_SECRET` 与 `COMMONBASE_SECURITY_BOOTSTRAP_USERNAME` / `COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD`，否则启动失败；初始化完成后仍须保持这些配置。详见上文「安全默认值与 profile 门禁」。

前端开发服务在 `commonbase-dev-node` 容器内启动，Vite 监听容器内 `5173`，宿主机访问 `http://127.0.0.1:15173`，`/api` 代理到 `http://maven:18080`。

本地跑完整后端测试时使用独立测试库，避免测试数据进入开发库（新建数据库同样需要加注释）：

> **M14 测试库硬门禁**：Spring 测试必须显式提供 `SPRING_DATASOURCE_URL`（或系统属性/命令行），不能回落到 `application.yml` 默认库；库名仅允许 `commonbase_test`、`commonbase_*_test`、`commonbase_v1_*`，**拒绝 dev `commonbase` 及其他库**。CI 使用 `commonbase_test`（backend-test）与独立新库 `commonbase_smoke`（backend-smoke）。纯单测不启动 Spring 上下文，不受影响。

```bash
docker exec commonbase-dev-postgres psql -U commonbase -d commonbase -c "CREATE DATABASE commonbase_test OWNER commonbase"
docker exec commonbase-dev-postgres psql -U commonbase -d commonbase -c "COMMENT ON DATABASE commonbase_test IS 'commonbase 本地测试数据库'"
docker compose -f compose.dev.yml exec -T \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/commonbase_test \
  maven mvn -B -ntp verify
```

## test（第一批可运行代码出现后搭）

- 部署 CI 构建的候选镜像，不直接用开发机当前工作区；
- test 环境若不使用显式 dev/test profile，同样必须显式提供上述安全环境变量，不得复用公开开发默认值；
- 每次发布前在 test 环境跑完整单测 + 集成测试 + 功能测试；
- 测试库可从空库按 Flyway 迁移建立，测试完成销毁或重置；
- 测试结果绑定 commit/tag 和镜像 digest。
- CI 已配置 `backend-test`（显式 `commonbase_test`）、`backend-smoke`（独立新库 `commonbase_smoke` + prod profile，验证 health→login→ADMIN `/me`→`/actuator/info`）与 `frontend`（npm test + build）；**本地 M14 fresh smoke 已通过 H2 生产镜像冒烟（见上）**；CI 配置已静态核对，GitHub Actions 上的实际运行记录以 Actions 为准；镜像与发布流程见 [deployment.md](deployment.md)。
- **CI 供应链（GA 收尾）**：Actions 固定 40 位 SHA（`ci.yml` 10 处、`release.yml` 13 处）；根 POM Apache-2.0 licenses、web package license；`frontend` job 在 `npm ci` 后显式执行 `npm audit --registry=https://registry.npmjs.org --audit-level=high`；web 基础镜像升级后复扫 0/0/0/0，Logback 1.6.8/Jackson 3.1.10，`THIRD-PARTY-NOTICES.md` 已入制品。本地 npm audit 0 漏洞、含 license 改动的 `npm ci` 临时副本通过；GitHub Actions 实际运行（含 audit 网络）以 Actions 记录为准，`release.yml` 未加入 npm audit；Maven wrapper、Node dev 镜像非 root/多架构、依赖锁定、SBOM/签名/provenance 与许可证法律审查不在本版完成范围；供应链边界见发布说明。

## prod（完成完整测试后再搭）

- 只部署通过 test 门禁的同一镜像 digest；
- 生产镜像、单节点 compose、版本追溯与发布流程见 [deployment.md](deployment.md)；Hive/Spark/Impala 外部驱动交付见 [external-jdbc-drivers.md](external-jdbc-drivers.md)（默认构建不打包驱动；真实 Spark2.4.8/3.4.4、Hive4.0.1、Impala4.5.3 已验收；Spark3.5/4、Kerberos/SSL、非 default schema 未测）；
- v1 生产同样只部署单实例；多实例/集群部署不在 v1 支持范围内；
- 必须显式设置 `COMMONBASE_SECURITY_JWT_SECRET`（至少 32 UTF-8 字节）与 `COMMONBASE_SECURITY_BOOTSTRAP_USERNAME` / `COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD`，并显式配置 `COMMONBASE_GOVERNANCE_CRYPTO_KEY`；不得设置 `SPRING_PROFILES_ACTIVE=dev` 或使用公开开发默认值，否则启动失败；bootstrap 凭据与 JWT secret 在首次初始化后仍须保持配置；
- 升级到含 V10 的版本前，按「安全默认值与 profile 门禁」审核已有 `ROLE_` 资源码；
- 升级到含 V11–V15 的版本前，按 [数据库规范](database-standards.md) 的迁移顺序与检查项执行（V11 数据策略菜单、V12 paused/运行快照、V13 version、V14 约束/索引、V15 switch_state）并先备份；V1–V15 空库迁移已在第二波与最终 clean verify 验证，**存量 V10 → V15 升级冒烟已通过**（此前候选 jar，Flyway 应用 V11–V15；日志 `commonbase-v1-v10-v15-upgrade.log`；health 200、admin 登录/`/me`、`/actuator/info` 正常）；最终 GA 镜像新装 DB 角色冒烟 PASS，但**未单独重跑 V10→V15 与存量升级**；V9 存量先走 V9→V10 再到 V10→V15（未单独做 V9→V15 一次性冒烟）；**旧 `field_bindings` 数组（schema v1）或 V8/V9 已发布产品需重新提交审核/发布**（重新发布前目录隐藏/交付 409）；完整生产规模/真实 DBA 变更窗口升级仍需按发布流程演练；
- **DB 角色分离的存量升级（GA 收尾）**：本次无 schema 迁移（无 V16），但旧 owner 单账号部署需按 [deployment.md](deployment.md) 第 4.3 节执行备份 → 更新 compose/env → 停 web/backend → `db-init` → 启新编排 → 验证；最终 GA 镜像新装冒烟与 DB 角色存量升级 runbook 冒烟均 PASS，最终 GA 镜像未单独重跑存量升级；生产 DBA 变更窗口未验证；
- 上述安全门禁与 V10 空库迁移已随第一波最终 clean verify 通过（557 tests，0 failures/errors/skipped）；**V9→V10 存量库升级演练已验证**（第一波 Boot 3.5.16 与 Boot 4.1.4/Flyway 12 两轮均通过；dev 库副本，未触碰源库；健康 200、admin 登录/me 成功）；**Boot 4.1.4 升级已验证**（clean verify 558 tests 全绿）；**第二波硬化已验证**（clean verify 684 tests 全绿，前端 145 tests/build）；**H2 生产镜像、`/actuator/info` 版本追溯与 M14 fresh smoke 已验证**（本地镜像冒烟 PASS；见 [deployment.md](deployment.md)）；**GA 收尾**：最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（6 skipped 为 opt-in 真实验收单跑 PASS）、真实 Spark2/3、Hive4、Impala、MySQL8.4.13、SCA 复扫与许可、安全/调度/策略/前端更新、最终代码 E2E 12/12、最终 GA 镜像 prod 冒烟、DB 角色新装/存量 runbook 冒烟均通过；**v1.0.0 GA 已达成**，发布由 tag `v1.0.0` 的 release workflow 执行；
- GitHub tag/commit 与镜像构建元数据和 `/actuator/info` 返回值一致（本地镜像冒烟已验证 `build.version`/`build.time`/`git.commit.id`/`git.branch`/`app.imageDigest`；GHCR 发布由 tag `v1.0.0` 的 release workflow 执行，公开仓库 Release #2 成功（GHCR digest 见发布说明），私有归档阶段 Release #1 为历史记录）；
- 生产配置与密钥独立注入，不进 Git；
- 独立端口/网络/卷、备份与监控；建议独立宿主机。

## 发布与代码一致性

建议固定流程：

1. GitHub 打 tag（如 `v1.0.0`），tag 指向的 commit 是唯一源；
2. CI 从该 tag 干净构建并推送镜像，镜像写 `org.opencontainers.image.revision` 等标签（`.github/workflows/release.yml` 已配置，实际运行记录以该 tag 的 workflow 为准；本地镜像不替代 tag 发布链路）；
3. test 环境部署该镜像，完成全量测试；
4. 同一镜像 digest 晋升到 prod，不在 prod 重新构建；
5. 线上提供版本接口，能查到 version / git commit / image digest，和 GitHub tag 对齐（H2 已提供 `/actuator/info` 并在本地冒烟验证；正式发布后须与 tag/digest 对齐）。
