# Phase 3：调度模块

> **v1 收尾/GA 验证状态（2027-01-01，v1.0.0 GA 已达成）**：Quartz 启动延后到 startup recovery 完成为当前实现语义；第一波、Boot 4.1.4 升级后与 **第二波 clean verify（557 / 558 / 684 tests，均 0 failures/errors/skipped）** 均通过；最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（6 skipped 为 opt-in 真实验收，单独运行全 PASS）。第二波补充 M7/M8（V12：DB `paused` 期望态 + 运行定义快照）、H1 运行时单节点 guard（拒绝 `isClustered=true`）与启动/取消竞态修复；Boot 4.1.4 后已恢复 deferred `SchedulerFactoryBean` 的 autoStartup，显式 `spring.quartz.auto-startup=false` 语义不变。**GA 收尾调度**：20 个测试类 **100 tests / 0 failures / 0 errors / 0 skipped** PASS（`commonbase-v1-scheduler-task81-evidence.txt`），新增 M7 cron 120 上限、M8 手动触发原子性、M8 周期性 stale-run 对账；限制：单节点设计、超龄 RUNNING 不自动重试、升级前 121–128 历史 cron 行不自动清理。浏览器 E2E 12/12（最终 GA jar）；SCA 复扫与许可一致通过；发布由 tag `v1.0.0` 的 release workflow 执行。

## 目标

完成调度基础设施：任务定义、触发、执行、状态、重试、幂等和日志；默认实现使用 Quartz + PostgreSQL JobStore。Phase 3 不接入采集、宽表和真实数据计算任务，这些在 Phase 7 接入；Quartz cluster 在 Phase 9（**尚未开工，v1 不支持**）；SeaTunnel、其他外部调度器的适配器由外部生态/项目方实现，core 在 Phase 9 维护公开契约与 sandbox。

## 模块边界

- `commonbase-scheduler-api`：纯契约，不 import Quartz。包含任务模型、`SchedulerBackend`、`JobRuntime`、`TaskHandler`、`TaskContext`、`SchedulerCapabilities`。
- `commonbase-scheduler`：默认实现，包含 Quartz 适配、本地执行运行时、任务定义/运行/日志持久化、REST API、权限与审计接入。依赖 `commonbase-system`、`commonbase-scheduler-api`、Spring Boot Quartz/JPA/Web/Validation。
- `commonbase-app`：聚合模块，提供应用启动、Flyway 迁移和现有安全/审计基础设施。
- 业务模块只能依赖 `commonbase-scheduler-api`，不得依赖 Quartz 或 `commonbase-scheduler` 内部类。

## 预置数据库迁移

`commonbase-app/src/main/resources/db/migration/V4__scheduler.sql` 已由 root 预先写好：

- Quartz 2.5.2 官方 PostgreSQL JobStore 的 `QRTZ_*` 表（去除 DROP，改由 Flyway 管理）；
- 业务表：`sched_task_definition`、`sched_task_run`、`sched_task_run_log`；
- 预置调度菜单/权限资源（id 27–35）。
- **所有 QRTZ 表、业务表和每一列都必须有注释**（见 `docs/development/database-standards.md`）；不要改迁移文件，字段不够先联系 root。

## API 模块契约

在 `io.github.datagenplorix.commonbase.scheduler.api` 中定义（包名可按实际实现调整，但对外能力必须覆盖）：

- `TaskDefinition`：code、name、handlerType、cronExpression、timezone、params、enabled、timeoutSeconds、retryMaxAttempts、retryBackoffSeconds、concurrencyPolicy、misfirePolicy。
- `TaskRun`：runId、taskCode、triggerType、status、attempt、idempotencyKey、scheduledFireTime、startedAt、finishedAt、errorMessage。
- 枚举：`TaskStatus`（QUEUED/RUNNING/SUCCEEDED/FAILED/CANCELED）、`TriggerType`（CRON/MANUAL）、`ConcurrencyPolicy`（DISALLOW/ALLOW）、`MisfirePolicy`（DO_NOTHING/FIRE_ONCE_NOW）。
- `SchedulerBackend`：至少提供调度、更新、取消、暂停、恢复、立即触发、任务状态/下一次触发时间查询、能力声明；不得暴露 Quartz 类型。
- `JobRuntime`：执行某个任务的单次运行；默认 `LocalJobRuntime` 在进程内调用 `TaskHandler`。
- `TaskHandler`：`type()`、`description()`、`execute(TaskContext)`。
- `TaskContext`：runId、taskCode、attempt、idempotencyKey、params、日志接口；建议提供取消/超时状态查询。
- `TaskLogger`：debug/info/warn/error，默认写入 `sched_task_run_log`。
- `SchedulerCapabilities`：声明是否支持 cron、暂停/恢复、立即触发、重试、集群等。

## 调度语义

- **Cron**：API 和数据库使用 Quartz 兼容的 6/7 字段 cron（秒 分 时 日 月 周 [年]，例如 `0/30 * * * * ?`）；使用 `CronExpression` 严格校验；**GA 收尾统一上限为 120 字符**（匹配 `QRTZ_CRON_TRIGGERS.CRON_EXPRESSION VARCHAR(120)`），121–128 字符合法 cron 在创建/更新时返回 400 且不改变既有定义/触发器。默认时区 `Asia/Shanghai`；时区使用 IANA ID。
- **启用/暂停（M7，V12）**：`enabled=false` 时不注册调度；`enabled=true` 时注册 cron 调度。`sched_task_definition.paused` 是**期望暂停状态**（V12 从既有 `QRTZ_TRIGGERS` 的 PAUSED/PAUSED_BLOCKED 回填）；调度器/对账按该状态对齐 Quartz（或 Fake backend），触发器丢失或状态漂移时自动补齐且不会被静默恢复。暂停只抑制 **cron 触发**：不删除任务定义，不取消手动触发、已排队运行或在途重试；普通编辑（cron/params/handler/retry）保留暂停，禁用或切换为 manual-only 清除暂停。暂停/恢复通过一次 `schedule` 调用应用态，补建/对齐失败返回 409 且不持久化暂停状态；成功时与审计在同一事务提交。
- **手动触发**：立即创建一个 `MANUAL` 运行；允许在暂停状态触发；禁用任务返回 409；`DISALLOW` 策略且存在 QUEUED/RUNNING 运行时返回 409。**GA 收尾（M8 原子性）**：手动触发在协调器锁内以单事务处理定义读取/运行创建/定义更新/审计；冲突（`DISALLOW`）不修改任务定义、不写 update/trigger 审计；成功后新运行快照与日志反映最新参数/超时。
- **并发**：默认 `DISALLOW`（同一任务不并发），任务可配置 `ALLOW`。
- **重试**：每次运行有 attempt，初始 1；失败后按任务配置的重试次数/间隔继续，重试沿用同一 runId 和 idempotencyKey；达到最大次数后状态 FAILED；重试时状态先回 QUEUED（此期间 `finishedAt` 为空，`startedAt` 保留上次尝试信息）。任务被删除或禁用后不继续重试。
- **幂等**：
  - 每个运行必须有全局唯一 `idempotencyKey`；
  - 定时触发键：`cron:<taskCode>:<scheduledFireTime epochMillis>`；
  - 手动触发可由调用方提供，否则生成 UUID；
  - 手动触发遇到重复幂等键返回 409；重复定时触发跳过重复执行；
  - Handler 通过 `TaskContext.idempotencyKey()` 使用该键。
- **超时**：`timeoutSeconds` 为空不限制；超时后该次尝试失败并可按策略重试；超时实现需中断执行线程并记录错误摘要。中断后先等待可配置的优雅期（`commonbase.scheduler.timeout-grace-millis`，默认 2000ms）：若 Handler 在优雅期内结束，按普通超时处理并允许重试；若仍存活，则记录“Handler 未响应中断”，该运行直接 FAILED 且**不重试**（避免与仍在执行的同一 run 的上一次尝试重叠）。
- **Misfire**：默认 `DO_NOTHING`；可选 `FIRE_ONCE_NOW`。
- **删除**：删除事务先对任务行加排他锁（与手动/定时触发的加锁顺序一致），再检查 QUEUED/RUNNING 运行，存在则返回 409，避免“检查后又被触发插入运行”的竞态；提交后取消 Quartz 调度；删除后运行历史保留（`task_id` 置空，`task_code` 保留）。
- **运行快照与取消竞态（M8，V12）**：创建运行（手动/定时）时把 `handlerType`、`params`、`timeoutSeconds`、`retryMaxAttempts`、`retryBackoffSeconds` 冻结到 `sched_task_run.definition_snapshot`；重试与启动恢复重新投递按快照执行，后续修改任务定义不影响已创建运行；V12 前旧行 NULL 回退当前任务定义；非 NULL 但损坏的快照 fail-closed（运行 FAILED、不重试）。重试策略/退避同样取自快照；暂停状态不参与在途运行的重试决策（pause 只抑制 cron）。禁用/删除与 `beginAttempt`/`finishFailure`/重试决策按同一任务行锁串行化：禁用后待执行重试不再调度，队列中尚未进入执行的重试按数据库状态取消（含未注册在内存的 pending retry）；被删除后重建的同名任务不会接管旧运行（旧运行取消/失败而不执行到新任务上）。
- **运行时单节点 guard（H1）**：`QuartzSingleNodeGuard` 在启动前（Quartz/恢复启动之前）检查 effective `spring.quartz.properties`；若 `org.quartz.jobStore.isClustered` 解析为 true（键名大小写不敏感、值按布尔解析）则 fail-fast 并提示 Phase 9 才支持集群。`instanceId=AUTO`、显式 `isClustered=false`、固定实例 ID、内存 JobStore、`spring.quartz.auto-startup=false` 均允许；未启用 Quartz 自动配置的上下文（如 Fake backend）不检查。该 guard **不能证明只有一个进程访问数据库**，多实例/多进程部署仍由部署约束禁止，单实例约束不变。
- **周期性 stale 运行对账（GA 收尾，M8）**：`SchedulerRunReconciliationService` 周期处理无活跃 worker 的遗留运行：stale QUEUED 重投/重试递进；stale RUNNING 标记 FAILED（`TaskRunStore.STALE_RUNNING_MESSAGE`）+ ERROR 运行日志并解除 `DISALLOW` 阻塞；fresh QUEUED/RUNNING 与在途 dispatch token 受保护，合法待重试保持 QUEUED 直至重试/耗尽。**限制**：单节点设计，无法阻止多进程同时访问数据库；超龄 RUNNING 不自动重试（只标 FAILED 释放阻塞）；升级前 121–128 历史 cron 行不自动清理。
- **日志**：默认运行时通过 `TaskContext` 写 `sched_task_run_log`；不接 MQ、不做全局自研 Logger；应用运行日志仍用 SLF4J/Logback。
- **启动恢复**：
  - **Quartz 启动时序（v1 硬化 H6）**：`SchedulerFactoryBean` 是 `SmartLifecycle`，默认会在 context refresh 阶段（`ApplicationRunner` 之前）启动并可能抢到重启窗口内到期的 trigger；此时遗留 `RUNNING` 行尚未对账，`DISALLOW` 任务会跳过该次触发，一次性的 `FIRE_ONCE_NOW` trigger 可能永久丢失。v1 在默认 Quartz backend（`commonbase.scheduler.backend=quartz`，缺省）下通过 `SchedulerFactoryBeanCustomizer` 延后自动启动（`QuartzStartupConfiguration` + `QuartzStartupDeferral`），恢复 runner 按以下顺序执行，全部完成后才显式 `start()` Quartz：
    1. `SchedulerReconciliationService.reconcile()`：按启用任务重建/校准持久化调度（Quartz 处于 standby，只写 trigger，不获取/不触发）；单个任务失败只记录日志并继续其余任务，不阻塞启动；
    2. 对 `sched_task_run` 中本进程启动前遗留的 `RUNNING` 标记 `FAILED` 并写入原因“interrupted by application restart”（含 ERROR 运行日志）；
    3. `QUEUED` 在任务存在且启用时重新投递（重试待执行的运行按重试处理并递增 attempt），否则 `CANCELED` 并写入原因，避免 DISALLOW 被永久挡住或删除一直 409；
    4. 恢复工作完成后显式启动 Quartz，使首次 trigger 获取看到恢复后的状态；随后恢复被 defer 的 `SchedulerFactoryBean` 的 `autoStartup=true`（Boot 4.1.4 后适配 Spring Framework 7 / Spring Test 7 的上下文 stop/restart：后续上下文 restart 可再次自动启动 Quartz，不再依赖本次 `ApplicationRunner` 重跑）。
  - **异常语义**：恢复步骤抛出异常时记录错误日志，但仍在 `finally` 中启动 Quartz（避免瞬时恢复错误让调度器永久停摆）；Quartz 自身启动失败才使应用启动 fail-fast。是否已运行以 `isInStandbyMode()` 判断（`StdScheduler.isStarted()` 在 standby 时仍为 true）。
  - **Boot 4.1.4 上下文 restart 适配**：`QuartzStartupDeferral` 记录被 defer 的 `SchedulerFactoryBean`；`SchedulerStartupRecovery` 在首次 recovery 启动 Quartz 后调用 `enableAutoStartupAfterRecovery()` 恢复 autoStartup。新增单测 `recoveryRestoresAutoStartupForLaterContextRestarts`；此前 3 个 Quartz context restart 用例已随 Boot 4.1.4 全量验证通过。
  - **显式 `spring.quartz.auto-startup=false` 保持原语义**：该配置不被延后逻辑接管，恢复完成后不会自动启动 Quartz，也不会被上下文 restart 的 autoStartup 恢复改写；无 Quartz scheduler（如 fake backend 测试）同样不触发自动启动。
  - 上电对账只处理本进程启动前创建的行；Quartz 在恢复完成后才启动，之后新产生或新触发的运行不受影响。
- **调度一致性**：任务定义事务只写数据库与审计，**事务提交后**才调用调度器；提交后调度失败会重试 3 次并记录 error 日志，但不会把已提交事务变成 500（返回已提交结果）。后台周期性 reconcile（`commonbase.scheduler.reconcile-interval-ms`，默认 30000ms）按当前已提交定义补齐启用但未调度的任务、清理禁用/删除任务的孤儿触发器。所有调度变更（创建/更新/删除/暂停/恢复与 reconcile）通过同一进程内调度锁串行化，并在锁内重新读取当前定义，避免并发 reconcile 覆盖较新的更新。
- **集群**：Quartz 默认单节点、`isClustered=false`，不启用集群（集群在 Phase 9，尚未开工）；H1 运行时 guard 拒绝 `isClustered=true`，但不能阻止多进程同时运行。**v1 仅此单节点形态，不要启动多实例。**

## 默认实现

`commonbase-scheduler`：

- Quartz 配置（`application.yml`）：
  - `spring.quartz.job-store-type=jdbc`
  - `spring.quartz.jdbc.initialize-schema=never`（表由 Flyway 管理）
  - `spring.quartz.properties.org.quartz.jobStore.driverDelegateClass=org.quartz.impl.jdbcjobstore.PostgreSQLDelegate`
  - `tablePrefix=QRTZ_`、`isClustered=false`、`instanceId=AUTO`
  - 调度器名称 `commonbase-scheduler`
- Quartz Job 包装：加载任务定义、创建运行记录、调用 `JobRuntime`、更新状态/重试；
- 本地运行时：执行 `TaskHandler`，实现超时、日志、异常摘要；
- 内置演示 Handler（用于 Phase 3 验证，Phase 7 再接真实任务）：
  - `demo.echo`：记录并返回参数，执行成功；
  - `demo.fail`：抛出异常，用于重试/失败验证；
- Handler 通过 Spring Bean 自动注册；任务创建/更新时校验 handlerType 必须已注册。

## REST API

基础路径 `/api/v1/scheduler`。分页响应 `{items,total,page,size}`；错误体沿用 `{error,message}`；创建 201、删除 204、冲突 409、校验 400、无权限 403。

### 权限码

- `scheduler:task:read`
- `scheduler:task:create`
- `scheduler:task:update`
- `scheduler:task:delete`
- `scheduler:task:pause`
- `scheduler:task:resume`
- `scheduler:task:trigger`

### 任务定义

`TaskDefinitionView`：

```json
{
  "id": 1,
  "code": "demo.echo",
  "name": "回显示例任务",
  "handlerType": "demo.echo",
  "cronExpression": "0/30 * * * * ?",
  "timezone": "Asia/Shanghai",
  "params": { "message": "hello" },
  "enabled": true,
  "paused": false,
  "nextFireTime": "2026-12-30T12:00:00Z",
  "timeoutSeconds": 60,
  "retryMaxAttempts": 1,
  "retryBackoffSeconds": 60,
  "concurrencyPolicy": "DISALLOW",
  "misfirePolicy": "DO_NOTHING",
  "createdAt": "2026-12-30T10:00:00Z",
  "updatedAt": "2026-12-30T10:00:00Z"
}
```

- `GET /api/v1/scheduler/tasks?page=1&size=20&keyword=` → 分页 `TaskDefinitionView`
- `GET /api/v1/scheduler/tasks/{id}` → `TaskDefinitionView`
- `POST /api/v1/scheduler/tasks` → 201 `TaskDefinitionView`
  - 请求字段：`code`（必填、唯一、创建后不可改）、`name`、`handlerType`、`cronExpression`、`timezone`、`params`、`enabled`、`timeoutSeconds`、`retryMaxAttempts`、`retryBackoffSeconds`、`concurrencyPolicy`、`misfirePolicy`
- `PUT /api/v1/scheduler/tasks/{id}` → `TaskDefinitionView`
  - 请求字段同上但不含 `code`；`code` 不可修改
- `DELETE /api/v1/scheduler/tasks/{id}` → 204
- `POST /api/v1/scheduler/tasks/{id}/pause` → 200 `TaskDefinitionView`（paused=true）
- `POST /api/v1/scheduler/tasks/{id}/resume` → 200 `TaskDefinitionView`（paused=false）
- `POST /api/v1/scheduler/tasks/{id}/trigger` → 201 `TaskRunView`
  - 请求体可选：`{ "idempotencyKey": "..." }`

默认值：`enabled=true`、`timezone=Asia/Shanghai`、`params={}`、`timeoutSeconds=null`、`retryMaxAttempts=1`、`retryBackoffSeconds=60`、`concurrencyPolicy=DISALLOW`、`misfirePolicy=DO_NOTHING`。

### 运行与日志

`TaskRunView`：

```json
{
  "id": 1,
  "runId": "uuid",
  "taskCode": "demo.echo",
  "triggerType": "MANUAL",
  "status": "QUEUED",
  "attempt": 1,
  "idempotencyKey": "uuid-or-key",
  "scheduledFireTime": null,
  "startedAt": null,
  "finishedAt": null,
  "errorMessage": null,
  "createdAt": "2026-12-30T10:00:00Z"
}
```

- `GET /api/v1/scheduler/runs?taskCode=&status=&page=1&size=20` → 分页 `TaskRunView`（createdAt 倒序）
- `GET /api/v1/scheduler/runs/{runId}` → `TaskRunView`
- `GET /api/v1/scheduler/runs/{runId}/logs?page=1&size=50` → 分页 `TaskRunLogView`（按 id 升序）

`TaskRunLogView`：`{ "id", "runId", "attempt", "level", "message", "createdAt" }`

### Handler 列表

- `GET /api/v1/scheduler/handlers`（`scheduler:task:read`）→ `{ "items": [{ "handlerType": "demo.echo", "description": "..." }] }`

## 审计

以下操作通过 `AuditService.record(AuditEvent)` 落库：

- 任务创建：`SCHEDULER_TASK_CREATE`
- 任务更新：`SCHEDULER_TASK_UPDATE`
- 任务删除：`SCHEDULER_TASK_DELETE`
- 暂停：`SCHEDULER_TASK_PAUSE`
- 恢复：`SCHEDULER_TASK_RESUME`
- 手动触发：`SCHEDULER_TASK_TRIGGER`

`resourceType=scheduler_task`，`resourceId` 为任务 id 或 code；detail 不写敏感信息。

## 前端

- 新增路由：
  - `/scheduler` 重定向到 `/scheduler/tasks`
  - `/scheduler/tasks`：调度任务管理
- 页面能力：
  - 任务列表：code、name、handlerType、cron、timezone、enabled、paused、nextFireTime
  - 新建/编辑弹窗：字段同 API；params 用 JSON 文本框；handlerType 从 handlers 接口下拉；cron 给出 Quartz 6/7 字段示例；timeout、retry、policy 控件
  - 操作：编辑、启用/停用、暂停/恢复、立即触发、删除、查看运行历史
  - 运行历史抽屉/面板：按 taskCode 查运行记录；点击运行查看日志
  - 权限基于 `/me` 的 `permissions` 和动态菜单；按钮按权限码显示
- 现有动态菜单会自动加载 `menu:scheduler` 和 `menu:scheduler:tasks`（V4 已种子）。

## 测试与验收

- `commonbase-app` 集成测试（PostgreSQL、真实 Quartz）：
  - 任务 CRUD、handler 校验、cron/时区校验、204/400/404/409；
  - 立即触发产生运行并可查询状态/日志；
  - `demo.echo` 成功、`demo.fail` 失败与重试；
  - 幂等重复键 409；
  - 暂停/恢复/启用/停用/删除行为；
  - 启动运行对账：遗留 RUNNING 标记失败、QUEUED 重新投递/取消、重试待执行行递增 attempt、启动后新运行不受影响；
- v1 硬化 H6 启动时序（已验证：第一波 clean verify 557 tests 与 Boot 4.1.4 升级后 clean verify 558 tests，均 0 failures/errors/skipped）：重新启动时 Quartz 自动启动延后，reconcile → 遗留 RUNNING → QUEUED 重新投递完成后才启动 Quartz；覆盖真实 Quartz 一次性 cron 在恢复后正常触发（不再被遗留 RUNNING 以 DISALLOW 跳过而永久丢失）；显式 `spring.quartz.auto-startup=false` 保持不自动启动；恢复异常仍启动 Quartz、Quartz 启动失败使应用启动失败；Boot 4.1.4 后覆盖 Spring Test 上下文 restart 的 autoStartup 恢复；
- 第二波 M7/M8/H1（已验证：第二波 clean verify 684 tests，0 failures/errors/skipped；V1–V15 空库迁移成功）：V12 的 paused 回填/期望态与对账（`SchedulerPausePersistenceIntegrationTest`）；pause 仅抑制 cron、手动/排队/重试不受影响（`SchedulerRunRecoveryIntegrationTest`）；运行快照冻结执行与重试决策、旧 NULL 回退、损坏快照 fail-closed、删除重建同名任务取消（`SchedulerRunSnapshotIntegrationTest`）；禁用/删除与尝试/重试/取消竞态（`SchedulerRunConcurrencyIntegrationTest`）；Fake/Quartz 契约；H1 guard 单测与真实 Quartz 上下文（`QuartzSingleNodeGuardTest`/`QuartzSingleNodeGuardContextTest`）；`isClustered=true` 启动失败、`instanceId=AUTO`/显式 false/内存 JobStore/`auto-startup=false` 允许；
- GA 收尾 M7/M8（已验证：20 个测试类 **100 tests / 0 failures / 0 errors / 0 skipped**，BUILD SUCCESS，日志 `commonbase-v1-scheduler-task81-targeted2.log`、证据 `commonbase-v1-scheduler-task81-evidence.txt`）：cron 120 边界（`SchedulerCronBoundaryIntegrationTest` 3 tests：120 接受、121/126/128 创建/更新 400 且不改旧定义/触发器）；手动触发原子性（`SchedulerManualTaskIntegrationTest` 7 tests：冲突不改定义/不写审计、成功后单事务更新+快照）；周期性 stale 对账（`SchedulerStaleRunReconciliationIntegrationTest` 6 tests：stale QUEUED 重投/递进、stale RUNNING→FAILED+ERROR 解除 DISALLOW、fresh/in-flight/待重试保护）；
  - 周期对账：启用未调度补齐、禁用孤儿调度清理、单任务失败不阻塞其他任务；
  - 提交后调度失败不返回 500 且可由对账修复（Fake 后端故障注入）；
  - 暂停/恢复对未调度任务的处理（补调度或 409）；
  - 删除与手动触发的并发不变式（不得出现“任务已删除但存在活动运行”）；
  - 超时 Handler 不响应中断时禁止同 run 重试重叠（本地运行时优雅期 + Executor 抑制重试）；
  - 权限 401/403、审计记录；
  - 应用单节点无 Redis 启动。
- Fake `SchedulerBackend` + 契约测试：不依赖 Quartz 验证核心语义；默认 Quartz 实现跑同一套契约测试。
- Quartz 表与业务表/列注释检查。
- 前端 `npm run build` 通过；菜单、任务页面和 API 联通验收；真实浏览器 E2E 12/12（最终 GA jar）。
- CI 现有后端/前端 job 继续通过。

## 不做

- 真实采集/宽表/数据计算任务接入（Phase 7）
- 具体 SeaTunnel `JobRuntime`、其他调度器适配器（由外部生态/项目方实现；core 在 Phase 9 提供契约与 sandbox）
- Quartz cluster 与多节点调度（Phase 9，未开工；v1 不支持）
- 通知、告警、审批、分布式事务
- Redis 任务队列
