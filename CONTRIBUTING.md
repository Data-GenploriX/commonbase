# 参与贡献 / Contributing to commonbase

感谢你愿意参与 commonbase！无论是缺陷报告、文档改进、测试补充还是代码贡献，都非常欢迎。

- 行为准则：[CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)
- 安全漏洞：请勿公开提交 issue，按 [SECURITY.md](SECURITY.md) 私下报告
- 使用与架构文档：[README.md](README.md)、[使用说明](docs/usage-guide.md)、[v1.0.0 发布说明](docs/releases/v1.0.0.md)

## 1. 开发环境

推荐使用 Docker Desktop + Docker Compose，不要求本机安装 JDK/Node/Maven：

```bash
docker compose -f compose.dev.yml up -d
```

开发容器：`commonbase-dev-maven`（JDK 21 + Maven 3.9）、`commonbase-dev-node`（Node 24）、`commonbase-dev-postgres`（PostgreSQL 16）。所有构建、测试都在这套隔离容器内运行；**不要**复用或修改外部已有的其它 PostgreSQL/Spark compose 项目。

后端与前端依赖已经包含在容器镜像/卷中；首次 clone 后如需重建开发容器，按 [docs/development/environments.md](docs/development/environments.md) 操作。

## 2. 后端构建与测试

测试必须显式指定一个**专用测试库**（不要使用开发/运行库 `commonbase`）：

```bash
# 示例：使用开发容器内置的 PostgreSQL，库名必须是 commonbase_test、commonbase_*_test 或 commonbase_v1_*
docker compose -f compose.dev.yml exec -T \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/commonbase_test \
  maven mvn -B -ntp verify
```

- 运行全量 `mvn -B -ntp clean verify`；首次运行或改动迁移/依赖后请跑全量，CI 亦会执行全量测试。
- 测试库保护：`TestDatabaseGuard` 会拒绝不在白名单内的数据库名，避免误连开发/生产库。数据库连接默认来自 `compose.dev.yml` 的 `dev` profile 凭据。
- 真实环境 opt-in 测试（默认跳过）：
  - 大数据引擎：`-Dcommonbase.realenv=true` 及 `commonbase.realenv.<name>.*` 属性（Hive/Spark/Impala 驱动目录与 URL），说明见 `RealBigDataEnvironmentTest` 与 [docs/development/external-jdbc-drivers.md](docs/development/external-jdbc-drivers.md)。
  - 真实 MySQL：参考 `scripts/real-mysql-governance-acceptance.sh`（需要 Docker 的 MySQL 8.4 容器）。
- **数据库迁移**：`V1`–`V15` 已发布，只能追加新版本（如 `V16__...sql`），不能修改已应用的迁移文件；任何新建数据库/表/列必须有 `COMMENT`，见 [docs/development/database-standards.md](docs/development/database-standards.md)。
- **测试清理**：新增集成测试必须只清理自己创建的数据，不执行全表删除，不依赖共享库状态；测试库名必须符合白名单。

## 3. 前端构建与测试

```bash
docker compose -f compose.dev.yml exec -T node sh -lc 'cd /workspace/web && npm ci && npm test && npm run type-check && npm run build'
```

- 真实浏览器 E2E（系统 Chrome/Edge；可选）：见 [web/README.md](web/README.md) 的「真实浏览器 E2E（Playwright）」；E2E 必须使用专用库（如 `commonbase_v1_e2e`），不要指向开发/生产库。
- 前端依赖与 `package-lock.json` 必须一起提交；不要手工编辑 lockfile 的完整性字段。

## 4. 仓库约定

- **无旧品牌**：不得引入旧项目名称、Logo、客户数据、配置或标识到页面、代码、文档、资源或测试中。
- **模块边界**：业务模块只依赖 `commonbase-scheduler-api`，不直接依赖 Quartz；v1 不引入 Redis 作为核心启动/会话依赖；不引入 HBase/Phoenix 等 v1 范围外实现。
- **发布对齐**：生产必须运行由 GitHub tag/commit 构建的已测试镜像，不在生产主机重新构建；发布由维护者执行。
- **禁止提交真实密钥/凭据**：JWT secret、数据库密码、数据源密码、治理加密密钥等通过环境变量/密钥管理系统提供；测试用开发默认值仅限 `dev`/`test` profile，不得用于生产。提交前请检查 `git diff`，不要提交 `.env`、私钥、真实数据或本机路径。
- **审计与数据权限**：任何新增查询/导出路径必须经过现有引擎与数据权限评估，不得绕过列级 `DENY`/`MASK`；`MASK` 的已接受边界见 [v1.0.0 发布说明](docs/releases/v1.0.0.md)。
- **依赖与许可证**：新增/升级依赖请附许可证与安全评估；发布制品需更新 `THIRD-PARTY-NOTICES.md`（`scripts/generate-third-party-notices.py`）并复核 `THIRD-PARTY-NOTICES.md`。
- **文档**：用户可见行为/权限/配置变化需同步更新 README、使用说明和发布说明；文档中不要写本机绝对路径或内部环境信息。
- **AI 辅助贡献**：可使用 AI 编码助手，但提交者需对结果负责；请遵循仓库规则（如 `AGENTS.md`），并自行审查生成内容、测试与许可证/安全影响。

## 5. 提交与 Pull Request

1. Fork 仓库或在分支上开发，保持每个 PR 聚焦单一主题；建议使用清晰的提交信息（如 `feat(scope): ...`、`fix(scope): ...`、`docs: ...`）。
2. 添加/更新测试，确保本地 `mvn verify`（后端）与 `npm test` / `npm run build`（前端）通过。
3. 更新相关文档与 `THIRD-PARTY-NOTICES.md`（如依赖变化）。
4. 发起 PR，填写 PR 模板（变更摘要、测试证据、影响范围、迁移/文档说明）；关联相关 issue。
5. CI 必须通过（后端测试、前端测试/构建、fresh-DB smoke）；维护者 review 后合并。
6. **DCO**：建议使用 `git commit -s` 添加 `Signed-off-by`，表示你同意开发者原创证书（https://developercertificate.org/）。本项目不要求 CLA；贡献按 Apache License 2.0 授权。

发布 tag（`v*`）仅由维护者创建；tag 会触发 release workflow（`mvn verify`、前端测试/构建、GHCR 镜像构建与推送）。维护者发布前按 [docs/releases/v1.0.0.md](docs/releases/v1.0.0.md) 与 [docs/development/deployment.md](docs/development/deployment.md) 核对证据与边界。

## 6. 报告问题 / 请求功能

- 缺陷：使用 [Bug report](.github/ISSUE_TEMPLATE/bug_report.md) 模板，附版本、环境、复现步骤、期望/实际结果、脱敏日志（不要附真实敏感数据、密码或 token）。
- 功能请求：使用 [Feature request](.github/ISSUE_TEMPLATE/feature_request.md) 模板，说明场景与 v1 边界；v1 范围外能力（多节点/实时/湖仓等）可先讨论，不保证纳入 v1。
- 安全漏洞：**不要**公开提交 issue，请按 [SECURITY.md](SECURITY.md) 私下报告。

## 7. 开源历史说明

本公开仓库从 `v1.0.0` 代码树生成的干净根提交导入（不包含旧私有仓库历史）；`v1.0.0` 最终 tag 指向在其上包含发布修正与文档回填的提交。文档中提到的部分早期阶段 commit 短哈希（例如 `c2de13b`、`8423e76`）、`commonbase-v1-*` 验收记录文件名、旧 Release/CI 编号、镜像 digest 与制品哈希来自开源前的私有开发历史，仅作为阶段溯源标识保留；这些提交和记录不在公开仓库历史中。当前版本的 commit、GHCR 镜像 digest 与 CI/Release 记录以本仓库的 GitHub Release 与 Actions 为准。

## 8. 许可证

commonbase 以 [Apache License 2.0](LICENSE) 发布。提交贡献即表示你同意以同一许可证授权你的贡献。第三方依赖的许可证/声明见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
