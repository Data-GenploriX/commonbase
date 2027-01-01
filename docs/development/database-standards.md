# 数据库建库建表规范

全局强制规则：

- **任何建库、建表、建列都必须写注释**，不管在哪个模块、哪个环境、哪个脚本里；
- PostgreSQL 使用 `COMMENT ON DATABASE`、`COMMENT ON TABLE`、`COMMENT ON COLUMN`；
- Flyway 迁移脚本中，表创建后必须紧跟对应注释，不允许“先建表、以后再补”；
- 数据库级注释用动态 SQL，兼容不同数据库名：

```sql
DO $$
BEGIN
    EXECUTE format(
        'COMMENT ON DATABASE %I IS %L',
        current_database(),
        'commonbase 元数据库'
    );
END
$$;
```

- 表注释说明表的业务用途；列注释说明字段语义、取值范围或关联关系；
- 测试临时库、本地开发库、CI 数据库同样需要注释；
- 评审/验收时检查迁移脚本：每个 `CREATE TABLE` 必须有 `COMMENT ON TABLE`，每个列必须有 `COMMENT ON COLUMN`。
- Flyway 等框架自行创建并维护的内部表（例如 `flyway_schema_history`）由框架管理；项目代码显式创建的任何表/列仍必须写注释。

当前基线：

- `V2__system_rbac_and_audit.sql`：`sys_user`、`sys_role`、`sys_user_role`、`sys_resource`、`sys_role_resource`、`audit_log`
- `V3__data_permission_policy.sql`：`data_permission_policy`
- `V4__scheduler.sql`：Quartz 2.5.2 的 11 张 `QRTZ_*` JobStore 表 + `sched_task_definition`、`sched_task_run`、`sched_task_run_log`
- `V5__governance.sql`：`gov_data_source`、`gov_metadata_sync_run`、`gov_asset`、`gov_column`、`gov_asset_index`、`gov_classification`、`gov_classification_assignment`、`gov_lineage_edge`、`gov_quality_rule`、`gov_quality_result`
- `V6__analytics.sql`：`ana_dataset`、`ana_dataset_field`、`ana_query_template`、`ana_cube`、`ana_cube_dimension`、`ana_cube_measure`、`ana_dashboard`、`ana_widget`
- `V7__data_operations.sql`：`gov_collection`、`gov_collection_run`、`gov_wide_table_build`、`gov_quality_check_run`；`gov_asset` 执行/物化字段；`sched_task_definition.cron_expression` manual-only 支持
- `V8__market.sql`：`mkt_product`、`mkt_product_version`、`mkt_product_application`、`mkt_product_grant`
- `V9__market_version_bindings.sql`：`mkt_product_version.field_bindings` 字段绑定快照
- `V10__security_hardening.sql`：`sys_resource.code` 的 `ROLE_` 前缀保留 CHECK 约束（`ck_sys_resource_code_reserved_role_prefix`）
- `V11__data_policy_menu.sql`：`menu:system:data-policies` 菜单资源（M4 数据策略 UI）
- `V12__scheduler_pause_and_run_snapshot.sql`：`sched_task_definition.paused`（含 QRTZ 暂停回填）、`sched_task_run.definition_snapshot`（M7/M8）
- `V13__system_optimistic_locking.sql`：`sys_user`、`sys_role`、`sys_resource` 的 `version` 乐观锁列（M3）
- `V14__db_constraints_and_indexes.sql`：市场 2 个版本指针 FK、PENDING 申请部分唯一索引、FK 前导索引及 `gov_quality_result(run_id)` 索引（M14）
- `V15__wide_table_switch_state.sql`：`gov_wide_table_build.switch_state`、`switched_at`（M9）

## v1 第二波迁移与升级顺序（V11–V15）

- **只追加**：V1–V15 均不得修改已应用版本；V11–V15 必须按版本顺序应用（V11 → V12 → V13 → V14 → V15）。新增迁移需带表/列/约束注释；本次追加的列与约束均有注释。
- **V11（M4）**：在 `menu:system` 下插入 `menu:system:data-policies`（`/system/data-policies`，sortOrder 60，不显式指定 id，使用现有 sequence，不存在则插入）；不新增 API 权限、表或评估器。ADMIN 自动拥有全部启用资源，其他角色需在角色管理页授予该 MENU 与既有 `system:policy:*` API 资源。
- **V12（M7/M8）**：`sched_task_definition.paused` 为期望暂停状态（从既有 `QRTZ_TRIGGERS` 的 PAUSED/PAUSED_BLOCKED 回填，避免升级后首次 reconcile 误恢复）；`sched_task_run.definition_snapshot` 冻结运行创建时的 handler/params/timeout/retry 策略，旧行为 NULL 时回退当前任务定义，损坏快照 fail-closed 不重试。
- **V13（M3）**：`sys_user`、`sys_role`、`sys_resource` 新增 `version BIGINT NOT NULL DEFAULT 0`；实体 `@Version`，并发修改冲突返回 409 `conflict`，不暴露 version 字段；无需数据回填。
- **V14（M14）**：新增约束/索引与刻意取舍：
  - 2 个 FK：`mkt_product.pending_version_id`、`published_version_id` → `mkt_product_version(id)`，`ON DELETE SET NULL`（产品归属仍由服务层校验，兼容测试/历史清理顺序）。
  - 部分唯一索引 `uk_mkt_application_pending`：`(product_id, applicant) WHERE status='PENDING'`，作为每申请人/产品仅一个 PENDING 申请的数据库兜底（服务层仍用产品行锁串行化）。
  - 8 个 FK 前导索引（`sys_user_role.role_id`、`sys_resource.parent_id`、`sys_role_resource.resource_id`、`gov_metadata_sync_run.source_id`、`gov_asset.target_source_id`、`gov_classification_assignment.classification_id`、`gov_quality_rule.column_id`、`mkt_product_version.dataset_id`）与 `gov_quality_result(run_id)` 索引。
  - **刻意不加** `gov_quality_result.run_id → gov_quality_check_run.run_id` FK：质量读模型测试会直接造结果行，历史结果可能早于批次行；只补索引。也不加跨产品指针校验/状态 CHECK（可能拒绝历史行或需应用层迁移，服务层继续 fail-closed 校验）。
- **V15（M9）**：`gov_wide_table_build.switch_state`：NULL（未进入切换或 V15 前旧行）、`PENDING`（已持久化切换意图，恢复时按物理表核对）、`COMMITTED`（已确认切换成功）、`ABORTED`（未切换或未认领目标）；`switched_at` 仅与 COMMITTED 一起写入。
- **升级验证**：第二波与最终 clean verify 已在空库验证 V1–V15 全部迁移成功；V12 空库/存量库回填、V14 空库/存量数据预检、V15 空库均有定向验证。**存量 V10 → V15 升级冒烟已通过**（此前候选 jar，`commonbase_v1_v10_final`，Flyway 当前版本 10 并成功应用 V11–V15；V11–V15 未变更；日志 `commonbase-v1-v10-v15-upgrade.log`；health 200、admin 登录/`/me`、`/actuator/info` 正常）；最终 GA 镜像新装 DB 角色冒烟 PASS；DB 角色存量升级 runbook 冒烟 PASS；**最终 GA 镜像未单独重跑 V10→V15 与存量升级**。V9→V10 两轮演练保留（第一波 Boot 3.5.16 与 Boot 4.1.4/Flyway 12，dev 库副本、未触碰源库）；**V9 存量先按 V9→V10 路径升到 V10，再按 V10→V15 路径升级；本轮未单独做 V9→V15 一次性升级冒烟**。升级前先备份；**旧 `field_bindings` 数组（schema v1）或 V8/V9 已发布产品需重新提交审核/发布**（重新发布前目录隐藏/交付 409）；V11–V15 必须按序应用；完整生产规模/真实 DBA 变更窗口仍应按发布流程演练，不得直接对生产/开发源库执行。
- **审计与 DB 运行角色最小权限（GA 收尾已实施）**：审计边界为应用只追加写入 + 数据库运行账号最小权限。`compose.prod.yml` 通过一次性 `db-init`/`db-grants`（脚本 `docker/db/`）将迁移 owner（`POSTGRES_USER`/`POSTGRES_PASSWORD`，Flyway 用 `SPRING_FLYWAY_*`）与应用运行账号 `commonbase_app`（`COMMONBASE_APP_DB_PASSWORD`）分离；运行账号对 `audit_log` 仅 `SELECT`/`INSERT`，无 `UPDATE`/`DELETE`/`TRUNCATE`，无 `flyway_schema_history` 访问与 DDL 权限。新库 `commonbase_v1_audit_roles_smoke` 与存量 owner 单账号升级 `commonbase_v1_audit_roles_upgrade` 均 PASS（日志 `commonbase-v1-audit-roles.log`）；**最终 GA 镜像 prod-profile 全新库冒烟 PASS**（DB 角色、audit 权限、15 个迁移、许可端点等）；本次无 schema 迁移（无 V16），存量 runbook 见 [deployment.md](deployment.md) 第 4.3 节。**边界**：不是 WORM/数据库层不可篡改；owner/DBA/超级用户仍可改删/`TRUNCATE`/`DROP`；运行账号可 `INSERT` 任意审计行；v1 不引入审计触发器、哈希链、独立审计库、SIEM 或自动保留策略（保留/归档由 DBA 手工处理）。

## 已知低优先注释残余（不改已应用迁移，2026-12-31 复核）

- `V7__data_operations.sql` 中 `gov_quality_check_run.rule_ids` 注释写“规则 UUID 列表”，实际 `gov_quality_rule.id` 为 `BIGSERIAL`，应按 **BIGINT** 理解；V7 已应用，不改迁移/注释，文档与排障时以实际类型为准。
- `V4__scheduler.sql` 中 `sched_task_definition.cron_expression` 注释未说明 **NULL = manual-only（无 cron 调度）** 语义；`V7__data_operations.sql` 将该列改为可空（`ALTER COLUMN cron_expression DROP NOT NULL`）时也未补充注释。V4/V7 已应用，不改迁移。
- 数据库注释测试当前覆盖 V4（`SchedulerSchemaCommentTest`：Quartz + scheduler 表/列）与 V5（`GovernanceSchemaCommentTest`：`gov_*` 表/列）；V2/V3/V6 尚无同等全量注释断言。这是测试覆盖残余，不代表这些迁移缺注释；后续新增迁移应按规范补齐注释并扩展断言，不对已应用迁移回改。
