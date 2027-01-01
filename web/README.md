# commonbase-web

commonbase 的前端：Vue 3 + Vite + TypeScript + Element Plus。当前已覆盖系统与权限、调度任务、数据治理（数据源/资产目录/模型与宽表/采集/血缘/质量）、探索分析（数据集/自助探索/多维模型/仪表盘）与数据产品集市（目录/产品/申请审批/授权）页面。

登录使用数据库账号；登录后从 `GET /api/v1/auth/me` 获取角色、权限与菜单树，
左侧菜单完全由 `/me` 的 `menus` 动态生成，页面按钮按 `permissions` 控制。

> **M4 数据策略 UI（2026-12-31）**：数据策略配置页面已在 v1 第二波实现：`/system/data-policies`（`menu:system:data-policies`，V11 追加菜单迁移），支持 USER/ROLE 主体、DATASET/TABLE/COLUMN 资源、QUERY/EXPORT 动作与 DENY/MASK 效果。前端 `npm test`（175 tests）、`type-check`、`build` 与真实浏览器 E2E 通过；V11 迁移附定向集成测试 `DataPolicyMenuMigrationIntegrationTest`，由 Lead 在统一后端验证中执行。ORG_NODE 主体、PREVIEW 动作与行级策略不在本页范围；最终 GA 状态以根 README / 状态文件为准。
>
> **L4 体验与真实浏览器 E2E（v1.0.0 GA，2027-01-01）**：请求默认 30s 超时（长请求显式 120s）、按 `expiresIn` 的会话过期清理、用户菜单键盘可访问性、`VITE_API_BASE_URL` 同源/CORS 说明均已补齐；Playwright 12 个用例（系统 Chrome 159）覆盖登录/429/刷新/退出/多标签/会话过期/数据策略 CRUD+权限/403/竞态/键盘/关键页面冒烟，全部通过。E2E 针对 v1.0.0 GA 最终代码 jar（含 V1–V15 迁移；候选与最终 tag 构建均复核），结果与产物名见发布说明 [docs/releases/v1.0.0.md](../docs/releases/v1.0.0.md)。

## 目录

```text
web/
├── .npmrc                     # 本环境固定使用 npmmirror
├── index.html
├── package.json / package-lock.json
├── vite.config.ts             # 5173、host 0.0.0.0、/api 代理到后端
├── playwright.config.ts       # 真实浏览器 E2E（系统 Chrome/Edge；不自动启动后端/Vite）
├── tsconfig.e2e.json          # E2E 类型检查（已纳入 npm run type-check）
├── e2e/                       # Playwright 用例与 helpers；artifacts/ 被 gitignore
├── tsconfig.json
├── public/favicon.svg
└── src/
    ├── main.ts                # 挂载应用、注册 401 处理
    ├── App.vue
    ├── api/
    │   ├── http.ts            # fetch 封装、Bearer 注入、统一错误、查询串拼装
    │   ├── auth.ts / users.ts / roles.ts / resources.ts / audit.ts / org.ts
    │   ├── dataPolicies.ts    # 数据权限策略（M4）
    │   ├── scheduler.ts       # 调度任务
    │   ├── governance.ts      # 数据源、资产目录、模型/宽表、采集、血缘、质量
    │   ├── analytics.ts       # 数据集、自助探索、Cube、仪表盘
    │   └── market.ts          # 产品、目录、申请审批、授权、交付
    ├── types/                 # api / governance / analytics / market / router 类型
    ├── stores/auth.ts         # 登录状态镜像、/me、权限判断（会话权威见 utils/session.ts）
    ├── router/index.ts        # 路由、登录守卫、菜单权限守卫
    ├── layouts/BasicLayout.vue
    ├── components/            # 侧边菜单、图表、查询设计器、筛选编辑器
    ├── utils/                 # 会话权威（session.ts/expiresAt）、降级持久化（storage.ts）、用户菜单键盘（userMenu.ts）、数据策略（policy.ts）、格式化、反馈、菜单/资源、下载、治理/分析/集市工具
    ├── styles/main.css
    └── views/
        ├── LoginView.vue / DashboardView.vue / NotFoundView.vue
        ├── system/            # 用户、角色、资源、审计、组织架构（预留占位）、数据策略（M4）
        ├── scheduler/         # 调度任务
        ├── governance/        # 数据源、资产目录、模型与宽表、采集、血缘、质量
        ├── analytics/         # 数据集、自助探索、多维模型、仪表盘
        └── market/            # 产品目录、产品管理、申请审批、授权管理
```

## 页面与路由

| 路径 | 说明 | 菜单权限编码 |
|---|---|---|
| `/login` | 数据库账号登录 | 公开 |
| `/dashboard` | 工作台：账号、角色、权限、快捷入口 | 登录即可（菜单来自 `/me`） |
| `/system/users` | 用户列表/搜索/分页/新建/编辑/启停/分配角色/重置密码 | `menu:system:users` |
| `/system/roles` | 角色列表/新建/编辑/启停/分配权限资源（ADMIN 角色不可停用、不提供权限分配，默认拥有全部启用资源） | `menu:system:roles` |
| `/system/resources` | 菜单/按钮/API 权限树，新增/编辑/删除 | `menu:system:resources` |
| `/system/audit` | 审计日志列表与筛选（操作人/动作/日期范围，结束日期含当天 23:59:59.999） | `menu:system:audit` |
| `/system/org-trees` | 组织架构预留占位页，只展示 `available` 与 `trees` | `menu:system:org-trees` |
| `/system/data-policies` | 数据策略配置：USER/ROLE 主体、DATASET/TABLE/COLUMN 资源、QUERY/EXPORT 动作，DENY/MASK；筛选/分页/新建/编辑/删除/启用；遗留不支持行只读提示 | `menu:system:data-policies` |
| `/scheduler/tasks`（`/scheduler` 重定向） | 调度任务管理 | `menu:scheduler:tasks` |
| `/governance/sources`（`/governance` 重定向） | 数据源列表/新增编辑/启停/删除、测试连接、选择 schema 并同步、同步历史 | `menu:governance:sources` |
| `/governance/catalog` | 资产目录、详情、分类分级与分配 | `menu:governance:catalog` |
| `/governance/models` | 逻辑模型/宽表与字段管理 | `menu:governance:models` |
| `/governance/collections` | 数据采集任务与运行记录 | `menu:governance:collections` |
| `/governance/lineage` | 资产级血缘查询与手工边 | `menu:governance:lineage` |
| `/governance/quality` | 质量规则与结果查询 | `menu:governance:quality` |
| `/analytics/datasets`（`/analytics` 重定向） | 数据集与字段管理 | `menu:analytics:datasets` |
| `/analytics/explore` | 自助探索、受控查询与 CSV 导出 | `menu:analytics:explore` |
| `/analytics/cubes` | 多维模型（Cube）定义 | `menu:analytics:cubes` |
| `/analytics/dashboards` | 仪表盘与图表 | `menu:analytics:dashboards` |
| `/market/catalog`（`/market` 重定向） | 数据产品目录与交付入口 | `menu:market:catalog` |
| `/market/products` | 产品管理、版本提交/审核/下架 | `menu:market:products` |
| `/market/applications` | 我的申请与申请审批 | `menu:market:applications` |
| `/market/grants` | 我的授权与授权管理 | `menu:market:grants` |
| 其他 | 404 | 公开 |

补充说明：

- 页面内按钮按 `permissions` 控制（如 `system:*`、`scheduler:*`、`governance:*`、`analytics:*`、`market:*`）。
  权限判断只认 `/me.permissions`：后端对 ADMIN 的“全部启用资源”已包含在 `/me.permissions` 中（禁用资源不会授予），
  前端不再对 ADMIN 做全权限特判，避免前端放行后端已禁用/未授予的能力。
- 分配角色（`system:user:assign-role`）与分配权限资源（`system:role:assign-resource`）按钮同时要求 ADMIN 角色，
  与后端 `@PreAuthorize(... and hasAuthority('ROLE_ADMIN'))` 一致。
- 系统管理用户/角色/资源/审计页面按 `system:user:read`、`system:role:read`、`system:resource:read`、`system:audit:read`
  做读权限门控：无权限时不发起列表请求并展示说明；刷新认证信息获得权限后自动加载。数据策略页面按 `system:policy:read` 门控，
  新建/编辑/删除另需 `system:policy:create` / `system:policy:update` / `system:policy:delete`。
- 菜单与路由权限对齐：路由守卫同时接受原有 `menu:*` 权限码与 `/me.menus` 中可点击叶子菜单的路径；
  管理员给菜单改码或新增同路径菜单后，只要侧边栏能点到该页面即可进入，不会“有菜单进不去”；无权限时回退到第一个可访问页面。
  工作台快捷入口只保留可点击、可访问且对应内置页面的叶子菜单（不含分组/工作台/无路由路径）；没有可见子节点的分组菜单不会渲染为可点击项。
- `/me` 返回 403 时清理会话并回到登录页；业务接口返回 403 时自动刷新 `/me` 权限缓存，仅在角色/权限/菜单确实变化时提示一次。
- 列表/抽屉加载使用请求序号保护（`utils/latestRequest.ts`）：旧响应迟到时不会覆盖新状态或提前结束 loading；
  确认框弹出前先占用行级 busy 锁，防止确认期间重复点击导致并发提交。
- 探索分析筛选：bigint/decimal 等数值筛选值保留字符串交由后端精确转换（不经过 `Number()`），文本筛选保留用户输入的首尾空格。
- 请求超时（L4）：`api/http.ts` 默认 30 秒超时，覆盖 fetch 与响应体读取（`request` 与 `requestBlob` 一致）；`timeoutMs` 可覆盖，显式 `0` 关闭超时。
  导出/大查询/同步/血缘/采集/物化/质量执行等显式使用 `LONG_REQUEST_TIMEOUT_MS`（120 秒）。超时抛出 `status=0`、文案含「请求超时（已等待 …）」的 `HttpError`，
  不清理会话、不触发 401/403 处理；外部 `AbortSignal` 取消保留原始 `AbortError` 语义，401/stale-session 与 M12 请求序号保护不变。
- 会话过期（L4）：登录响应的 `expiresIn`（秒）换算为 `expiresAt` 并随会话持久化；到期时由前端定时器清理内存与两个存储介质、通知 auth store 并以「登录已过期，请重新登录」回到登录页。
  启动/刷新时丢弃已过期持久化会话；到期清理前先检查共享 `localStorage`，其他标签页刚写入的更新且未过期会话会被采纳而不是误清，旧会话定时器在重新登录时被取消/重排。
  无 `expiresAt` 的旧会话不启用前端定时过期，由后端 401 兜底；超过 `setTimeout` 安全上限（约 24.8 天）的到期时间分段等待。
- 用户菜单键盘可访问性（L4）：顶栏用户菜单为原生 `button`（`aria-haspopup="menu"`/`aria-expanded`/`aria-controls`）与 `role="menu"` 菜单项；
  Enter/Space/ArrowDown/ArrowUp 打开并聚焦首个/最后一个可用项，ArrowDown/ArrowUp/Home/End 在菜单项间循环移动（跳过加载中的「刷新认证信息」），
  Escape 关闭并把焦点还给触发器，Tab/焦点移出或点击外部关闭；「刷新认证信息」「退出登录」均可用键盘操作。
- 数据策略（M4）：主体仅支持 `USER`（`sys_user.id` 数字字符串）与 `ROLE`（`sys_role.id` 数字字符串）；资源为 `DATASET`（数据集 UUID）、
  `TABLE`（资产 UUID）、`COLUMN`（治理列稳定 UUID，`sourceColumnId`）；动作仅 `QUERY` / `EXPORT`（后端 `QueryAction` 当前仅这两种）。
  `MASK` 仅允许 `COLUMN` 且 `maskType` 为 `NULL`/`PARTIAL`；`DENY` 不携带 `maskType`。效果优先级 `DENY > MASK > ALLOW`，
  多个 `MASK` 时 `NULL` 强于 `PARTIAL`、同强度按更深资源优先；不拦截重复策略（由后端优先级叠加决定）。
  缺少 `system:user:read` / `system:role:read` / `analytics:dataset:read` / `governance:asset:read` 时，对应选择器降级为手工输入数字 ID / UUID 并提示，
  前端校验主体数字 ID 与资源 UUID 格式，**GA 后端还会校验枚举与引用存在性**：主体类型仅 `USER`/`ROLE`/`ORG_NODE`，其中 USER/ROLE 主体 ID 必须为已存在的数字 ID；
  资源类型仅 `DATASET`/`TABLE`/`COLUMN`，资源 ID 必须为 UUID 且分别存在于 `ana_dataset`/`gov_asset`/`gov_column`；动作仅 `QUERY`/`EXPORT`、效果仅 `DENY`/`MASK`；
  不满足时后端返回 400，页面在表单内展示后端 `message`（不关闭表单）。遗留/不支持行（`ORG_NODE`、`PREVIEW`、非数字主体 ID、非 UUID 资源 ID、非法 `MASK` 组合等）
  只读展示并提示原因，不静默改写或删除；GA 后端会拒绝经 PUT 重写含不支持枚举/格式的遗留行，**遗留行仅支持经 API 删除，UI 不提供清理入口**；
  `ORG_NODE` 与 `PREVIEW` 当前后端无默认 resolver / 执行路径，本页不提供。
- 数据策略菜单由 V11 追加迁移 `V11__data_policy_menu.sql` 在 `menu:system` 下新增 `menu:system:data-policies`（`/system/data-policies`，sortOrder 60）；
  ADMIN 自动拥有全部启用资源，其他角色需在角色管理页同时授予该 MENU 与 `system:policy:*` API 资源。后端无单条 GET 与乐观锁：
  编辑基于列表行快照全量 `PUT`，保存后刷新列表；404 刷新列表，400 校验失败在表单内展示后端 `message`。
- ADMIN 角色由后端特判默认拥有全部启用资源：角色管理页对其禁用启停与「分配权限」按钮并给出提示，
  不提供误导性的逐条授权。
- 审计日期范围按本地日期查询：`from` 取开始日期 00:00:00.000，`to` 取结束日期 23:59:59.999，
  转换为 ISO-8601 UTC（`Z`）后传给后端，结束当天的记录不会丢失。
- 路由守卫先校验登录状态，再确保 `/me` 已加载；无权限的页面会提示并跳转到第一个可访问的菜单页（默认工作台）。
- 任意受保护接口返回 401 时，清理内存会话及两个存储介质中的副本并跳回登录页，保留 `redirect` 参数。
  仅当 401 响应属于当前会话时才会清理；旧会话迟到的 401 不会清掉刚登录的新会话，也不会清掉其他标签页刚写入的新会话。
- `/me` 加载带会话代际校验：退出登录或重新登录后，旧会话在途的 `/me` 响应会被丢弃，
  不会覆盖新会话的用户、菜单与权限。
- 会话唯一权威是 `utils/session.ts` 的内存状态：`http.ts` 与 `auth.ts` 都从这里读取，不再各自读 `localStorage`。
  `localStorage` 只负责持久化；不可写时依次降级到 `sessionStorage`、仅当前页面内存，并通过页面告警明确提示，不伪装成持久化成功。
- 监听 `storage` 事件实现多标签同步：其他标签页替换 token 时采纳新会话并刷新 `/me`；其他标签页退出时本标签页清空状态并回到登录页。
- 不做用户/角色删除（只做启停）。
- 组织架构页的编辑/导入按钮保持禁用，不伪造组织树数据。
- 分页响应统一为 `{ items, total, page, size }`；用户分页参数为 `page`、`size`、`keyword`，
  审计分页参数为 `actor`、`action`、`from`、`to`、`page`、`size`；数据策略分页参数为 `subjectType`、`subjectId`、
  `resourceType`、`resourceId`、`page`、`size`（`size` 1..100）；错误体为 `{ error, message }`。

## 开发（Docker 容器）

Node/npm 只在 `commonbase-dev-node` 容器内执行，项目挂载在 `/workspace`：

```bash
# 安装依赖（仅首次或依赖变更后）
docker exec commonbase-dev-node sh -lc 'cd /workspace/web && npm ci'

# 启动 Vite dev server（容器内 0.0.0.0:5173，宿主机映射 127.0.0.1:15173）
docker exec -it commonbase-dev-node sh -lc 'cd /workspace/web && npm run dev'

# 类型检查 + 生产构建（输出 web/dist）
docker exec commonbase-dev-node sh -lc 'cd /workspace/web && npm run build'

# 单元测试（Vitest）
docker exec commonbase-dev-node sh -lc 'cd /workspace/web && npm test'

# 预览构建产物（使用 5173 端口，宿主机同样经 15173 访问；先停掉 dev server）
docker exec -it commonbase-dev-node sh -lc 'cd /workspace/web && npm run preview'
```

浏览器访问 <http://127.0.0.1:15173>。

### 真实浏览器 E2E（Playwright）

E2E 使用宿主 Chrome/Edge 运行（不下载 Playwright 自带浏览器），Playwright **不会**自动启动后端或 Vite；
运行前需自行准备以下环境（E2E 会创建用户、角色、资产与数据策略，并向专用库直插遗留测试行；默认只允许本地地址）：

1. **后端**：v1 GA 最终 jar（由 Lead 统一构建，含全部迁移与 `/actuator/info` 版本信息；最终 run 的 sha256/commit 记录在产物 `backend-info.txt`），`dev` profile，指向**专用库**（如 `commonbase_v1_e2e`），宿主映射端口 `18080`。
   不要使用开发库 `commonbase`，不要复用其他人的后端进程。
2. **Vite**：`commonbase-dev-node` 容器内 `npm run dev`（容器 5173 → 宿主 15173），`/api` 代理到 `http://maven:18080`。
3. **宿主 Node** 与系统 Chrome/Edge（默认探测 `C:\Program Files\Google\Chrome\Application\chrome.exe` 等；可用 `E2E_CHROME_PATH` 覆盖）。

```powershell
# 1) 专用空库（仅首次；E2E 结束后可整库删除）
docker exec commonbase-dev-postgres psql -U commonbase -d postgres `
  -c "CREATE DATABASE commonbase_v1_e2e OWNER commonbase" `
  -c "COMMENT ON DATABASE commonbase_v1_e2e IS 'Dedicated v1 browser E2E database (disposable)'"

# 2) 启动最终 jar（maven 容器；dev profile + 专用库；日志在 /tmp/e2e-backend.log）
docker cp <最终jar路径> commonbase-dev-maven:/tmp/e2e-backend.jar
docker exec -d -e SPRING_PROFILES_ACTIVE=dev `
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/commonbase_v1_e2e `
  -e SPRING_DATASOURCE_USERNAME=commonbase -e SPRING_DATASOURCE_PASSWORD=commonbase_dev `
  commonbase-dev-maven sh -lc 'exec java -jar /tmp/e2e-backend.jar > /tmp/e2e-backend.log 2>&1'

# 3) 启动 Vite（node 容器；日志在 /tmp/e2e-vite.log）
docker exec -d commonbase-dev-node sh -lc 'cd /workspace/web && exec node node_modules/vite/bin/vite.js > /tmp/e2e-vite.log 2>&1'

# 4) 宿主运行 E2E（在 web/ 下；产物写到指定目录）
$env:E2E_ARTIFACT_DIR = '<path-to-artifacts>\commonbase-v1-browser-e2e-final'
node node_modules/@playwright/test/cli.js test
# 也可用 npm run e2e / npm run e2e:headed（部分环境 PowerShell 拦截 npm.ps1，此时用 node CLI 或 npm.cmd）
```

E2E 环境变量（均作用于宿主 Playwright 进程）：

| 变量 | 默认值 | 说明 |
|---|---|---|
| `E2E_BASE_URL` | `http://127.0.0.1:15173` | 前端地址；仅允许 loopback，非本地地址会被配置拒绝（见下） |
| `E2E_BACKEND_URL` | `http://127.0.0.1:18080` | 后端直连地址；仅用于采集 `/actuator/info` 版本证据并写入 `run-info.json` |
| `E2E_ADMIN_USERNAME` / `E2E_ADMIN_PASSWORD` | `admin` / `admin-dev-password` | 本地 `application-dev.yml` 的引导账号；仅本地使用，其他环境请显式覆盖 |
| `E2E_CHROME_PATH` | 自动探测系统 Chrome/Edge | 浏览器可执行文件路径 |
| `E2E_ARTIFACT_DIR` | `web/e2e/artifacts` | 截图、JSON 报告与失败 trace 的输出目录 |
| `E2E_HEADED` | 未设置（headless） | 设为 `1` 显示浏览器；或使用 `npm run e2e:headed` |
| `E2E_ALLOW_NON_LOCAL` | 未设置 | 仅用于显式放行非本地地址；E2E 会创建/删除数据，**不建议**针对共享环境开启 |
| `E2E_DB_NAME` | `commonbase_v1_e2e` | 遗留行 SQL 夹具与数据库对齐校验所用的库名；必须与后端数据源库一致 |
| `E2E_PSQL_CONTAINER` | `commonbase-dev-postgres` | 执行 `psql` 的专用 Postgres 容器（经宿主 `docker exec`） |
| `E2E_PSQL_USER` | `commonbase` | `psql -U` 用户（容器内本地连接，无需密码） |

测试数据与产物：

- 每次运行生成唯一 runId，通过管理员 API 创建 `e2e_reader_*`（只读）、`e2e_editor_*`（可 CRUD 但无任何关联读权限）、
  两个真实 `LOGICAL_MODEL` 资产（`POST /api/v1/governance/models`，作为 TABLE 策略资源；`paginationAssetId` 与 `crudAssetId` 隔离分页与 CRUD 数据）
  与 25 条分页策略（USER 真实用户 + TABLE 真实资产）。
- 1 条“遗留只读”策略（`ORG_NODE` + `PREVIEW` + 非 UUID 资源）**不再能经 API 创建**（GA 后端会拒绝），改为通过
  `docker exec <容器> psql -U <用户> -d <库>` 直接写入专用库；运行前会先校验目标库存在管理员账号与 `data_permission_policy` 表，避免写错库。
  `afterAll` 删除本 run 创建的数据策略与资产、停用测试用户/角色；遗留行优先由管理员 API 删除，失败再按 id 执行 SQL 删除；不触碰其他数据。专用库可整体丢弃。
- **GA 策略引用校验覆盖**：新建用例先用不存在的 DATASET UUID 提交，断言后端返回 400 `resource DATASET <uuid> does not exist`
  且错误在表单内展示（表单不关闭、可修正）；随后切换资源类型为 TABLE、手输真实资产 UUID，再验证快速双击只发一次 POST 并创建成功。
- 用例覆盖：登录错误密码 401 与连续失败 429 限流、正确登录 + 刷新保持、定时会话过期与启动时过期、多标签登出同步与 token 替换后身份同步（H8）、
  数据策略引用校验错误可见/手输 ID 新建/双击保存仅一次 POST/编辑动作与启用/删除/SQL 遗留只读行/快速翻页竞态/只读账号无操作按钮/撤销读权限后真实 403 自动刷新 `/me`、
  用户菜单键盘导航与键盘刷新/退出、22 个关键页面冒烟（无控制台错误）、退出登录。
- 产物：`screenshots/*.png`（关键状态 + 22 张冒烟）、`playwright-report.json`、`playwright-output/`（仅失败时保留 trace/截图）、`run-info.json`（本次 runId、真实资产 ID、SQL 遗留行 ID 与插入方式，以及后端 `/actuator/info` 的 commit/version 采集结果）。
  运行日志可由调用方重定向到 `<E2E_ARTIFACT_DIR>/logs/`。
- **GA 后端校验与夹具注意**：GA 后端对数据策略创建/更新启用了引用与枚举校验——USER/ROLE 主体必须存在；DATASET/TABLE/COLUMN 资源必须分别为
  已存在的 `ana_dataset`/`gov_asset`/`gov_column` 记录且为 UUID；动作仅 QUERY/EXPORT；未知 subjectType/resourceType 会被拒绝。
  因此合法策略必须使用真实 user/role/资产（本 spec 使用真实用户与 LOGICAL_MODEL 资产），**不要改回随机 UUID 经 API 造数**；遗留行只能直接 SQL 插入。
  SQL 夹具需要宿主可用的 `docker` 与专用 Postgres 容器；如容器/库名不同请设置 `E2E_PSQL_CONTAINER` / `E2E_DB_NAME` / `E2E_PSQL_USER`。

### npm registry

本环境默认的 `registry.npmjs.org` 不可靠（易超时），`web/.npmrc` 固定了
`registry=https://registry.npmmirror.com/`，`package-lock.json` 即按 npmmirror 生成。
在 CI 中于 `web/` 执行 `npm ci` 会自动读取该 `.npmrc`；如果 CI 所在网络只能访问官方源，
可先 `npm config set registry https://registry.npmjs.org/` 再重新生成 lockfile。

## 接口与代理

- 登录：`POST /api/v1/auth/login`，JSON `{ "username": "…", "password": "…" }`，
  返回 `{ token, tokenType, expiresIn, username }`。
- 当前用户：`GET /api/v1/auth/me`，请求头 `Authorization: Bearer <token>`，返回
  `{ id, username, displayName, enabled, roles, permissions, menus }`，`menus` 为菜单树。
- 会话由 `utils/session.ts` 的内存状态作为唯一权威；持久化使用 `commonbase.auth.session` 键
  （JSON 含 `token`、`tokenType`、`username`，以及登录响应 `expiresIn` 换算出的可选 `expiresAt`）。`localStorage` 正常时写入 localStorage；不可写时降级
  sessionStorage；两者都不可用时仅当前页面内存有效并明确告警。
- 开发期 Vite 将 `/api` 代理到 `http://maven:18080`（compose 网络内的后端服务）。
- 开发环境引导账号见 `docs/development/environments.md`（仅本地开发使用）。

### 可覆盖环境变量

| 变量 | 默认值 | 说明 |
|---|---|---|
| `VITE_API_PROXY_TARGET` | `http://maven:18080` | Vite dev server 的 `/api` 代理目标 |
| `VITE_API_BASE_URL` | `/api/v1` | 前端请求的 API 前缀；**必须同源**或由同源反向代理提供 |

> **`VITE_API_BASE_URL` 与 CORS（重要）**：后端**未启用 CORS**，不会为跨域请求返回 `Access-Control-Allow-Origin`。
> `VITE_API_BASE_URL` 只能使用同源相对路径（默认 `/api/v1`）或经由同源反向代理暴露的地址；若设置为跨域绝对地址
> （例如 `https://api.example.com/api/v1`），浏览器会因 CORS 拦截所有 API 请求。生产部署应由反向代理（Nginx 等）在**同源**
> 路径（如 `/api`）转发到后端，见仓库根 README 的部署说明；不要把跨域绝对地址写入 `VITE_API_BASE_URL`。

仓库根 `.gitignore` 忽略 `.env` / `.env.*`，如需本地覆盖可在 `web/.env.local` 中设置，
或通过容器环境传入，例如：

```bash
docker exec -it -e VITE_API_PROXY_TARGET=http://host.docker.internal:18080 \
  commonbase-dev-node sh -lc 'cd /workspace/web && npm run dev'
```

## 构建验收

```bash
docker exec commonbase-dev-node sh -lc 'cd /workspace/web && npm ci && npm run build'
```

`npm run build` 执行 `vue-tsc --noEmit && tsc --noEmit -p tsconfig.node.json && vite build`，
不需要后端服务在线，也不依赖 compose 服务名；`maven:18080` 只在开发模式代理时使用。

`npm test` 使用 Vitest（当前 11 个测试文件 / 175 个测试，覆盖会话持久化/降级/定时过期/启动清理/防误清新会话、HTTP 401/403 处理、默认与长请求超时/取消/响应体超时、
auth store 多标签同步与登录 redirect/错误文案、筛选值精度与文本空格保留、请求序号保护、动态菜单/路由权限对齐与快捷入口、ADMIN 权限与角色门控、
数据策略表单校验/遗留行判定/API 对接、用户菜单键盘导航等）。
为避免 jsdom/happy-dom 在当前容器中启动超时，测试使用 Node 环境与真实语义的 storage/window 替身（见 `vitest.config.ts`、`src/test/browserShim.ts`），
不包含真实浏览器渲染；真实浏览器 E2E 见上文「真实浏览器 E2E（Playwright）」。

## 暂不包含

- 组织节点（`ORG_NODE`）主体策略、`PREVIEW` 动作与行级数据策略（后端当前无默认主体 resolver / 执行路径；数据策略页仅支持 USER+ROLE 与 QUERY/EXPORT）
- 组织树维护/导入（仅预留入口与 SPI，编辑/导入按钮禁用）
- 用户/角色删除（通过 `enabled=false` 停用）
- 注册、找回密码、refresh token、记住我
- Pinia、i18n、ESLint/Prettier（后续按需引入）；跨浏览器 E2E 矩阵（Firefox/WebKit）与 Playwright 自带浏览器下载（当前 E2E 使用系统 Chrome/Edge）
- 生产环境反向代理配置（由部署环境负责同源 `/api` 转发）
