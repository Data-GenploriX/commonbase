# Phase 5：计算引擎

> **v1 收尾/GA 验证状态（2027-01-01，v1.0.0 GA 已达成）**：Spark 2/3+/4 词法模式、Spark raw string 拒绝、MySQL `DESCRIBE` 收紧、驱动异常消息泛化、`QueryService` 并发修复与全局 `DriverManager` 登录超时移除依据最终代码实现整理，已通过第一波 clean verify（557 tests）、Boot 4.1.4 升级后 clean verify（558 tests）、**第二波 clean verify（684 tests，均 0 failures/errors/skipped，含数据库集成测试）**与最终 clean verify **770 tests / 0 failures / 0 errors / 6 skipped**（6 skipped 为 opt-in 真实验收，单独运行全 PASS）。第二波 M15 已交付外部 JDBC 驱动加载（默认构建不打包驱动）；**GA 收尾已在真实 Spark 2.4.8、Spark 3.4.4、Hive 4.0.1、Impala 4.5.3 完成 M15 真实驱动加载与查询/元数据/guard 验收 PASS**，并实现 Spark 2 metadata 回退（`SparkMetadataConnector`：`SHOW TABLES IN` + `DESCRIBE [TABLE|FORMATTED]`；`nullable=null`、不报分区列、索引为空；`SparkMetadataFallbackTest` 4/4 + `RealBigDataEnvironmentTest` 1/1）。限制：Spark 3.5/4、Kerberos/SSL、非 default schema 未测；Spark2 必须 Hive JDBC 1.2.1；Spark3.4 服务端接受 nested/raw 而 H7 guard 保守拒绝；Impala 驱动由部署方自备并确认许可。**GA 收尾**：CSV 公式注入中和已扩展到前导空白/控制字符后的 `=`/`+`/`-`/`@`（`CsvFormatTest` 5/5，包含在最终 clean verify）；MASK 的 filter/sort 推断边界与非基础 JDBC 类型导出保真度限制已明确，详见下文。SCA 复扫与许可一致通过；浏览器 E2E 12/12；发布由 tag `v1.0.0` 的 release workflow 执行。外部驱动部署与配置见 [external-jdbc-drivers.md](../development/external-jdbc-drivers.md)；单节点生产部署与版本追溯见 [deployment.md](../development/deployment.md)。

## 目标与边界

`commonbase-engine` 提供本地查询执行、结果流、超时/取消、CSV 导出、列级权限校验与脱敏钩子。Phase 5 是内部能力库，不暴露任意 SQL 的 REST 接口、不做自助探索/仪表盘（Phase 6）、不做 engine-worker/集群（Phase 9，尚未开工；v1 仅单节点单实例，不要启动多实例）。

## 已冻结的范围

- 5A 先做引擎内核 + PostgreSQL/MySQL。
- 5B 接 Hive、Spark Thrift、Impala 查询/元数据适配器。
- **HBase、Phoenix 和列式数据库不在 v1，后续评估**（本轮只修文档、不实现）；Kylin 等旧 REST 引擎不做。
- 导出先做 CSV，XLSX 后补。
- Hive/Spark/Impala 的 JDBC 驱动不打包进默认构建；适配器按 JDBC URL 经 `DriverManager` 工作。**M15 外部驱动加载已交付**（`e5e9191`；详见下文 5C 与 [`external-jdbc-drivers.md`](../development/external-jdbc-drivers.md)）：默认禁用，配置目录 + 硬编码白名单 + 每家族隔离类加载 + `DriverShim` + 启动诊断；默认 warn-only，可 `fail-fast=true`。自动化验证使用动态 stub jar，不要求 CI 起真实大数据集群；**GA 收尾已用真实驱动在 Spark 2.4.8、Spark 3.4.4、Hive 4.0.1、Impala 4.5.3 验收通过**（CREATE/INSERT/SELECT/SHOW/guard/元数据/DROP）；默认构建仍不打包重型驱动，Spark 3.5/4、认证/SSL、非 default schema 等限制见上。
- 数据库建表/建列继续遵守注释规则；本阶段不新增迁移（V5 已包含所需数据源/资产表）。

## 模块与依赖

- `commonbase-engine` 依赖 `commonbase-governance`、`commonbase-system`、Spring JDBC。
- `commonbase-governance` 增加内部连接解析接口（建议 `governance.source.DataSourceConnectionResolver` + `DataSourceConnection`），返回：
  - sourceId、code、sourceType、jdbcUrl、username、解密后的 password
  - 该接口只给服务端内部使用，不暴露 REST、不返回给浏览器或日志。
- 引擎不直接读写 `gov_*` 表；通过 governance 公开 API 获取连接描述。
- 引擎不承载业务指标/维度语义；Phase 6 analytics 负责 SQL 构建和列绑定。

## 内部查询 API（引擎模块）

建议在 `commonbase-engine` 提供 `QueryService`（业务模块使用的入口）和底层 `QueryEngine` SPI：

- `QueryRequest`：
  - `dataSourceId`
  - `sql`
  - 位置参数列表（预编译参数）
  - `timeoutSeconds`（可空，使用默认值）
  - `maxRows`（可空）
  - `List<QueryColumnBinding> columnBindings`
- `QueryColumnBinding`：
  - `columnId`（Phase 4 稳定列 UUID）
  - `outputName`（查询结果列名；可为空表示仅在 SQL 中被引用）
  - `resourcePath`（Phase 2 `ResourceRef` 路径，如 TABLE → COLUMN；由 Phase 6 analytics 构建）
- `QueryAction`：`QUERY`、`EXPORT`。
- `QuerySecurityContext`：username、action、可选请求上下文。
- `QueryHandle`：
  - `queryId()`
  - `awaitResult()`/`result()` 获取 `QueryResult`
  - `cancel()`：取消底层语句/执行
  - `close()`：释放连接和结果集
- `QueryResult`：
  - `List<ResultColumn>`（name、typeName、JDBC type，必要时标记 masked）
  - `RowStream`（逐行读取、自动/显式关闭）
- `QueryEngine` SPI（内部适配器接口）：
  - `sourceType()`、`EngineCapabilities`
  - 执行 SQL + 参数、返回结果流；不执行 DDL/DML
- `QueryService`（Phase 6 使用入口）：
  - `QueryHandle execute(QueryRequest, QuerySecurityContext, AuditContext)`
  - `void exportCsv(QueryRequest, QuerySecurityContext, AuditContext, OutputStream)`
  - 负责连接解析、权限校验、审计、掩码包装和适配器分派。

## 执行语义

- 只允许查询类语句（至少 `SELECT`、`WITH`、`SHOW`、`DESCRIBE`、`EXPLAIN`；按适配器能力声明）；禁止 `INSERT/UPDATE/DELETE/DDL` 和多语句。
- `SHOW` 保留独立语法豁免（如 `SHOW CREATE TABLE` 需要 `CREATE` 关键字，且没有 DML 执行路径），仍拒绝分号后的多语句；`DESCRIBE` 不再整体豁免：仅接受表结构检查，拒绝 `ANALYZE`、DML/DDL 关键字以及 `SELECT`/`WITH`/`VALUES`/`EXPLAIN` 等查询起始词（MySQL 上 `DESCRIBE ANALYZE ...` 会实际执行语句，`DESCRIBE SELECT ...` 不再接受）。
- SQL 只读校验按目标方言词法进行（`SqlDialect`）：
  - PostgreSQL：普通字符串不把反斜杠当转义（仅 `E'...'` 转义串）、支持 dollar-quote 与嵌套块注释、`--` 始终为注释；
  - MySQL：`--` 后必须空白才是注释、`#` 为注释、块注释不嵌套、反斜杠转义按开启/关闭两种模式都校验（兼容 `NO_BACKSLASH_ESCAPES`）；
  - **Spark**：必须兼容 Spark 2；同时校验 Spark 2 非嵌套块注释与 Spark 3+/4 ANSI 嵌套块注释，并校验默认与遗留 `spark.sql.parser.escapedStringLiterals` 两种字符串转义模式（共 4 种词法组合）；只有所有模式都解析为同一只读语句类型才放行，不同模式解析为不同语句类型时拒绝。Spark raw string literal（`r'...'`/`R"..."`）不按普通反斜杠字符串词法处理，只读校验不支持，**显式拒绝**；
  - Hive/Impala：反斜杠字符串与非嵌套注释；
  - 可执行注释 `/*!...*/`、`/*M!...*/` 一律拒绝。禁止 DML/DDL 关键字出现在字符串/引号标识符/注释之外（含数据修改 CTE、`EXPLAIN ANALYZE` 写入、`SELECT ... INTO`）。
- SQL 使用 JDBC 预编译参数，不拼接用户参数；位置参数列表允许 `null` 元素，绑定为 SQL NULL。
- 连接超时、查询超时、最大行数和 fetchSize 有默认值且可配置；Adapter 负责 `Statement.setQueryTimeout`（仅在驱动明确声明不支持时容忍），引擎另有 watchdog 在 `timeoutSeconds` 到期时调用 `Statement.cancel()` 并按 `TIMEOUT` 失败（覆盖 `executeQuery` 阻塞与未消费的结果流）；行数上限由行流强制，`RowStream.truncated()` 与审计 detail 的 `truncated` 标记是否因 `maxRows` 截断。
- 登录/连接超时：引擎**不再修改 JVM 全局 `DriverManager` 登录超时**（v1 硬化移除了 `setLoginTimeout` 及其恢复逻辑，避免查询超时泄漏或覆盖到无关连接）。PostgreSQL/MySQL 通过 JDBC URL 追加缺失的 `connectTimeout`/`socketTimeout` 默认值；Hive/Spark/Impala 的连接超时由部署方通过驱动 URL/属性或驱动自身配置保证，不再依赖进程级登录超时；查询执行仍由 watchdog 约束。可选语句设置仅在驱动明确报告不支持时容忍（`SQLFeatureNotSupportedException`、SQLState `0A000` 或消息包含 `not supported`），其他失败仍抛出。
- 只读兜底不可被吞：PostgreSQL 的 `setReadOnly(true)`、`setAutoCommit(false)` 与显式 `SET TRANSACTION READ ONLY` 任一失败都使查询失败；MySQL 的 `setReadOnly(true)` 失败也使查询失败；Hive/Spark/Impala 仅在驱动明确声明该可选特性不支持时容忍（`SQLFeatureNotSupportedException`、SQLState `0A000` 或消息包含 `not supported`），其他错误仍失败（这些引擎没有可移植的只读会话开关，SQL 校验是权威保护）。
- `cancel()` 调用 `Statement.cancel()` 并释放资源；异常时不得泄漏连接。
- 结果流按行读取，不得默认一次性把所有行装进内存；行流耗尽、失败、取消或 `close()` 均释放 ResultSet/Statement/Connection。
- `QueryHandle.awaitResult()` 支持多次/并发调用：只构建并发布一个带脱敏/审计包装的 `QueryResult`，并发调用共享同一 wrapper；竞争失败者不得关闭共享结果流；仅当结果尚未发布时才执行失败收尾，`finished` CAS 保证成功/失败审计最多记录一次。结果流仍为单消费者，由持有者关闭。
- `QueryException` 顶层消息**不再拼接驱动原始消息**：只包含泛化类别（如 `query execution failed`）、驱动异常类名与可选 SQLState；密码、绑定参数值以及驱动消息中的 SQL/数据值均不会出现在顶层消息、审计或日志中。原始驱动异常只作为 cause 挂载，cause 链仅保留异常类名；原始消息仅在本地用于超时/缺驱动等分类，不对外暴露。
- 不提供任意 SQL 的 REST 接口；Phase 6 由 analytics 提供受控业务查询。
- 不缓存查询结果；Phase 2 `policyVersion` 留给后续缓存/权限版本设计。

## 列级权限与脱敏

- 执行前对 `QueryColumnBinding` 调用 Phase 2 `PermissionEvaluator`（action 为 QUERY 或 EXPORT）：
  - `DENY`：拒绝执行，返回/抛出列访问拒绝异常；写审计 `POLICY_DENY`；
  - `MASK`：允许查询，在结果流/CSV 导出中应用脱敏；写审计 `POLICY_MASK`；
  - `ALLOW`：正常返回。
- 被 `DENY` 的列不得出现在结果中，也不得通过导出绕过。
- MASK 与结果列匹配：对每个被脱敏的 output label，先匹配全部精确同名结果列，再匹配全部大小写不敏感同名结果列（并集）；同名/仅大小写不同的多列全部脱敏，绝不只脱第一列；同一列命中多个掩码时取最强（`NULL` > `PARTIAL`）；掩码 label 在结果中找不到任何列时 fail-closed 抛 `MASKING_FAILED`。查询与 CSV 共用同一 `MaskPlan`。
- `MASK` + `outputName=null`（列仅在 SQL 中过滤/关联、不出现在结果）：语义明确——策略仍被评估并写 `POLICY_MASK`（`maskedBindings` 计数），但结果中无值可脱敏（不计入 `maskedColumns`）；`DENY` 仍拒绝整个查询。
- **MASK 的 filter/sort 推断边界（已接受设计边界，不宣称抗推断）**：MASK 仅对结果流/CSV 中的输出值脱敏；筛选和排序谓词仍对数据源原始列求值。analytics 对只用于筛选/排序的字段仍生成 `outputName=null` 的 `QueryColumnBinding`，引擎会评估策略（`MASK` 通过并写 `POLICY_MASK`，`DENY` 拒绝）。因此拥有查询权限的用户可以对 MASK 字段构造等值/范围/排序/分页条件，结合返回行数、排序或分页结果等 oracle 推断被脱敏原值；`outputName=null` 本身不返回值，但查询结果仍受原始列影响。v1 不重写谓词、不对谓词应用掩码、不提供查询限制/差分隐私，需要更强保护时应配置 DENY 或限制查询权限/不暴露该字段；本边界同样适用于数据集查询/导出、模板、Cube 与集市交付（复用同一查询/策略链路）。
- 默认脱敏策略：
  - `NULL`：返回 null；
  - `PARTIAL`：字符串保留首尾各 1 位，中间用 `*`；数字转字符串保留首尾各 1 位，中间用 `*`；空值保持空；长度不足时全部用 `*`。
  - 预留可替换的 masking strategy；不支持的 MaskType 应显式失败，不静默放行。
- 引擎只按 analytics 传入的 bindings 检查；Phase 6 必须为所有涉及治理列的查询构建完整 bindings，并做端到端测试。
- 不强制行级权限；Phase 2 行级只保留接口。

## CSV 导出

- 仅支持 CSV 流式导出（UTF-8，带表头）。
- 导出使用 `EXPORT` action 做权限校验，应用与查询相同的 MASK。
- 防电子表格公式注入：表头与单元格值在跳过前导空白（空格、Tab、换行等）与控制字符后，若首个有效字符为 `=`、`+`、`-`、`@`，先在原始值前加单引号前缀，再做 RFC 4180 转义；如 `=SUM(A1)` → `'=SUM(A1)`、`\t=1+1` → `'\t=1+1`，仍为合法 CSV。GA 收尾已将前导空白/控制字符场景纳入 `CsvFormat`/`CsvFormatTest`，定向单测 5/5 通过，并包含在最终 clean verify 中。
- **非基础 JDBC 类型导出保真度限制（已知边界）**：`CsvFormat.format` 仅对 `BigDecimal` 保留 plain 字符串、对 `byte[]` 转 Base64，其余值使用 `String.valueOf`；时间/时区（`Timestamp`/`Date`/`Time`/`OffsetDateTime` 等）、JSON/数组/枚举/几何/LOB 等非基础 JDBC 类型的文本表示取决于驱动，可能与数据库原生文本/精度不一致或丢失时区/格式。v1 不保证逐类型保真，导出前应在数据集字段类型/数据源层规避，未做逐类型专项验收。
- 不落临时文件，不接异步下载中心/通知/WebSocket。
- 导出写 `AuditService`，detail 只写数据源、列数量、行数、mask 列数、是否截断等摘要，不写敏感值/SQL 参数。
- XLSX 后续补。

## 引擎适配器

### 5A

- `JdbcQueryEngine` 基类：连接、预编译、超时、取消、结果流、资源关闭。
- `PostgreSQLQueryEngine`、`MySQLQueryEngine`：复用 JDBC 基础，按 sourceType 分派；连接超时/查询超时默认值。
- 能力声明必须与实现一致：PostgreSQL/MySQL 声明 `parameterBinding/streaming/cancellation/queryTimeout=true`；Hive/Spark/Impala 声明 `parameterBinding=true`、`streaming=false`、`cancellation=false`（驱动可能整包缓冲/忽略 `Statement.cancel()`，fetchSize 与 cancel 仅尽力而为）、`queryTimeout=true`（watchdog 兜底）。`Statement.setMaxRows` 不再依赖，行数上限由行流强制以便准确标记截断。
- 真实集成测试使用 PostgreSQL 测试库/测试 schema；MySQL 用方言/单元测试覆盖。

### 5B

- `HiveQueryEngine`、`SparkQueryEngine`（Spark Thrift JDBC）、`ImpalaQueryEngine`：
  - JDBC URL：Hive/Spark `jdbc:hive2://`，Impala `jdbc:impala://`；
  - 驱动由部署环境提供；M15 外部驱动加载器按配置目录与白名单加载/注册（默认禁用；见 5C 与 `docs/development/external-jdbc-drivers.md`）；默认构建不打包驱动；**真实 Spark2.4.8/3.4.4、Hive4.0.1、Impala4.5.3 已验收**（驱动版本见 [external-jdbc-drivers.md](../development/external-jdbc-drivers.md)）；
  - **Spark 必须兼容 Spark 2**；`SqlDialect.SPARK` 按 Spark 2 非嵌套 / Spark 3+、4 嵌套块注释 × 默认/遗留 `escapedStringLiterals` 共 4 种词法模式校验，仅当所有模式都解析为同一只读语句类型才放行；raw string literal（`r'...'`/`R"..."`）显式拒绝。当前实现已通过第一波（557 tests）、Boot 4.1.4 升级后（558 tests）与第二波（684 tests）clean verify，并已在**真实 Spark 2.4.8**（Hive JDBC 1.2.1 + Hadoop 2.7.3）验收 CREATE/INSERT/SELECT/SHOW/guard/元数据/DROP。真实服务端行为：Spark 2.4.8 拒绝 nested-comment/raw-string；Spark 3.4.4 服务端接受二者，但共享 Spark2/3 的 H7 guard 保守拒绝（并拒绝 DDL/多语句）。**限制**：Spark 3.5/4、Kerberos/SSL、非 default schema 未测；
  - 只实现查询执行，不把大数据 SDK 类型泄漏给业务层；
  - 通过统一 `QueryEngine` SPI 注册。
- 同步给 `commonbase-governance` 增加：
  - `HiveMetadataConnector`、`SparkMetadataConnector`、`ImpalaMetadataConnector` 和对应 dialect；**Spark2 metadata 回退**：Spark 2.4.8 Thrift Server 的 `DatabaseMetaData.getTables/getColumns` 返回空，`SparkMetadataConnector` 保留 Spark3/Hive 既有 JDBC 路径，仅在 JDBC 返回空表/无列时回退 `SHOW TABLES IN` + `DESCRIBE [TABLE|FORMATTED]`（`nullable=null`、不报分区列、索引为空、不伪造主键/索引）；Spark3/Hive 路径不变；
  - sourceType：`HIVE`、`SPARK`、`IMPALA`；
  - 复用 Phase 4 `AbstractJdbcMetadataConnector`、`JdbcDialect`；
  - 能力按方言声明（表/列/注释支持；不支持的索引/主键返回空）。
- HBase/Phoenix/列式数据库不在 v1（后续评估）；Kylin 不做。

### 5C 外部驱动加载（M15）

- 配置：`commonbase.engine.external-drivers.directory`（环境变量 `COMMONBASE_ENGINE_EXTERNAL_DRIVERS_DIRECTORY`）默认空/禁用；`fail-fast`（`COMMONBASE_ENGINE_EXTERNAL_DRIVERS_FAIL_FAST`）默认 false（warn-only），true 时目录/加载错误使启动失败；“未安装某可选驱动”与空目录不算错误。
- 文件边界：只读取配置目录的直接子文件普通 `.jar`；不递归、不扫描嵌套 jar、拒绝符号链接/越界路径/非普通文件/损坏 jar；jar 数量上限 32、单 jar 上限 256 MiB、总量上限 512 MiB；不联网下载、不热更新，修改后需重启。
- 白名单：HIVE/SPARK → `org.apache.hive.jdbc.HiveDriver`（共用 Hive/Spark 家族与类加载器）；IMPALA → `com.cloudera.impala.jdbc.Driver`（优先），兼容旧 `com.cloudera.impala.jdbc41.Driver`；不按配置/请求/URL 加载任意类，不使用 `META-INF/services/java.sql.Driver` 自动发现；同家族出现多个允许类/重复驱动判 `AMBIGUOUS` 不加载。
- 隔离：每个驱动家族独立 `URLClassLoader`（parent=JDK platform class loader），驱动依赖需随目录自包含；通过应用 classpath 可见的 `ExternalDriverShim` 包装并注册到 `DriverManager`；查询引擎与治理元数据连接器经同一 `DriverManager` 使用；关闭时 deregister 并关闭类加载器。
- 诊断：`ExternalDriverStartupReporter` 在启动时输出目录状态（OK/EMPTY/INVALID）与每家族 LOADED/NOT_FOUND/FAILED/AMBIGUOUS/SKIPPED；日志只含目录显示名、jar 名、允许类名、版本与脱敏原因，不含完整绝对路径、驱动原始异常消息或凭据。
- 安全边界：驱动目录只能由管理员/root 写入；能写目录的人可在应用 JVM 内执行代码；不放宽既有 JDBC URL/凭据/只读/权限/脱敏/审计规则；查询期缺驱动仍返回 `DRIVER_UNAVAILABLE`。
- 验证：动态生成 stub jar 覆盖发现/隔离加载/注册/拒绝非白名单/损坏/越界/上限/诊断/fail-fast、真实 `JdbcQueryHandle` 查询链路与治理元数据连接器链路；不引入真实驱动二进制或构建依赖。**GA 收尾真实环境验收（PASS）**：生产 `ExternalJdbcDriverLoader` 加载真实驱动，Spark 2.4.8（Hive JDBC 1.2.1 + Hadoop 2.7.3）、Spark 3.4.4（Hive JDBC 2.3.9；3.1.3 交叉）、Hive 4.0.1（JDBC 4.0.1）、Impala 4.5.3（Cloudera JDBC 2.6.33.1062）均完成 CREATE（带注释）/INSERT/SELECT/SHOW/guard/元数据/DROP；Spark2 metadata 回退 `SparkMetadataFallbackTest` 4/4 + `RealBigDataEnvironmentTest` 1/1（定向 5 tests 0/0/0，environments executed=4）。**未覆盖**：Kerberos/SSL/权限受限用户、非 default schema、Spark 3.5/4、真实超时/取消专项；Impala 驱动由部署方自备并确认许可；HBase/Phoenix 仅文档说明，无驱动加载实现。详见 [`external-jdbc-drivers.md`](../development/external-jdbc-drivers.md)。

## 审计

使用现有 `AuditService.record(AuditEvent)`：

- `QUERY`：查询成功/失败；
- `EXPORT`：CSV 导出成功/失败；
- `POLICY_DENY`：查询/导出因列权限被拒；
- `POLICY_MASK`：查询/导出应用脱敏。

`resourceType` 可为 `data_source`；`resourceId` 为数据源 id/code；detail 不放 SQL 参数、密码、结果数据或敏感值。

- 审计 actor 始终等于 `QuerySecurityContext.username()`（与列权限主体一致），忽略 `AuditContext.actor` 的不一致值，仅沿用其 ip/requestId；`QueryHandle.close()`/最终化审计失败只记日志不外抛。

## 验收与测试

- 226 个既有 Phase 2/3/4 测试继续通过；
- 真实 PostgreSQL 查询：成功读取结果流、参数绑定、多行、空结果、列元数据；
- 超时取消、显式 cancel、异常资源关闭测试；
- 列级权限：DENY 拒绝、MASK NULL/PARTIAL、无权限/允许场景；
- CSV 导出：表头/行内容/UTF-8、EXPORT 权限、脱敏、审计；
- 禁止 DDL/DML/多语句的 SQL 安全校验；
- 方言化绕过测试（PostgreSQL 反斜杠/dollar-quote/嵌套注释、MySQL `--`/`#`/可执行注释/双反斜杠模式、Spark 2 非嵌套 vs Spark 3+/4 嵌套块注释、Spark 默认/遗留 `escapedStringLiterals` 双模式、Spark raw string literal 拒绝、`DESCRIBE ANALYZE`/DML 拒绝且 `SHOW` 保留）、重复与大小写冲突 MASK、CSV 公式注入、NULL 参数、watchdog 超时、只读兜底失败、可选特性不支持与真实失败区分、驱动异常消息泛化、QueryService 并发 awaitResult 单 wrapper、执行查询不修改全局 `DriverManager` 登录超时、截断标记测试；
- 大数据适配器方言/注册/能力契约测试（不加载真实驱动、不要求真实集群）；
- 第二波 M15（已验证：第二波 clean verify 684 tests，0 failures/errors/skipped）：外部驱动默认禁用/空目录、允许/拒绝类、损坏/越界/数量大小限制、隔离加载与 `DriverManager` 注册、warn-only/fail-fast、诊断文本脱敏、真实 `JdbcQueryHandle` 与治理元数据连接器 stub 链路、环境变量绑定与销毁注销；
- GA 收尾（2026-12-31/2027-01-01）：**真实 Spark2.4.8/3.4.4、Hive4.0.1、Impala4.5.3 验收 PASS**；Spark2 metadata 回退 `SparkMetadataFallbackTest` 4/4 + `RealBigDataEnvironmentTest` 1/1（单独运行 5 tests 0/0/0，全量 verify 中该 1 个测试因 opt-in 计为 skipped）；CSV 公式中和覆盖前导空白/控制字符（`CsvFormatTest` 5/5，包含在最终 clean verify 中）；MASK filter/sort 推断属于已接受设计边界，非基础 JDBC 类型导出保真度限制见上；真实认证/SSL/非 default schema、Spark3.5/4 未测；
- 引擎不引入 Redis、不影响现有调度/治理启动；
- 测试 schema/表/列必须写注释（global rule）；
- 前端本阶段无新增页面，现有前端构建继续通过。

## 不做

- 自助探索/多维探索/仪表盘（Phase 6）
- 采集任务、宽表物化、质量规则执行（Phase 7）
- engine-worker、集群/多节点（Phase 9，未开工；v1 仅单节点单实例，不要启动多实例）；SeaTunnel 等具体外部执行适配器由外部生态/项目方实现，core 只维护公开契约
- HBase、Phoenix、列式数据库（不在 v1，后续评估；本轮只修文档、不实现）
- Kylin 等旧 REST 查询适配
- XLSX 导出、异步下载中心
- 行级权限执行
