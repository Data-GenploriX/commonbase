# 安全策略 / Security Policy

## 支持的版本 / Supported versions

| 版本 | 支持状态 |
|---|---|
| `v1.0.0`（`main`） | 当前 GA 版本，接受安全报告与修复 |
| 更早版本/快照 | 不再单独支持 |

## 报告安全漏洞 / Reporting a vulnerability

**请不要在公开 issue、讨论或 PR 中披露漏洞细节。**

推荐方式（按优先级）：

1. **GitHub Private vulnerability reporting**：在本仓库的 **Security → Report a vulnerability** 中私下提交（仓库开启该功能时可用）。
2. 若无法使用上述入口：通过仓库所属组织的 GitHub 主页联系维护者（私信/请其建立私下沟通渠道），并说明你希望私下报告安全问题。

报告内容建议包含：

- 受影响的版本/commit、部署方式（`compose.prod.yml` / 自定义）
- 漏洞类型与影响（认证/授权绕过、数据泄露、注入、权限提升、拒绝服务等）
- 最小复现步骤或 PoC（请使用测试数据，不要包含真实用户数据/密钥）
- 已知的缓解措施/建议修复方向

**不要在报告中放入真实密钥、生产数据库内容或他人个人数据。**

本项目为开源社区项目，无漏洞赏金计划，不承诺固定响应时限；维护者会尽力确认、修复并在修复后致谢（如你愿意）。请给予合理的修复与发布窗口后再公开披露；协调披露时间可与维护者协商。

## 安全模型与范围 / Security model and scope

commonbase v1 是单组织、单实例、单节点的数据平台，安全边界摘要如下（详见 [docs/releases/v1.0.0.md](docs/releases/v1.0.0.md)、[docs/development/deployment.md](docs/development/deployment.md)、[docs/architecture/audit-logging.md](docs/architecture/audit-logging.md)）：

- **认证**：数据库用户 + JWT（默认 1h）；bootstrap 管理员由部署环境变量初始化且角色必须包含 `ADMIN`；密码策略（≥12 字符、≤72 UTF-8 字节、非用户名、非常见弱密码）；登录失败限流（5 次/15 分钟/用户+IP、50 次/15 分钟/IP，单实例内存计数）。
- **功能权限（RBAC）**：菜单/按钮/API 权限资源；`ADMIN` 隐含全部启用资源；对 ADMIN 集合与最后管理员有保护；非 ADMIN 不能授予/撤销 ADMIN 或修改 ADMIN 持有者。
- **数据权限**：列/表/数据集级 `DENY`/`MASK` 数据策略，按 `USER`/`ROLE`（及预留 `ORG_NODE`）主体评估；`DENY > MASK > ALLOW`；数据策略对包括 ADMIN 在内的用户生效；产品授权不覆盖列级数据策略。
- **已知设计边界（不属于漏洞，但请知悉）**：
  - `MASK` 仅脱敏返回/导出的值，不保护筛选/排序等谓词，有查询权限的用户可能通过过滤/排序推断原值；需要更强保护请使用 `DENY` 或限制字段/查询权限。
  - 审计为应用只追加 + 数据库运行账号最小权限（`commonbase_app` 对 `audit_log` 仅 `SELECT`/`INSERT`），**不是 WORM**；数据库 owner/DBA/超级用户仍可修改/删除，无触发器/哈希链/独立审计库/SIEM。
  - 运行账号可 INSERT 任意审计行；高并发未认证探测可能放大 `AUTHENTICATION_FAILED` 审计写入。
  - 分类分级是治理元数据，不是访问控制；组织树（`ORG_NODE`）仅预留、无默认 provider。
  - 数据策略版本摘要为 PostgreSQL 原生 O(N) 扫描；`ORG_NODE` 不做存在性校验。
  - 外部 Hive/Spark/Impala 驱动由部署方提供；驱动目录可写等价于 JVM 代码执行权限，请只读挂载并限制写权限。
  - 默认构建不打包 Hive/Spark/Impala JDBC 驱动；`dev`/`test` profile 的开发默认密钥仅用于本地开发，`prod` profile 会拒绝这些默认值。
  - 单节点设计：不要启动多个 backend 指向同一数据库（无 Quartz 集群/多节点恢复）；无内置 Redis、无 SSO/LDAP/OIDC/MFA、无行级安全、无实时/增量采集。
  - 平台不内置对象存储/湖仓；采集/宽表目标仅 PostgreSQL/MySQL；外部大数据引擎只读查询/元数据。
  - 产品交付仅拉取式 API 查询与 CSV 导出，无 M2M API Key/OAuth 客户端、推送/订阅、计费/SLA。
- **部署安全**：生产使用 `compose.prod.yml` 的不可变镜像、非 root、`read_only`、`cap_drop: ALL`、`no-new-privileges`；数据库 owner 与运行账号分离（`db-init`/`db-grants`）；Flyway 使用 owner；`audit_log` 最小权限；`COMMONBASE_SECURITY_CLIENT_IP_TRUSTED_PROXIES` 默认空（不信任 `X-Forwarded-For`），置于反向代理后时请显式配置可信代理并启用 TLS。
- **供应链**：依赖/镜像扫描结果与限制见 [docs/releases/v1.0.0.md](docs/releases/v1.0.0.md) 与仓库历史 SCA 记录；GitHub Actions 固定 40 位 SHA；发布镜像基于固定 digest。已知 Trivy Java DB 未在本地环境完成下载，依赖语言层由 OSV + 厂商标识交叉核对覆盖；无 SBOM/签名/provenance（开源前已在文档披露）。
- **测试数据**：仓库中的测试密码、`dev` 默认值仅作本地/CI 测试用途，不应用于生产；请勿在 issue/PR 中粘贴真实凭据。

## 不在范围内 / Out of scope

- 需要物理/主机/云账户/组织内部权限才能利用的问题；
- 依赖方（PostgreSQL、Docker、GitHub、第三方 JDBC 驱动、浏览器等）自身的漏洞（请报告给上游）；
- 仅影响已明确列为已知边界的项（如 MASK 推断、非 WORM 审计的 DBA 权限、单节点非 HA、`dev` profile 开发默认值被用于生产等）；
- 仅靠社会工程、钓鱼、物理接触或已被入侵的终端/浏览器；
- 理论 DoS/资源耗尽且无实际可利用路径的问题（欢迎私下讨论改进）。

## 依赖与漏洞修复

- 依赖/镜像扫描：欢迎对 `pom.xml`、`web/package-lock.json`、`Dockerfile`、`docker/web.Dockerfile` 及发布镜像提出安全修复 PR。
- 修复 PR 请包含可复现测试/证据与影响说明；发布由维护者按 release 流程在修复后 tag 中发布。
- 安全公告（如有）将通过 GitHub Security Advisories / Release 说明发布。

感谢你帮助 commonbase 变得更安全。
