# 日志与审计设计（v1）

## 两类日志

### 应用运行日志

- 使用 SLF4J + Spring Boot 默认 Logback。
- 输出到控制台/滚动文件。
- 不写数据库、不接 HDFS/Impala、不接 RabbitMQ。
- 业务模块只使用标准 Logger，不依赖任何公共日志实现类。

### 操作/审计日志

- 归属 `commonbase-system` 的 `audit` 包。
- 统一接口：`AuditService.record(...)`；业务模块只依赖该接口，不接触存储实现。
- 独立事务审计：`AuditService.recordIndependent(...)` 使用 `REQUIRES_NEW`，用于 403 拒绝等必须跨业务回滚保留的事件（实现见 `DbAuditService`）。
- 默认写入 PostgreSQL；v1 不做 RabbitMQ 汇聚、不做请求日志 Filter。
- 查询页面放在系统管理里，仅授权用户可查看。

## 审计字段（建议）

`audit_log`：

- `id`
- `actor`：操作者标识
- `action`：动作，如 LOGIN、PERMISSION_CHANGE、QUERY、EXPORT、POLICY_DENY、POLICY_MASK
- `resource_type` / `resource_id`
- `result`：success / denied / failed
- `request_id`、`ip`
- `created_at`
- `detail`：必要上下文；不写敏感数据明文

## v1 审计范围

- 登录/认证失败与成功
- 未认证/无效 JWT 的 401 认证失败（GA 收尾）：`AUTHENTICATION_FAILED` + `result=denied` + `resourceType=http`，`detail` 为 `missing_token`/`token_invalid`/`token_expired`/`user_unavailable`；独立事务、请求级去重，不记录 token/Authorization/密码/claims；登录接口失败仍记 `LOGIN`，不重复写本事件
- 登录限流拒绝（`LOGIN` + `result=denied` + `detail=rate_limited`；429 响应带 `Retry-After`，单实例内存计数器，重启清零）
- 用户、角色、权限、数据权限、列级策略变更
- 管理员创建（bootstrap：`BOOTSTRAP_ADMIN_CREATE`，actor=bootstrap）
- HTTP/服务层 403 拒绝：`ACCESS_DENIED`（`resourceType=http`，`detail=authorization_denied`），在独立事务中记录
- 数据查询、预览、导出及列级拒绝/脱敏
- 系统配置变更
- 数据源/模型等关键治理操作

## 约束

- 不做全局单例 Logger；
- 不要求每个类注入日志服务；
- 不在业务代码里散落日志存储逻辑；
- 审计写入失败不能静默吞掉关键安全事件（记录应用错误日志并告警）；403 独立事务审计失败只记录错误日志，不把 403 变成 500；
- 敏感内容脱敏，禁止记录口令、token、明文敏感字段；登录/密码策略错误不回显提交的口令；
- **认证失败审计边界（GA 收尾）**：401 审计失败只记错误日志、不改变 401；高并发未认证探测可放大 `audit_log` 写入（未限流）；`token_expired` 依赖框架异常文案；`X-Request-Id` 由客户端提供，仅用于审计关联，不能作为可信身份依据。
- **客户端 IP 口径（M2）**：审计 `ip` 由统一 `ClientIpResolver` 解析。`COMMONBASE_SECURITY_CLIENT_IP_TRUSTED_PROXIES` 默认空，不信任 `X-Forwarded-For`，使用直连对端地址；配置可信代理 IP/CIDR 后从右向左跳过可信跳，malformed XFF 整链回退直连；结果归一化并限长，供审计、登录限流与控制器共用。
- **审计存储与不可篡改边界（M2 + GA 收尾）**：应用层只追加（无审计更新/删除 API）；生产 `compose.prod.yml` 通过一次性 `db-init`/`db-grants` 将迁移 owner 与应用运行账号 `commonbase_app` 分离，运行账号对 `audit_log` 仅 `SELECT`/`INSERT`，不能 `UPDATE`/`DELETE`/`TRUNCATE`，也不能访问 `flyway_schema_history` 或执行 DDL（新库与旧 owner 部署升级冒烟 PASS，日志 `commonbase-v1-audit-roles.log`，详见 [deployment.md](../development/deployment.md) 第 4 节）。**边界**：这是应用运行账号最小权限，不是 WORM 或数据库层不可篡改；owner、DBA、超级用户或持有 owner 凭据的人仍可修改/删除/`TRUNCATE`/`DROP` `audit_log`；运行账号可以 `INSERT` 任意审计行，审计内容真实性依赖应用代码、认证与日志审查；**v1 不实现数据库审计触发器或哈希链**，没有独立审计库、签名、WORM 归档或 SIEM 外送。
- **审计保留/归档边界（已接受）**：v1 不自动清理、归档或轮转 `audit_log`；审计行随登录、变更、查询/导出等操作持续增长，存储容量与查询性能由运维/DBA 监控；保留与归档由 DBA 以 owner 权限手工执行，不提供管理页面或自动策略；这与“应用运行账号最小权限”一起构成当前审计运行边界，不代表生产级审计归档已交付。
