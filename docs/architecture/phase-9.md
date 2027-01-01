# Phase 9：外部适配契约与分布式

> **当前状态：未开工。** 本阶段是 v1 之后的规划，**不在 v1 范围**。v1 仅单组织、单实例、单节点部署，**不要启动多实例**；Quartz cluster、engine-worker、多节点验证当前均不可用，也没有可通过配置开启的开关。v1 第二波已加入运行时 `QuartzSingleNodeGuard`（启动时拒绝 `isClustered=true`），但该 guard 不能阻止多个独立进程；多节点/集群仍属本阶段规划。v1 的单节点生产部署、镜像与发布流程见 [deployment.md](../development/deployment.md)；Hive/Spark/Impala 外部 JDBC 驱动加载（M15，非分布式能力）见 [external-jdbc-drivers.md](../development/external-jdbc-drivers.md)，**真实 Spark 2.4.8/3.4.4、Hive 4.0.1、Impala 4.5.3 验收已通过**（Spark 3.5/4、Kerberos/SSL、非 default schema 未测）；Phase 9 的分布式调度/多节点/SeaTunnel/外部流通仍属规划，且 Phase 9 testkit 尚未发布。

## 定位

Phase 9 是 v1 之后的扩展阶段，**尚未开工**。核心团队只维护公开扩展契约、默认实现和分布式能力；具体外部调度器、SeaTunnel、外部流通平台的适配器由外部厂商、社区或项目集成方实现，不进入 `commonbase` core 主仓依赖。HBase/Phoenix/列式数据库不在 v1，后续单独评估，不属于本阶段交付。

## 归属边界

| 能力 | core 负责 | 外部/生态负责 |
|---|---|---|
| 外部调度器（XXL-JOB/PowerJob/DolphinScheduler/Airflow 等） | `SchedulerBackend` SPI、外部触发/幂等/单事实源契约、Fake、契约测试、适配器文档 | 具体调度器适配器模块、外部产品版本兼容、真实环境联调 |
| SeaTunnel | `JobRuntime` SPI、Fake/参考协议、能力声明与执行边界 | 具体 SeaTunnel 版本的适配器、SeaTunnel 集群联调 |
| 场外流通/场内基础设施 | `commonbase-plugin-api` 契约、sandbox 适配层、审计/授权/字段绑定边界 | 场外流通插件、真实场内平台适配器、外部身份和协议 |
| Quartz cluster | Quartz cluster 配置、节点归属、启动恢复、多节点验证 | — |
| engine-worker | 远程执行协议、Worker 注册/路由/流式结果/取消/超时、安全边界 | 部署方提供 Worker 运行环境/容量规划 |
| 适配文档 | SPI 版本、能力矩阵、契约样例、迁移说明 | 各自产品适配说明 |

## 9A 外部调度器适配契约（core）

不实现具体产品适配器；提供并稳定以下能力：

- `SchedulerBackend` / `TaskHandler` / `TaskRun` 的公开 API
- 外部触发进入 commonbase 运行链路的回调契约：鉴权、防重放、幂等键、单事实源
- `externalJobId` / 外部运行标识的映射边界
- 能力声明（cron、pause、cancel、retry、status、logs、ha 等）
- `FakeSchedulerBackend` 契约测试和适配器开发文档
- 明确“外部调度器是唯一 cron 事实源”或“Quartz 是唯一事实源”，禁止双触发

> **当前实现状态（GA 收尾复核，2026-12-31）**：`FakeSchedulerBackend` 与 `SchedulerBackendContractTest` 目前位于 `commonbase-app` 的 test 源集（`scheduler/fake/`、`scheduler/contract/`）；`commonbase-scheduler-api` 未发布 test-jar/testkit，外部适配器作者暂不能把它们作为稳定依赖复用。本阶段开工时需整理并发布独立 testkit；当前仍属规划，v1 不提供。

具体 XXL-JOB、PowerJob、DolphinScheduler、Airflow 适配器由对应生态/集成方按契约实现，独立模块、独立发布。

## 9B SeaTunnel 执行契约（core + 外部）

- core 维护 `JobRuntime` 契约、Fake runtime、能力声明、提交/状态/取消/日志/超时语义
- 具体 SeaTunnel Zeta/版本适配器由 SeaTunnel 生态/项目集成方实现
- 适配器负责外部 Job ID 映射、重试/幂等归属、日志和状态映射
- core 不把 SeaTunnel SDK 类型泄漏给业务模块
- 具体 SeaTunnel 集成不进入默认 CI；外部适配器自行提供 fake/集成测试

## 9C 场外流通插件与场内基础设施边界

- 新增 `commonbase-plugin-api`（或等价公开契约）：
  - `ProductManifest`：产品版本、字段绑定快照、交付方式、有效期
  - `GrantClaim`：授权主体、字段范围、到期/撤销
  - `DeliveryPackage`：交付结果/文件的签名、校验和
  - `CirculationReceipt` / `CirculationAuditEvent`
  - 插件配置、健康检查和生命周期契约
- core 提供 **sandbox 适配层**：
  - 产品发布/授权/交付/撤销/回执事件映射
  - 本地 fake 流通通道
  - 字段绑定快照与数据权限/审计边界
- 真实场外流通插件、真实场内基础设施适配器由外部厂商/项目方实现，必须基于正式接口规范；在没有规范和联调环境前不能宣称已对接
- 不把内部数据源凭据、原始 SQL、内部 JWT 或未授权数据交给插件
- 外部身份/SSO/OAuth/API Key 若需要，单独设计，不混入 core 插件契约

## 9D Quartz cluster 与多节点

v1 现状：`isClustered=false` 为唯一支持形态；H1 `QuartzSingleNodeGuard` 在启动前拒绝 `isClustered=true`（仅防误配，不能证明只有一个进程）；单实例部署约束不变。以下均为 Phase 9 规划。

core 负责：

- Quartz cluster：`isClustered=true`、`instanceId=AUTO`、PostgreSQL JobStore 行锁互斥
- 节点标识、运行归属、心跳/租约，避免启动恢复把其他节点的 RUNNING 运行误判为中断
- 多节点 reconcile 不互相清/重复补触发器
- cron 触发只由一个节点执行；手动触发、并发策略、重试、暂停/恢复一致
- 两节点 + PostgreSQL 验证：不双触发、节点宕机可恢复、无 Redis
- 仅默认 Quartz 实现进入 core；其他调度器仍走外部适配器

## 9E engine-worker

core 负责：

- 新增独立的 engine-worker 服务/模块（具体模块名可定为 `commonbase-engine-worker`）
- 远程执行协议：提交、流式结果、超时、取消、错误映射、资源关闭
- Worker 注册/心跳/路由；Web 节点不依赖 JDBC 驱动、不持有数据源凭据（或凭据隔离由 Worker 承担）
- Worker 鉴权/授权/审计；不能暴露任意 SQL 执行能力
- 保持列级 DENY/MASK、CSV、查询/POLICY 审计语义
- 本地执行仍是默认，远程 Worker 作为 Phase 9 可选部署模式（尚未实现，v1 不可用）
- fake worker/两进程验证；真实多节点验证见 9F

## 9F 多节点验证

- 2 个 Web 节点 + 1–2 个 engine-worker + PostgreSQL 16 + Quartz cluster
- 验证登录、任务定义、cron 单次执行、手动触发、重试、暂停/恢复、节点宕机恢复
- 验证查询由 Web 路由到 Worker，结果流/取消失效正确
- 验证导出/脱敏/审计、权限与数据结构
- 不依赖 Redis；JWT 无状态，不要求粘性会话
- 文档化部署拓扑、故障恢复、容量和端口

## 9G 测试与文档

- 契约测试：Fake scheduler、Fake JobRuntime、sandbox plugin
- 当前 testkit 未发布：Fake/契约测试在 app test 源集，非可复用发布物（见 9A 当前实现状态）；开工时需补齐发布与版本化
- 多节点/Worker 集成测试或明确的手工验证脚本
- SPI 版本与能力矩阵文档
- 安全审查：外部触发鉴权、重放、幂等、插件凭据隔离、审计
- 旧品牌/依赖扫描
- 默认 CI 不依赖外部调度器、SeaTunnel、真实流通平台

## 开工前需要确认

1. 是否有外部调度器实际在用/需要先提供契约样例（不是 core 实现其适配器）
2. SeaTunnel 目标版本/协议和是否存在项目集成方
3. 场内基础设施是否已有正式接口规范和 sandbox 地址
4. 多节点部署目标环境（Docker Compose/Kubernetes）
5. 第三方应用身份/OAuth/SSO 是否需要单独立项

## 明确不做

- 在 core 主仓实现具体 XXL-JOB/PowerJob/DolphinScheduler/Airflow 适配器
- 在 core 主仓实现具体 SeaTunnel 版本适配器
- 在 core 主仓实现真实场外流通插件/场内平台适配器
- 未拿到规范前假装完成外部平台对接
- 重新引入 LTS 或把 LTS 兼容层放进 core
- HBase/Phoenix/列式数据库适配（不在 v1，后续评估）
