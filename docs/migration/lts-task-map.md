# 旧 LTS 任务到新调度的映射

> 范围说明：本仓库没有 LTS 实现或依赖；旧 LTS 执行器位于历史代码工作区（未纳入当前仓库）。本文件是 Phase 7 的迁移清单，不代表旧系统代码已在本文档所在仓库中被删除。

## 映射原则

- 新任务统一使用 `commonbase-scheduler`（Quartz + PostgreSQL JobStore）的 `TaskHandler`。
- 业务模块只依赖 `commonbase-scheduler-api`，不 import Quartz/LTS 类型。
- 有业务数据价值的任务迁移到治理 Handler；没有 v1 需求的任务进入废弃清单。
- 旧任务参数只在迁移时读取；新任务参数使用治理定义 UUID，不使用旧系统表主键。
- 迁移期间先双跑/抽样比对，确认新任务结果后再关闭旧调度；不能双写同一目标表。

## 职责映射

| 旧任务类别 | 旧职责摘要 | 新 Handler | 新参数 | 迁移方式 | 状态 |
|---|---|---|---|---|---|
| 表采集 | 按表配置从来源批量采集到目标表 | `governance.collection-run` | `{"collectionId":"<uuid>"}` | 建 `gov_collection`，全量覆盖/追加；自动建表带注释 | 迁移 |
| 数据采集 | 数据对象/结果写入目标，含字段处理 | `governance.collection-run` | `{"collectionId":"<uuid>"}` | v1 目标表可查询后按列复制；复杂字段处理拆为宽表/后续阶段 | 迁移 |
| 通用采集 | 通用来源到目标复制 | `governance.collection-run` | `{"collectionId":"<uuid>"}` | 来源为目标支持的数据源时迁移；不支持的来源列入后续批次 | 迁移/评估 |
| 模型采集 | 模型/数据模型生成或刷新 | `governance.wide-table-build` | `{"assetId":"<uuid>"}` | 宽表全量物化；模型关系改为治理定义/宽表 | 迁移 |
| 数据模型 | 模型表数据生成/刷新 | `governance.wide-table-build` | `{"assetId":"<uuid>"}` | 先补宽表定义/目标表/字段，再物化 | 迁移 |
| 模式管理 | 模式/元数据刷新、推送 | `governance.metadata-sync` 或 `governance.wide-table-build` | `{"sourceId":<id>,"schemas":[...]}` 或 `{"assetId":"<uuid>"}` | 元数据刷新用已有 Handler；模型表推送归宽表物化 | 迁移/拆分 |
| 模型表推送 | 将模型数据推送到模型物理表 | `governance.wide-table-build` | `{"assetId":"<uuid>"}` | 目标表归属、临时表构建+切换；失败保留旧表 | 迁移 |
| 主数据更新 | 更新主数据/维表数据 | `governance.collection-run`（有来源表时） | `{"collectionId":"<uuid>"}` | 先建来源→主数据表的采集定义；纯治理库内部刷新需单独评估 | 迁移/评估 |
| 枚举更新 | 更新枚举/字典数据 | `governance.collection-run`（有来源表时）或废弃 | `{"collectionId":"<uuid>"}` | 有外部来源则采集；仅旧系统内部枚举则废弃 | 迁移/废弃 |
| 日志文件读取 | 读取任务/应用日志文件 | 无 v1 等价能力 | — | v1 不提供文件日志链路；保留应用 SLF4J/审计日志 | 废弃 |
| 依赖任务/任务链 | 任务间依赖/前置判断 | 无 v1 DAG 等价能力 | — | v1 只做任务级调度；依赖逻辑拆成独立任务或合并到 Handler | 废弃/重设计 |

## 迁移前盘点

对每个旧任务记录：

- 旧任务 ID、名称、cron、参数、目标表/目标系统
- 是否仍被业务使用、业务方、最后运行时间
- 数据量、失败率、重试/幂等要求
- 对应新 Handler 与新参数
- 迁移验收方式：行数、抽样、校验和、失败演练
- 下线窗口与回滚办法

## 验收清单

- [ ] 每个仍保留的旧任务在新调度中有且只有一个对应任务定义
- [ ] 每个废弃任务有业务确认和记录
- [ ] 新任务使用 manual-only 或 cron 正常触发
- [ ] 采集/宽表/质量 Handler 运行记录与审计可查
- [ ] 新仓库无 LTS 依赖、类、配置、脚本
- [ ] 旧 LTS 调度入口停止后，新调度无缺任务
