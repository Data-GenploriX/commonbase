# 调度 SPI 设计（草稿）

> **v1 状态（重要）**：当前仅交付**单节点单实例**形态——`isClustered=false`，内置实现调用 `SchedulerCapabilities.singleNodeFull()`，其中 `cluster=false`。**不要在当前版本启动多实例，也不要把多个应用实例指向同一个库**。第二波 H1 已加入运行时 `QuartzSingleNodeGuard`：启动时拒绝 `org.quartz.jobStore.isClustered=true`（fail-fast），但**无法阻止多个独立进程**；单实例部署约束不变。Quartz cluster 与多节点调度属 Phase 9，**尚未开工**；本文涉及多节点/HA 的内容均为规划与契约口径，不是当前能力。

## 目标

`commonbase-scheduler` 默认提供一套自己的调度实现，同时保证别人可以快速替换调度器或执行引擎，而不改业务代码。

需要区分的两层：

1. **调度层**：cron、立即触发、暂停/恢复、取消、查询、重试、多节点互斥（**多节点互斥属 Phase 9 规划，v1 不提供**）。
2. **执行层**：真正执行同步/计算作业的运行时。

常见调度器（XXL-JOB、PowerJob、DolphinScheduler、Airflow）主要替换第 1 层；SeaTunnel 主要是数据集成执行引擎，通常替换第 2 层（官方 FAQ 也建议定时任务配合 cron 或 DolphinScheduler/Airflow 等调度工具）。

## 模块拆分

- `commonbase-scheduler-api`：纯接口和领域模型，不依赖 Quartz
  - `SchedulerBackend`：调度器实现 SPI（schedule/reconcile、pause/resume、triggerNow、remove、state/capabilities）
  - `ManualTaskService`：手动任务触发入口
  - `TaskDefinition`、`TaskRun`、`TaskStatus`、`ScheduleState`、`TriggerType`、`ManualTaskRequest` 等领域模型
  - `TaskHandler`：业务模块实现具体任务
  - `JobRuntime`：执行引擎 SPI（submit / status / cancel / logs）
  - `SchedulerCapabilities`：cron、pauseResume、triggerNow、retry、misfire、timeout、idempotency、runLogs、cluster 等能力声明（v1 默认实现 `cluster=false`）
- `commonbase-scheduler`：默认实现，Quartz + PostgreSQL JobStore
- 外部适配器（由外部调度器厂商、社区或集成方实现，核心仓库不内置具体产品适配器）：
  - 其他调度器 → 实现 `SchedulerBackend`
  - SeaTunnel → 实现 `JobRuntime`

核心团队只维护公开 SPI、`FakeSchedulerBackend`/契约测试、适配器开发文档和默认 Quartz 实现；具体适配器使用独立模块、独立发布节奏，不进入 core 主仓依赖。

## 约束

- 业务模块只依赖 `commonbase-scheduler-api`，禁止 import Quartz；
- Quartz Job 只是适配器，业务任务通过 `TaskHandler` 注册；
- 外部实现采用独立适配器模块，不进入核心依赖；
- 统一内部状态模型，保留 `externalJobId`，不把外部 SDK 类型泄漏到业务层；
- 同一个任务只能有一个事实源，避免 commonbase 与外部调度器双触发；
- 重试/幂等归属必须明确，避免调度层和执行层重复重试；
- 能力不齐用 capability / 可选接口，不强行抽象成最低公分母；
- 提供 fake backend、契约测试和适配器能力矩阵。

## 默认实现

- **v1 仅单节点（唯一支持形态）**：Quartz 非集群模式（`isClustered=false`），在 `commonbase-app` 进程内运行；同一任务只应由该进程调度/触发，**不要启动多实例**；
- **暂停语义（M7，V12）**：`sched_task_definition.paused` 是期望暂停状态，调度器/对账按它对齐 Quartz/Fake；pause 仅抑制 cron 触发，不冻结手动触发、已排队运行或在途重试；普通编辑保留暂停，禁用/manual-only 清除暂停；暂停/恢复失败保持 409 且不持久化；
- **运行快照（M8，V12）**：运行创建时冻结 handler/params/timeout/重试策略到 `definition_snapshot`；重试与恢复重新投递按快照执行，旧 NULL 回退当前定义、损坏快照 fail-closed；禁用/删除与重试/取消按任务行锁串行化；
- **H1 运行时 guard**：`QuartzSingleNodeGuard` 拒绝 effective `spring.quartz.properties` 中的 `isClustered=true`；`instanceId=AUTO`、显式 `false`、内存 JobStore、`auto-startup=false` 允许；不能阻止多进程；
- **cron 上限（GA 收尾，M7）**：统一为 120 字符（匹配 `QRTZ_CRON_TRIGGERS.CRON_EXPRESSION VARCHAR(120)`）；121–128 字符合法 cron 在创建/更新时返回 400，不改变既有定义/触发器；升级前历史超长行不自动清理；
- **手动触发原子性与 stale 对账（GA 收尾，M8）**：手动触发在协调器锁内单事务处理定义读取/运行创建/定义更新/审计（`DISALLOW` 冲突不改定义、不写 update/trigger 审计）；`SchedulerRunReconciliationService` 周期性处理无活跃 worker 的遗留运行：stale QUEUED 重投/重试递进，stale RUNNING→FAILED+ERROR 并解除 `DISALLOW`，fresh 行与在途 dispatch token 受保护；限制：单节点设计、不能阻止多进程；超龄 RUNNING 不自动重试；升级前 121–128 历史 cron 行不自动清理；
- 本地任务通过 `TaskHandler` 执行；长任务在进程内线程池运行，**没有独立 worker 进程**；
- 多节点：Quartz cluster（PostgreSQL JobStore 行锁互斥）与多节点验证属 **Phase 9（未开工）**，当前版本不提供集群配置或多节点支持；
- 不做 DAG/工作流引擎；第一版只做任务级调度。

Phase 9 的 Quartz cluster / 多节点规划见 [`phase-9.md`](phase-9.md)，不属 v1。
