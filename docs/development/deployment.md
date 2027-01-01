# 生产镜像、版本追溯与发布

本文说明 commonbase v1 的单节点生产镜像、运行时拓扑、数据库最小权限角色与审计边界、版本追溯、GHCR 发布流程、供应链硬化和故障排查。v1 只支持**单组织、单实例、单节点**部署；请勿启动多个 `backend` 实例指向同一个 PostgreSQL。Quartz cluster、engine-worker、多节点验证属于 Phase 9，当前未实现。

相关文件：

- `Dockerfile`：后端生产镜像（JRE 21 + 已测试的 Spring Boot jar）
- `docker/web.Dockerfile`、`docker/nginx.conf`：前端与 nginx 反向代理镜像
- `.dockerignore`：镜像构建上下文裁剪
- `compose.prod.yml`：单节点生产 compose
- `docker/db/init-app-role.sh`、`docker/db/apply-app-grants.sh`、`docker/db/apply-app-grants.sql`：运行时角色、默认权限与最小权限授权脚本（见第 4 节）
- `.github/workflows/release.yml`：tag 触发的 GHCR 构建、验证与推送
- `.github/workflows/ci.yml`、`pom.xml`、`web/package.json`、`web/.npmrc`：CI、许可证元数据与 npm audit 配置
- `THIRD-PARTY-NOTICES.md`、`scripts/generate-third-party-notices.py`：发行物许可证与第三方组件声明及生成脚本（见 6.1）
- `commonbase-app/pom.xml`、`commonbase-app/src/main/resources/application.yml`：build-info、git 信息和 `/actuator/info`

## 1. 拓扑与镜像

生产栈由三个常驻容器（`postgres`、`backend`、`web`）和两个一次性初始化容器（`db-init`、`db-grants`）组成，全部在同一个私有 compose 网络中：

```text
浏览器 --HTTPS--> 宿主机反向代理/TLS --> web(nginx :8080) --/api/--> backend(:18080) --> postgres(:5432)
                                              |
                                              +-- 静态 SPA / /healthz / /actuator/(health|info)
```

启动顺序由 compose 依赖强制保证：

```text
postgres(healthy) -> db-init(退出 0) -> backend(Flyway 用 owner，业务连接用 commonbase_app，healthy)
  -> db-grants(退出 0) -> web(启动并对外提供入口)
```

- `commonbase-backend`：基于固定 digest 的 `eclipse-temurin:21-jre-jammy`，以 UID/GID `10001` 运行；只包含 JRE 和已构建 jar，不包含 JDK/Maven/源码/密钥。
- `commonbase-web`：基于固定 digest 的 `nginxinc/nginx-unprivileged:1.31.7-alpine`（nginx 1.31.7、Alpine 3.24；构建时应用 Alpine 安全更新），以 UID/GID `101` 运行；提供 `web/dist` 的 SPA 静态文件、`/api/`、`/actuator/` 反向代理，以及 `/licenses/` 下的 `LICENSE` 与 `THIRD-PARTY-NOTICES.md`。
- `db-init`、`db-grants`：复用 `${POSTGRES_IMAGE}`（默认 `postgres:16`），以迁移 owner 连接数据库，挂载 `docker/db` 只读脚本；不发布端口，`read_only`、`cap_drop: ALL`、`no-new-privileges`，`restart: "no"`。两者必须成功退出（0），否则后续服务不会启动。
- `commonbase-backend`、`commonbase-web` 两个镜像都有 `HEALTHCHECK` 和 OCI 标签（title、description、version、revision、source、licenses）。

固定基础镜像（与当前 Dockerfile 一致）：

| 镜像 | 固定引用 |
|---|---|
| 后端运行时 | `eclipse-temurin:21-jre-jammy@sha256:c49679030e6d840bd2ec87f6f0fe4bef44f788db4b80128c2b09f71563aa1a7f` |
| 前端运行时 | `nginxinc/nginx-unprivileged:1.31.7-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e` |

升级基础镜像时必须同时更新 tag 和 digest，完成本地构建/冒烟后再发布。`compose.prod.yml` 的 `postgres` 默认是 `postgres:16`（可用 `POSTGRES_IMAGE` 覆盖为 digest）。
git/构建版本元数据来自 Maven 构建（见第 5 节），镜像本身不会在 Docker 内重新编译源码；它只打包 Maven 产出的已测试 jar。

镜像当前只构建 `linux/amd64`；其他架构需要用 buildx 显式构建并验证。

## 2. 构建镜像

前置：JDK 21、Maven 3.9+、Node 24/npm、Docker；构建 release 版本时需在干净 tag checkout 上进行（`.git` 存在，才能写入 commit 元数据）。

```bash
# 1) 后端测试并产出 jar（测试库必须显式指定，见 docs/development/environments.md）
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/commonbase_test \
  mvn -B -ntp verify

# 2) 前端测试与构建
(cd web && npm ci && npm test && npm run build)

# 3) 构建后端镜像（先有 commonbase-app/target/commonbase-app-*.jar）
docker build -f Dockerfile -t commonbase-backend:local \
  --build-arg VERSION=0.1.0-SNAPSHOT \
  --build-arg REVISION="$(git rev-parse HEAD)" .

# 4) 构建前端镜像（先有 web/dist）
docker build -f docker/web.Dockerfile -t commonbase-web:local \
  --build-arg VERSION=0.1.0-SNAPSHOT \
  --build-arg REVISION="$(git rev-parse HEAD)" .
```

`Dockerfile` 使用 `commonbase-app/target/commonbase-app-*.jar`，`docker/web.Dockerfile` 使用 `web/dist/`；`.dockerignore` 会排除源码、Git 元数据、node_modules 和除应用 jar 外的构建产物。若 jar 不存在或 `.dockerignore` 排除了它，Docker 构建会直接失败，需先完成步骤 1/2。

## 3. 使用生产 compose 运行

`compose.prod.yml` 不包含真实密钥，所有必填值由部署环境注入。不要把真实 `.env` 提交到仓库（`.gitignore` 已忽略 `.env` 和 `.env.*`）。

### 3.1 必填环境变量

| 变量 | 说明 |
|---|---|
| `COMMONBASE_BACKEND_IMAGE` | 后端镜像的**不可变引用**，生产建议 `ghcr.io/<owner>/commonbase/backend@sha256:<digest>`；不要用 `:latest` |
| `COMMONBASE_WEB_IMAGE` | 前端镜像的不可变引用，建议 `ghcr.io/<owner>/commonbase/web@sha256:<digest>` |
| `POSTGRES_PASSWORD` | 迁移 owner（`POSTGRES_USER`，默认 `commonbase`）的密码；用于 postgres 初始化、Flyway（`SPRING_FLYWAY_USER/PASSWORD`）和 `db-init`/`db-grants`。只交给迁移/DBA，不得作为 backend datasource 密码或交给应用运行环境 |
| `COMMONBASE_APP_DB_PASSWORD` | 应用运行账号 `commonbase_app` 的密码；用于 `db-init` 设置角色密码和 backend datasource。必须与 `POSTGRES_PASSWORD` 不同；修改后需重新 `up -d`（见 4.3） |
| `COMMONBASE_SECURITY_JWT_SECRET` | HS256 JWT 密钥，至少 32 UTF-8 字节；绝不能使用开发默认值 |
| `COMMONBASE_SECURITY_BOOTSTRAP_USERNAME` | 首次初始化管理员用户名；之后认证走数据库，但该变量仍需保持配置 |
| `COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD` | 首次初始化管理员密码；至少 12 个字符，不能是常见弱口令或与用户名相同；之后仍需保持配置 |
| `COMMONBASE_GOVERNANCE_CRYPTO_KEY` | 数据源密码 AES-GCM 加密密钥，至少 32 UTF-8 字节；生产必须显式设置 |

### 3.2 可选环境变量

| 变量 | 默认 | 说明 |
|---|---|---|
| `COMMONBASE_BACKEND_IMAGE_DIGEST` | `not-provided` | 注入 `/actuator/info` 的 `app.imageDigest`；建议设为后端镜像的 `sha256:...` digest |
| `COMMONBASE_WEB_PORT` | `8080` | web 在宿主机 `127.0.0.1` 上的端口（不是公网监听地址） |
| `POSTGRES_DB` | `commonbase` | 与 `COMMONBASE_DATASOURCE_URL` 一起修改；已有数据卷不会自动改库名 |
| `POSTGRES_USER` | `commonbase` | 迁移 owner（对象所有者）；Flyway 通过 `SPRING_FLYWAY_USER/PASSWORD` 使用该账号。仅迁移/DBA 使用；运行时账号固定为 `commonbase_app`，不使用该变量 |
| `COMMONBASE_DATASOURCE_URL` | `jdbc:postgresql://postgres:5432/commonbase` | 若改 `POSTGRES_DB` 必须同步修改；也可指向外部受管 PostgreSQL |
| `POSTGRES_IMAGE` | `postgres:16` | 建议在生产用 digest 覆盖 |
| `COMPOSE_PROJECT_NAME` | `commonbase-prod` | 多套隔离环境时使用不同项目名 |
| `COMMONBASE_SECURITY_JWT_TTL` | `1h` | JWT 有效期 |
| `COMMONBASE_SECURITY_BOOTSTRAP_ROLES` | `ADMIN` | 首个管理员角色 |
| `COMMONBASE_SECURITY_CLIENT_IP_TRUSTED_PROXIES` | 空 | 允许信任的代理 IP/CIDR。为空时 audit/登录限流使用直连对端地址；经 web 代理后会对端显示为 web 容器地址。只填写你控制的代理，不要配置过宽网段 |

生产必须使用 `SPRING_PROFILES_ACTIVE=prod`（镜像和 compose 均已设置）。缺少密钥、使用公开开发默认值或继续使用默认开发加密 key 时应用会 fail-fast，不能启动。

### 3.3 启动与停止

示例（值必须替换，不要把真实密钥写入仓库）：

```bash
# 由部署系统/密钥管理注入的环境文件，放在仓库外，权限仅限部署账号
COMMONBASE_BACKEND_IMAGE=ghcr.io/<owner>/commonbase/backend@sha256:<digest>
COMMONBASE_WEB_IMAGE=ghcr.io/<owner>/commonbase/web@sha256:<digest>
COMMONBASE_BACKEND_IMAGE_DIGEST=sha256:<digest>
POSTGRES_PASSWORD=<strong-db-password>
COMMONBASE_APP_DB_PASSWORD=<runtime-app-db-password>
COMMONBASE_SECURITY_JWT_SECRET=<at-least-32-byte-secret>
COMMONBASE_SECURITY_BOOTSTRAP_USERNAME=<initial-admin-username>
COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD=<initial-admin-password>
COMMONBASE_GOVERNANCE_CRYPTO_KEY=<at-least-32-byte-governance-key>

docker compose --env-file /etc/commonbase/commonbase.env -f compose.prod.yml up -d
docker compose --env-file /etc/commonbase/commonbase.env -f compose.prod.yml ps
docker compose --env-file /etc/commonbase/commonbase.env -f compose.prod.yml logs -f backend web
# 一次性初始化容器的日志
docker compose --env-file /etc/commonbase/commonbase.env -f compose.prod.yml logs db-init db-grants
```

`up -d` 会按第 1 节顺序执行两个一次性初始化容器；正常状态下 `docker compose ... ps -a` 中 `db-init`、`db-grants` 显示 `Exited (0)`，`postgres`、`backend`、`web` 为 healthy/running。若 `db-init` 或 `db-grants` 退出非 0，`web` 不会启动，应先查看其日志并修复，不要跳过依赖手工启动 web。

本地无 GHCR 镜像时，将 `COMMONBASE_BACKEND_IMAGE`/`COMMONBASE_WEB_IMAGE` 指向本节构建出的本地 tag（例如 `commonbase-backend:local`）即可做镜像冒烟；生产必须使用 digest。

停止/升级：

```bash
docker compose --env-file /etc/commonbase/commonbase.env -f compose.prod.yml stop
```

`backend`、`web` 均以只读根文件系统、`tmpfs /tmp`、`cap_drop: ALL`、`no-new-privileges` 运行；数据库数据保存在 compose 的 `commonbase-pgdata` 卷（默认名 `${COMPOSE_PROJECT_NAME}_commonbase-pgdata`）。后端日志走 stdout，不写容器内文件。

**不要执行 `docker compose ... up --scale backend=2`**。v1 的 Quartz 非集群配置、启动恢复和本地调度互斥都不支持多实例；多节点属于 Phase 9。

## 4. 数据库角色与审计最小权限

生产部署把**迁移 owner** 与**应用运行账号**分开：Flyway 用 owner 执行迁移，backend 的 datasource 用固定的 `commonbase_app`。运行账号对 `audit_log` 只有 `SELECT` 和 `INSERT`，不能 `UPDATE`/`DELETE`/`TRUNCATE`，也不能访问 `flyway_schema_history`。该限制由数据库授权强制，不依赖应用代码自觉。

### 4.1 角色与权限模型

| 角色 | 凭据来源 | 使用方 | 权限与边界 |
|---|---|---|---|
| `POSTGRES_USER`（默认 `commonbase`），迁移 owner | `POSTGRES_PASSWORD` | postgres 初始化、Flyway（`SPRING_FLYWAY_USER`/`SPRING_FLYWAY_PASSWORD`）、`db-init`/`db-grants`、DBA 维护 | 数据库/对象 owner，可 DDL；仅用于迁移和 DBA 维护，不得作为 backend datasource 或交给应用运行环境 |
| `commonbase_app`，运行时账号（固定名称） | `COMMONBASE_APP_DB_PASSWORD` | backend 的 `SPRING_DATASOURCE_USERNAME/PASSWORD` | 仅 `LOGIN`；无 `SUPERUSER`/`CREATEDB`/`CREATEROLE`/`REPLICATION`/`BYPASSRLS`；`CONNECT` + `public` schema `USAGE`；现有及未来业务表 `SELECT/INSERT/UPDATE/DELETE`；序列 `USAGE/SELECT`；`audit_log` 仅 `SELECT/INSERT`；`flyway_schema_history` 无任何权限；无 `CREATE`（不可建表/DDL） |

`compose.prod.yml` 为 backend 设置：

- `SPRING_DATASOURCE_USERNAME=commonbase_app`，密码取 `COMMONBASE_APP_DB_PASSWORD`；
- `SPRING_FLYWAY_USER=${POSTGRES_USER}`、`SPRING_FLYWAY_PASSWORD=${POSTGRES_PASSWORD}`、`SPRING_FLYWAY_URL` 与 datasource URL 一致；Flyway 始终用 owner 迁移，业务连接始终用 `commonbase_app`。

脚本：

- `docker/db/init-app-role.sh`（`db-init` 服务）：幂等创建/规范化 `commonbase_app`，从环境变量设置密码并保证非特权属性，授予 `CONNECT`，然后执行 `apply-app-grants.sql`。它在 backend 启动前运行，因此**存量库**在切换前就能为已存在的表授予正确权限。
- `docker/db/apply-app-grants.sh` + `apply-app-grants.sql`（`db-grants` 服务，也可由 DBA 直接执行）：设置 owner 的默认权限（未来表 DML、序列 `USAGE/SELECT`），重置并重授现有业务表权限，并显式收紧 `audit_log`（仅 `SELECT/INSERT`）与 `flyway_schema_history`（全部收回）。脚本幂等，不输出密码。

`audit_log` 的 `INSERT` 需要 `audit_log_id_seq` 的 `USAGE`，因此运行账号保留该序列 `USAGE/SELECT`（不含 `UPDATE`，不能 `setval`）。其余业务表仍保留完整 DML，供数据策略、用户、调度器等正常写入。

> **边界**：这是**应用运行账号的最小权限**，不是 WORM/防篡改存储。owner、超级用户、DBA 或持有 owner 凭据的人仍可修改、删除、`TRUNCATE` 或 `DROP` `audit_log`；`COMMONBASE_APP_DB_PASSWORD` 与 `POSTGRES_PASSWORD` 必须分别保存在密钥管理中，owner 凭据不得注入 backend。更强的审计不可篡改（独立审计库/append-only 角色、触发器、签名、WORM 归档、SIEM 外送）不在 v1 范围内。

### 4.2 首次部署

1. 准备第 3 节的必填环境变量（包括两个**不同**的数据库密码），在仓库外保存 env 文件。
2. 确保 `docker/db/` 随部署目录一起发布（compose 以只读方式挂载 `./docker/db`）。
3. 执行 `docker compose --env-file ... -f compose.prod.yml up -d`，顺序为：

   ```text
   postgres healthy -> db-init exited 0 -> backend healthy (Flyway owner; datasource commonbase_app)
     -> db-grants exited 0 -> web started
   ```

4. 用 `docker compose ... ps -a` 确认 `db-init`、`db-grants` 为 `Exited (0)`，其余 healthy/running；并用 4.4 节 SQL 验证权限。

新库首次迁移时，`db-init` 先设置 owner 的默认权限，因此 Flyway 建表后 `commonbase_app` 可以启动并完成 bootstrap；`db-grants` 紧随 backend healthy 运行，在 `web` 启动前收回 `audit_log` 的 `UPDATE/DELETE/TRUNCATE` 和 `flyway_schema_history` 权限。对外入口 `web` 只在 `db-grants` 成功后启动。**不要绕过该顺序**（例如单独启动 web、把 backend 端口发布到宿主机、或在 `db-grants` 失败时手工启动 web）；backend 只监听 compose 内部网络，不发布宿主机端口。

### 4.3 已有部署迁移 runbook（owner 单账号 -> 角色分离）

适用于此前已用旧版 `compose.prod.yml`（backend 直接使用 `POSTGRES_USER`）运行、数据库已迁移到 V15 的部署。本次变更不新增 Flyway 迁移（没有 V16），只改角色与授权；但仍应先备份。

1. **备份并确认可恢复**

   ```bash
   mkdir -p /backup/commonbase
   docker compose --env-file /etc/commonbase/commonbase.env -f compose.prod.yml \
     exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -Fc "$POSTGRES_DB"' \
     > /backup/commonbase/commonbase-$(date +%Y%m%d-%H%M%S).dump
   ls -lh /backup/commonbase/
   ```

   备份文件必须非空；生产执行前请在隔离库验证恢复，不要用恢复测试覆盖生产库。
2. **更新部署文件与环境变量**：部署新的 `compose.prod.yml`、`docker/db/` 脚本和镜像；在 env 文件中新增 `COMMONBASE_APP_DB_PASSWORD`（强随机、与 owner 密码不同），保留原 `POSTGRES_PASSWORD` 不变。已有数据卷不会因环境变量变化而修改 owner 密码。本变更只涉及 compose/env/脚本，当前应用镜像已支持 `SPRING_FLYWAY_*`，不需要为此重建镜像；如同时做正式发布，按第 5/6 节流程使用发布镜像。
3. **停止对外入口和旧 backend**（保留 postgres 运行，避免旧应用在切换期间继续以 owner 写入）：

   ```bash
   docker compose --env-file /etc/commonbase/commonbase.env -f compose.prod.yml stop web backend
   ```

4. **先运行 `db-init` 创建角色、默认权限和存量对象授权**（此时不要启动新 backend）：

   ```bash
   docker compose --env-file /etc/commonbase/commonbase.env -f compose.prod.yml run --rm --no-deps db-init
   ```

   退出码必须为 0；输出应包含 `db-init: ensuring runtime role commonbase_app ...` 与 `db-init: done`。此步骤后 `audit_log` 对 `commonbase_app` 已只有 `SELECT,INSERT`，`flyway_schema_history` 无权限，现有业务表已有 DML。
5. **启动新编排并等待**：

   ```bash
   docker compose --env-file /etc/commonbase/commonbase.env -f compose.prod.yml up -d
   docker compose --env-file /etc/commonbase/commonbase.env -f compose.prod.yml ps -a
   ```

   等待 `backend`、`web` 为 healthy，`db-init`、`db-grants` 为 `Exited (0)`。backend 以 owner 运行 Flyway（已是 V15 时应记录 `Schema "public" is up to date. No migration necessary.`），并以 `commonbase_app` 提供业务连接。
6. **验证账号与权限**（见 4.4 节）：确认 `pg_stat_activity` 中 backend 的 JDBC 连接用户为 `commonbase_app`、`flyway_schema_history.installed_by` 仍为 owner；对 `audit_log` 的 `UPDATE`/`DELETE`/`TRUNCATE` 必须以 `permission denied` 失败；业务写入（数据策略/用户）正常；旧 `audit_log` 行与业务数据仍在。
7. **失败处理/回滚**：
   - `db-init` 失败：不要启动新 backend；检查 owner 凭据、`POSTGRES_USER`/`POSTGRES_PASSWORD`、脚本挂载和数据库连通性；修复后重跑（幂等）。
   - `db-grants` 失败或 backend 不健康：`web` 不会启动；查看 `docker compose ... logs db-init db-grants backend`，不要把 backend datasource 改回 owner 来绕过。
   - 如需回滚到旧版本：保留旧 compose/env 备份，执行旧编排的 `up -d`（旧 backend 使用 owner datasource）。回滚后运行账号仍存在且权限仍收紧，不影响旧应用；审计最小权限约束会随回退回到旧行为，因此优先修复后前向恢复。若升级过程中数据库结构或数据受损，按第 1 步备份恢复；不要仅回滚容器而保留不兼容数据。
   - 本次没有数据库 schema 迁移；若未来版本有迁移，先备份并遵循对应 runbook，Flyway 不会自动回滚。
8. **密码轮换**：修改 `COMMONBASE_APP_DB_PASSWORD` 后执行 `docker compose ... up -d`（`backend` 因 env 变化被重建；`db-init` 先更新角色密码再启动新 backend）。仅修改数据库角色密码而不重建 backend 不会刷新连接池。owner 密码需由 DBA 在 PostgreSQL 中修改并同步 env；已有卷不会自动修改。
9. **外部/受管 PostgreSQL**：不使用内置 postgres 服务时，可让 DBA 以迁移 owner 创建 `commonbase_app` 并执行等价的 `apply-app-grants.sql`；backend 需配置 `SPRING_DATASOURCE_*`（`commonbase_app`）与 `SPRING_FLYWAY_*`（owner，含 URL）。脚本使用 PostgreSQL 16 客户端能力（`psql >= 15` 的 `\getenv`、`ALTER DEFAULT PRIVILEGES`）；角色名固定为 `commonbase_app`，如受管平台要求不同名称，需同步调整 SQL 与 compose。外部库场景未在本环境实测。

### 4.4 验证权限

在运行中的栈上，以 owner 查询（只读）：

```sql
SELECT rolname, rolsuper, rolcreatedb, rolcreaterole, rolcanlogin, rolreplication, rolbypassrls
FROM pg_roles WHERE rolname = 'commonbase_app';
-- 期望：commonbase_app|f|f|f|t|f|f（仅可登录）

SELECT string_agg(privilege_type, ',' ORDER BY privilege_type)
FROM information_schema.role_table_grants
WHERE table_schema = 'public' AND table_name = 'audit_log' AND grantee = 'commonbase_app';
-- 期望：INSERT,SELECT

SELECT has_table_privilege('commonbase_app', 'public.audit_log', 'UPDATE'),
       has_table_privilege('commonbase_app', 'public.audit_log', 'DELETE'),
       has_table_privilege('commonbase_app', 'public.audit_log', 'TRUNCATE');
-- 期望：f|f|f

SELECT count(*) FROM information_schema.role_table_grants
WHERE table_schema = 'public' AND table_name = 'flyway_schema_history' AND grantee = 'commonbase_app';
-- 期望：0

SELECT usename, application_name, count(*) FROM pg_stat_activity
WHERE datname = current_database() GROUP BY 1, 2 ORDER BY 1, 2;
-- 期望：backend 的 "PostgreSQL JDBC Driver" 连接 usename = commonbase_app

SELECT string_agg(DISTINCT installed_by, ',') FROM flyway_schema_history;
-- 期望：commonbase（迁移 owner）
```

以 `commonbase_app` 登录（使用 `COMMONBASE_APP_DB_PASSWORD`，不要在命令行明文写密码；使用交互式 psql、密钥注入或受控跳板机）：

```sql
SELECT current_user, session_user;          -- 期望 commonbase_app / commonbase_app
SELECT count(*) FROM audit_log;             -- 允许
INSERT INTO audit_log (actor, action, result, detail)
VALUES ('verify-app', 'VERIFY_INSERT', 'success', 'app insert check');  -- 允许

UPDATE audit_log SET detail = 'tamper' WHERE actor = 'verify-app';  -- 必须 permission denied
DELETE FROM audit_log WHERE actor = 'verify-app';                    -- 必须 permission denied
TRUNCATE audit_log;                                                  -- 必须 permission denied
SELECT count(*) FROM flyway_schema_history;                          -- 必须 permission denied
CREATE TABLE public.should_fail (id int);                            -- 必须 permission denied
```

也可通过 nginx 用 bootstrap 管理员登录（`POST /api/v1/auth/login` -> Bearer -> `GET /api/v1/auth/me`），执行数据策略 CRUD 与用户新建/更新，确认业务写入正常；这些操作会新增 `audit_log` 行，不会修改或删除既有行。`verify-app` 探测行可在验证后由 owner 显式清理（`DELETE ... WHERE actor = 'verify-app'`）；应用账号本身无权清理。

### 4.5 审计/权限边界

- 运行账号可以 `INSERT` 任意审计行（审计内容真实性依赖应用代码、认证和日志审查）；数据库层阻止的是对既有审计行的修改/删除，不是伪造新行。
- owner/DBA 仍具备维护能力；最小权限只限制应用账号。请限制 owner 凭据访问、保护备份与 `COMMONBASE_APP_DB_PASSWORD`，并由 DBA 按需执行保留/归档。
- 脚本假定目标数据库/`public` schema 专用于 commonbase：会对 `public` 下所有现有和未来表授予 `commonbase_app` DML（`audit_log` 除外）、对所有序列授予 `USAGE/SELECT`，并撤销 `PUBLIC` 在 `public` schema 上的 `CREATE`。如果与其他应用共库，请由 DBA 改为独立数据库或独立 schema 后调整脚本，不要直接套用。
- `commonbase_app` 应保持为专用运行账号：不要授予角色成员关系、对象所有权或额外 schema 权限；脚本只规范化其自身角色属性和 `public` 下的对象授权。
- 未验证：外部受管 PostgreSQL 的托管角色/权限差异、真实生产 DBA 变更窗口演练、生产规模备份恢复。本地新装与旧部署升级实测结果见交付报告及日志 `commonbase-v1-audit-roles.log`。

## 5. 版本、commit、镜像 digest 追溯

### 5.1 构建信息

`commonbase-app/pom.xml` 增加：

- `spring-boot-maven-plugin:build-info`：生成 `META-INF/build-info.properties`，应用启动后暴露 `build.version`、`build.time` 等；
- `git-commit-id-maven-plugin`：生成 `BOOT-INF/classes/git.properties`，只包含 `git.branch`、`git.commit.id.abbrev`（40 位完整 commit）、`git.commit.time`。

`/actuator/info` 使用 `management.info` 白名单：`build`、简单模式 `git`、`info.app.*`，不会暴露完整 Git 元数据或任意环境变量。示例响应（本地 `0.1.0-SNAPSHOT` 构建）：

```json
{
  "app": {
    "name": "commonbase",
    "imageDigest": "sha256:..."
  },
  "git": {
    "branch": "v1-hardening",
    "commit": {
      "id": "8affdf4eb319b5036856fb4c7be68124b15f19e3",
      "time": "2026-12-31T13:29:09Z"
    }
  },
  "build": {
    "artifact": "commonbase-app",
    "name": "commonbase-app",
    "time": "2026-12-31T13:36:55.927Z",
    "version": "0.1.0-SNAPSHOT",
    "group": "io.github.datagenplorix"
  }
}
```

- `build.version`：Maven 构建版本；release tag 构建时为 tag 去掉前缀 `v` 的版本（如 `v0.1.0` → `0.1.0`）。
- `git.commit.id`：完整 40 位 Git commit。
- `build.time`：Maven 构建时间（UTC）。
- `app.imageDigest`：部署时注入；未设置时为 `not-provided`。

### 5.2 digest 的边界

镜像无法在自身内容中预先写入“推送后 manifest 的 digest”（会形成循环）。因此：

- 镜像 OCI label（`org.opencontainers.image.revision` / `.version`）在构建时写入 commit 和 tag；
- `/actuator/info` 的 `app.imageDigest` 由部署环境通过 `COMMONBASE_IMAGE_DIGEST` 注入，compose 中对应 `COMMONBASE_BACKEND_IMAGE_DIGEST`；
- 发布后必须用 CI 输出的 digest 更新部署清单并核对 `/actuator/info`。这个字段是部署时注入的，不是镜像内部自证的 digest；正式发布时应由部署系统自动从镜像引用取值，避免人工填错。

### 5.3 版本策略

仓库保持 `0.1.0-SNAPSHOT` 作为开发版本，不因发布擅自修改全局版本。发布时由 `.github/workflows/release.yml` 在干净 checkout 上执行：

1. 校验 tag 匹配 `v<major>.<minor>.<patch>[-prerelease]`；
2. 用 `versions-maven-plugin:set` 临时把 Maven 版本设为 tag 去掉 `v` 的版本（不提交）；
3. 运行 `mvn verify` 和前端 `npm test`/`npm run build`，确保 build-info 版本与 tag 一致；
4. 打包并上传已测试 jar、前端 dist；
5. 在下一次 job 中使用同一份 artifact 构建后端/前端镜像，写入 tag 和 commit label，推送 GHCR 并输出 digest。

因此：本地手工镜像通常为 `0.1.0-SNAPSHOT`，只用于开发/冒烟；生产必须使用 release workflow 生成的、版本与 Git tag 对齐的 digest 镜像。

## 6. GHCR 发布流程

`.github/workflows/release.yml` 在 push tag `v*` 时触发。它不使用手工生产密钥：验证 job 只使用临时测试数据库和 CI-only 测试凭据；推送 job 使用 `GITHUB_TOKEN` 登录 GHCR，需要 `packages: write` 权限：

```text
git tag v0.1.0
git push origin v0.1.0
```

发布 job 产出：

- `ghcr.io/<owner>/commonbase/backend:v0.1.0` 与 `:sha-<full-commit>`
- `ghcr.io/<owner>/commonbase/web:v0.1.0` 与 `:sha-<full-commit>`
- job summary 中的镜像 digest，以及 `release-image-digests` artifact（包含两份 `image@sha256:...` 引用）

部署时使用 digest 引用（例如 `ghcr.io/<owner>/commonbase/backend@sha256:...`），把 digest 同时填入 `COMMONBASE_BACKEND_IMAGE_DIGEST`，再执行 `compose.prod.yml`。

前提/注意事项：

- 仓库 Actions 必须允许 `packages: write`；本仓库 v1.0.0 的镜像包已由 Release #2 推送。发布时组织为 GitHub Free 计划、Packages 的 Public 选项不可用，因此两个包为私有：部署主机需用有 `read:packages` 权限的 token 登录 `ghcr.io`；也可从源码自行构建。若后续组织计划/包可见性调整，可在包设置中将其设为 Public。
- 该 workflow 的 actions 全部按 40 位 commit SHA 固定；更新 action 版本需要人工审查和更新 SHA。
- 公开仓库 v1.0.0 已由 tag `v1.0.0` 的 Release #2 在 GitHub Actions 中完成验证、构建并推送仓库作用域 GHCR 镜像（verify 17/17、publish 17/17，digest 见发布说明）。本机没有 `read:packages` 凭据，未用 `docker pull` 复核；发布事实以 Actions 成功运行与 digest 产物为准。
- 当前发布只构建 `linux/amd64`，未做镜像签名、SBOM、provenance attestation；如合规要求需要另行接入。生产发布还应固定 `POSTGRES_IMAGE` digest。
- `release.yml` 会在推送镜像前运行源码测试与构建，但不会在推送前启动新镜像做容器冒烟；本地/交付环境验证通过后，首次正式发布仍建议先在 test 环境用最终 digest 镜像按第 7 节步骤完成冒烟。

### 6.1 供应链硬化

- **Actions 固定 SHA**：`.github/workflows/ci.yml` 的 10 处 `uses:` 与 `.github/workflows/release.yml` 的 13 处 `uses:` 全部固定为 40 位 commit SHA；CI 使用的 checkout/setup-java/setup-node/upload-artifact/download-artifact 与 release 使用同一组 pin。升级 action 必须人工审查并同时更新 SHA 与版本注释。
- **Web 基础镜像与 EOL 修复**：`docker/web.Dockerfile` 从 `nginxinc/nginx-unprivileged:1.27-alpine`（Alpine 3.21 EOSL、nginx 1.27 EOL）升级到 `nginxinc/nginx-unprivileged:1.31.7-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e`（nginx 1.31.7、Alpine 3.24；按 endoflife.date 2026-12-31 查询，nginx 1.31 仍在支持期、Alpine 3.24 EOL 为 2028-06-01）。基础镜像构建于 2026-10-19，仍带旧 Alpine 3.24 补丁包；Dockerfile 因此在构建时以临时 root 执行 `apk upgrade --no-cache` 应用当前 Alpine 3.24 安全修复，然后恢复 `USER 101:101`（运行时非 root 不变）。镜像仍含 `curl`，HEALTHCHECK 不变；`--read-only --tmpfs /tmp --user 101:101` 冒烟验证 `/healthz` 200、SPA 200、`/licenses/*` 200、容器 health 状态 healthy。Trivy 0.71.2（DB 快照 2026-12-31）对比：基线 `commonbase-web:local`（1.27-alpine）**3 Critical / 75 High**；未打补丁的 1.31.7 基础镜像 **1 Critical / 32 High**；最终本地 `commonbase-web:sca-test`（当前 `web/dist`，image `sha256:74e47f0262d0…`）为 **0 Critical / 0 High / 0 Medium / 0 Low**（71 个 apk 包，0 个唯一 CVE）。Trivy 0.71.2 对 Alpine 3.24 提示 "not on the EOL list"（非 EOSL；旧 3.21 的 EOSL 警告已消失）。证据：工作区外 `commonbase-v1-sca/post-fix-web*.json`、`post-fix-web.log`。
- **Logback/Jackson 安全覆盖**：根 `pom.xml` 固定 `<logback.version>1.6.8</logback.version>`（Boot 4.1.4 默认 1.5.38；修复 CVE-2026-19880、CVE-2026-104721）与 `<jackson-bom.version>3.1.10</jackson-bom.version>`（Boot 4.1.4 默认 3.1.9；修复 CVE-2026-142547，作用于 `tools.jackson.core:jackson-core`/`jackson-databind`），**Boot parent 保持 4.1.4 未升级**。`dependency:tree` 确认解析为 logback-classic/core **1.6.8**、jackson-core/databind **3.1.10**；`BootstrapAdminInitializerTest`（专用测试库 `commonbase_v1_sca`，库名符合测试库白名单）**3/3 通过**；prod profile 启动冒烟（专用库 `commonbase_v1_sca_boot`）health `UP`、login 成功、`/me` 返回 `ADMIN`（111 permissions），日志无 `NoSuchMethodError`/`NoClassDefFoundError`/`AbstractMethodError` 或 ERROR。OSV 对升级后 103 个 Maven 组件再次查询返回 0 命中；但 SCA 报告已证明 OSV 对 Logback/Jackson 等公告存在 Maven 映射缺口，这不是 clean bill 的依据——本次修复以 CVE 修复版本、Snyk/vendor 公告和实际依赖解析为准。证据：`post-fix-dependency-tree.log`、`post-fix-compat-test.log`、`post-fix-osv-meta.json`。
- **LICENSE / 第三方声明**：根 `LICENSE` 为 Apache-2.0；根 `pom.xml` 的 `<licenses>` 与 `web/package.json` 的 `"license": "Apache-2.0"` 保留，镜像 OCI label 同样标注 Apache-2.0。`THIRD-PARTY-NOTICES.md` 由 `scripts/generate-third-party-notices.py` 基于**实际构建的 fat jar**、SCA `licenses.csv` 和 `web/package-lock.json` 生成：103 个 jar = 7 个自有 commonbase 模块（`io.github.datagenplorix:*`，按项目 Apache-2.0，版本随发布 tag，不列入第三方表）+ 96 个第三方 Maven 组件（group:artifact:version、声明许可证、jar 内 LICENSE/NOTICE 路径或链接）、50 个前端生产 npm 包，并对 7 个 copyleft 组件（Logback EPL-2.0/LGPL-2.1 双许可、MySQL Connector/J GPL-2.0 + Universal FOSS Exception、Jakarta API 的 EPL/GPL+CPE/EDL 双许可、AspectJ EPL-2.0）列出义务说明。位置：fat jar 根 `META-INF/LICENSE`、`META-INF/THIRD-PARTY-NOTICES.md`；backend 镜像 `/app/licenses/`；web 镜像 `/usr/share/nginx/html/licenses/`（HTTP `/licenses/`，不影响 `/healthz` 和 SPA 回退）。嵌套第三方 jar 保留其原始 LICENSE/NOTICE。**最终 clean verify 后若 jar 变化，必须用最终 jar 重新运行生成脚本、核对无旧版本，并重建镜像**；本文件是工程合规汇总，不代替法律审查；基础 OS 包未逐项列入（需要完整 OS 清单时另行生成 SBOM）。
- **npm registry 与 audit**：`web/.npmrc` 保留安装镜像 `registry.npmmirror.com` 和 `audit=false`（避免 `npm ci` 自动审计走镜像的漏洞接口而失败/产生噪音）。CI 的 `frontend` job 在 `npm ci` 后显式执行 `npm audit --registry=https://registry.npmjs.org --audit-level=high`，对官方 registry 的漏洞 API 审计；high/critical 漏洞会使 job 失败，低等级漏洞仍会打印供审查。本地 Node 24/npm 11.13.0 实测该命令成功且当前 0 漏洞；在临时副本中带 license 改动的 `npm ci` 也通过。
- **未纳入 v1.0.0 或由发布记录补充**：GitHub Actions CI 已实际运行成功（私有归档阶段的 CI #16（main）三 job 通过）；`v1.0.0` tag 触发的 release workflow（含 npm audit 网络、GHCR 构建推送）已在私有归档阶段的 Release #1 成功（verify 15/15、publish 17/17；digest 见发布说明）；Maven wrapper、Node 基础镜像非 root/多架构、依赖锁定/校验和、SBOM/签名/OS 许可证清单尚未纳入。Trivy 0.71.2 早于 0.77（本环境 0.77 下载包不完整），DB 为 2026-12-31 快照，只扫 OS 包（未启用 Trivy Java DB）；`apk upgrade` 在构建时解析 Alpine 3.24 当前补丁版本（未做 APKINDEX 快照固定），重建后应重扫并记录。`commonbase-web:sca-test`/`commonbase-backend:sca-test` 为修复阶段本地镜像；最终 `v1.0.0` 发布须在最终干净提交上重建 jar 与镜像（由发布流程/发布记录执行），并重新生成 notices、复扫与核对 licenses/healthcheck。OSV 与 vendor feed 不能保证覆盖所有历史/未来公告；发布时应按 SCA 报告复核。
- **公开仓库发布（2027-01-01）**：公开仓库 Release #2（run `53108569897`）成功，verify 17/17、publish 17/17；GHCR 使用仓库作用域镜像名，镜像 digest 与 jar 校验值见 [v1.0.0 发布说明](../releases/v1.0.0.md) 4.1 节；CI #26（main）与 CI #27（tag）通过。

## 7. 本地/发布前冒烟

空库冒烟必须使用一次性数据库，不能使用开发库 `commonbase`。示例：

```bash
# 一次性数据库名；compose 创建新卷，数据库会由 Postgres 容器创建
POSTGRES_DB=commonbase_v1_audit_roles_smoke
COMMONBASE_DATASOURCE_URL=jdbc:postgresql://postgres:5432/commonbase_v1_audit_roles_smoke
COMPOSE_PROJECT_NAME=commonbase-audit-smoke
COMMONBASE_WEB_PORT=18082
POSTGRES_USER=commonbase
POSTGRES_PASSWORD=<owner-db-password>
COMMONBASE_APP_DB_PASSWORD=<runtime-app-db-password>
COMMONBASE_BACKEND_IMAGE=commonbase-backend:local
COMMONBASE_WEB_IMAGE=commonbase-web:local
```

其余必填密钥（JWT/bootstrap/governance crypto）按 3.1 节使用非默认值。启动并等待 healthy 后，对 `http://127.0.0.1:18082` 验证：

- `GET /` 与 `/login` 返回 SPA（history fallback）；静态 JS 资源 200；
- `GET /healthz` 200；`GET /actuator/health` 为 `UP`；
- 用 bootstrap 凭据 `POST /api/v1/auth/login` 取得 token（不要把 token 写入日志），再用 `Authorization: Bearer` 调用 `/api/v1/auth/me`，确认用户与 `ADMIN`；
- `GET /actuator/info` 含 `build.version`、`git.commit.id`、`build.time`、`app.imageDigest`；
- 数据库 `flyway_schema_history` 成功迁移到最新版本（当前 V1–V15），并核对响应安全头；
- `db-init`、`db-grants` 均 `Exited (0)`，且启动顺序满足 `db-init -> backend healthy -> db-grants -> web`；
- `flyway_schema_history.installed_by` 为迁移 owner（`commonbase`）；`pg_stat_activity` 中 backend 的 JDBC 连接用户为 `commonbase_app`；
- 以 `commonbase_app` 直接登录：`SELECT`/`INSERT` `audit_log` 允许，`UPDATE`/`DELETE`/`TRUNCATE` 被拒绝；访问 `flyway_schema_history` 和 `CREATE TABLE` 被拒绝；
- 经 nginx 完成数据策略创建/更新/删除与用户新建/更新（业务写入），并确认 `audit_log` 新增对应审计行；旧部署升级场景下还确认升级前审计行与业务数据保留。

本次镜像冒烟使用本地镜像 `commonbase-backend:local`/`commonbase-web:local`，同时验证了**新库首次安装**和**从旧 owner 单账号部署升级**两条路径；详细结果（容器/镜像 ID、健康检查、登录、`/me`、info、Flyway V1–V15、角色权限矩阵、审计拒绝、业务写入、升级前后数据保留）随交付报告提供，日志文件为 `commonbase-v1-audit-roles.log`。该日志使用本地镜像，不代表 GHCR 发布链路已实测。

## 8. 故障排查

| 现象 | 检查/处理 |
|---|---|
| 启动失败：`commonbase.security.jwt.secret must be configured` 或提示 `public development default` | 设置非默认的 `COMMONBASE_SECURITY_JWT_SECRET`、`COMMONBASE_SECURITY_BOOTSTRAP_USERNAME/PASSWORD`；确认没有 `SPRING_PROFILES_ACTIVE=dev`。bootstrap 凭据在首次初始化后仍必须保留 |
| 启动失败：`commonbase.governance.crypto-key ...` | 设置至少 32 UTF-8 字节的非默认 `COMMONBASE_GOVERNANCE_CRYPTO_KEY` |
| 启动失败：bootstrap 密码策略错误 | 密码至少 12 字符，不得为常见弱口令或与用户名相同；该限制同时适用于首次初始化和启动门禁 |
| backend 一直 unhealthy 或 nginx 返回 502 | `docker compose ... logs backend`；查数据库、`SPRING_DATASOURCE_URL`、`FLYWAY` 和启动门禁。确认只有一个 backend 实例 |
| `db-init` 退出非 0（如 `permission denied to create role`、`must be superuser`、`\getenv: command not found`） | 查 `docker compose ... logs db-init`；脚本须以迁移 owner 运行，`PGUSER`/`PGPASSWORD` 对应 `POSTGRES_USER`/`POSTGRES_PASSWORD`（官方 postgres 镜像的 owner 为 superuser；受管库需 DBA 预建角色）；客户端需 PostgreSQL 15+（默认 `postgres:16`） |
| backend 启动失败：`permission denied for table ...`、`permission denied for schema public`，或 Flyway 建表权限不足 | 确认使用新 compose：`SPRING_DATASOURCE_USERNAME=commonbase_app` 且 `SPRING_FLYWAY_USER=${POSTGRES_USER}`；查 `db-init`/`db-grants` 是否 `Exited (0)`；修复后重跑 `docker compose ... run --rm --no-deps db-init`（幂等）。不要给 `commonbase_app` 授 DDL，也不要把 datasource 换回 owner |
| `db-grants` 失败，`web` 未启动 | 这是 fail-closed 设计：`web` 依赖 `db-grants` 成功完成。查 `docker compose ... logs db-grants`；修复后 `docker compose ... up -d`。不要单独启动 web 绕过依赖 |
| `commonbase_app` 对 `audit_log` 执行 `UPDATE`/`DELETE`/`TRUNCATE` 报 `permission denied` | **预期行为**；审计维护使用 owner/DBA。不要给运行账号补 `UPDATE`/`DELETE`/`TRUNCATE` |
| `commonbase_app` 写入 `audit_log` 报权限/序列错误，或其他业务表报权限不足 | 确认 `db-init`/`db-grants` 已成功执行；检查 `audit_log` 仅有 `SELECT,INSERT`、`audit_log_id_seq` 有 `USAGE/SELECT`、其他业务表有 DML；重跑 `db-grants`（幂等） |
| Postgres 认证失败 | owner 密码 `POSTGRES_PASSWORD` 用于 postgres 初始化、Flyway、`db-init`/`db-grants`；`COMMONBASE_APP_DB_PASSWORD` 用于 backend。两者必须不同且不能混用；已有数据卷不会因修改环境变量自动改密码，需先备份后用 DBA 策略处理，并同步 env |
| `/actuator/info` 缺少 build/git | jar 是否通过包含 git/build-info 插件的 Maven 构建生成；镜像是否由该 jar 构建；`build.time`/commit 是构建生成，不是运行时读取 |
| `app.imageDigest` 为 `not-provided` | 部署环境设置 `COMMONBASE_BACKEND_IMAGE_DIGEST`（或 compose 的 `COMMONBASE_BACKEND_IMAGE_DIGEST`），并与实际镜像 digest 核对 |
| web 启动日志提示 `can not modify /etc/nginx/conf.d/default.conf (...)` | 这是 nginx-unprivileged 镜像的 IPv6 entrypoint 提示；根文件系统只读时配置已由镜像内文件提供，通常可忽略，不影响 `/healthz` |
| 审计日志中的客户端 IP 是 web 容器地址 | 在 `COMMONBASE_SECURITY_CLIENT_IP_TRUSTED_PROXIES` 中只配置你控制的 web/反向代理地址或 CIDR；不要把任意公网网段列为可信代理 |
| 升级/回滚 | 升级前备份 PostgreSQL；确认新镜像 digest 与 release 记录一致；Flyway 只向前迁移，回滚应用版本不能自动回滚数据库，应使用升级前备份/恢复流程 |
| 外部 Hive/Spark/Impala 驱动 | 镜像默认不包含重型外部 JDBC 驱动；驱动加载属于单独交付项，不应通过修改镜像内 jar 或关闭安全限制绕过 |

## 9. 明确不支持/未验证

- 多实例、Quartz cluster、engine-worker、多节点恢复（Phase 9，未开工）。
- 在生产容器内终止 TLS/HSTS；当前 nginx 只有 HTTP 8080，TLS、证书、HSTS、WAF 等由宿主机/外部反向代理负责。
- 非 `linux/amd64` 镜像的发布验证。
- GHCR 真实推送、私有 package 拉取、tag 保护、环境审批、镜像签名/SBOM/provenance；这些必须在 GitHub 组织环境中验证。
- 真实浏览器 E2E（CSP 下的脚本执行、ECharts/Element Plus 交互、双标签会话）已由 Playwright（系统 Chrome 159）12/12 覆盖并纳入发布验证；Firefox/WebKit、CI 自动执行、真实外部域名/HTTPS 终止与生产身份源未验证；发布冒烟另通过 HTTP 验证 SPA 资源、history fallback、代理、登录与安全响应头。
- 外部重型 JDBC 驱动的打包/部署（默认镜像不含）。
- 在生产规模数据上执行完整备份/恢复、容量、压测和高可用演练；这些不属于本次本地镜像冒烟。
- 审计不可篡改仅为**应用运行账号最小权限**：不是 WORM/tamper-evident 存储，owner/DBA/超级用户仍可修改、删除、`TRUNCATE` 或 `DROP`；没有独立审计库、append-only 触发器、签名、外部归档/SIEM 或保留策略自动化。未在外部受管 PostgreSQL 上验证；存量升级 runbook 已用本地 compose 从旧 owner 部署实测，但未在生产规模/DBA 变更窗口演练，备份/恢复命令与运行账号密码轮换流程未单独实测。
- 供应链：GitHub Actions CI 历史运行成功；`v1.0.0` tag 的 release workflow 运行与 GHCR 推送结果记录在发布记录/`release-image-digests`；npm audit 在 GitHub runner 网络下的结果、release workflow 的 npm audit、Maven wrapper、Node 镜像非 root/多架构、依赖锁定/校验和、SBOM/签名/OS 许可证清单尚未完成或未纳入。镜像漏洞扫描覆盖 Trivy 0.71.2 + 2026-12-31 DB 的 OS 包（未启用 Trivy Java DB；语言层由 OSV+厂商/CVE 交叉核对覆盖）；`apk upgrade` 未固定 APKINDEX 快照；Logback/Jackson 修复已通过最终全量 verify（770 tests / 0 failures / 0 errors / 6 skipped，opt-in 真实验收单独 PASS）与最终镜像冒烟；最终 web/backend 镜像由最终提交构建并复扫（见 SCA 报告）；OSV 存在已知 Maven 映射缺口。`THIRD-PARTY-NOTICES.md` 覆盖 jar/npm 依赖与 copyleft 义务提示，但未做法律审查、未逐项列出基础 OS 包；最终 jar 变化后必须重新生成并核对。
