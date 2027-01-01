# 外部 JDBC 驱动加载（Hive / Spark Thrift / Impala）

> 状态（v1.0.0 GA，2027-01-01）：M15 外部驱动加载已实现，既完成 stub 验证（动态生成测试 jar，覆盖发现/隔离加载/注册/真实 `JdbcQueryHandle` 查询与元数据连接器链路/失败诊断），也完成 **真实环境验收（PASS）**：生产 `ExternalJdbcDriverLoader` 加载真实驱动，**Spark 2.4.8、Spark 3.4.4、Hive 4.0.1、Impala 4.5.3** 均通过 CREATE（带注释）/INSERT/SELECT/SHOW/guard/元数据/DROP。Spark 2 需 Hive JDBC 1.2.1 + Hadoop 2.7.3；Spark2 metadata 回退 `SHOW TABLES IN` + `DESCRIBE [TABLE|FORMATTED]`（nullable=null、不报分区列、索引为空）。**未覆盖**：Kerberos/SSL/权限受限用户、非 default schema、Spark 3.5/4、真实超时/取消专项；Impala 驱动需部署方自备并确认许可。HBase、Phoenix 与列式数据库 **不在 v1，仅文档说明**，不提供驱动加载实现。

## 1. 默认行为

- 默认构建只包含 PostgreSQL/MySQL JDBC 驱动；**不打包** Hive、Spark Thrift、Impala 的重型 JDBC 驱动，也不新增任何驱动依赖。
- 外部驱动加载默认 **禁用**：`commonbase.engine.external-drivers.directory` 为空/未设置时，启动诊断只输出一条 INFO“External JDBC drivers are disabled”，PostgreSQL/MySQL 核心功能不受影响。
- 未加载对应驱动时，查询仍返回 `DRIVER_UNAVAILABLE`（`QueryError.DRIVER_UNAVAILABLE`）；不会因为配置目录而放宽 SQL 只读校验、JDBC URL 凭据/危险参数校验、连接只读兜底或权限/脱敏逻辑。

## 2. 配置项

`@ConfigurationProperties(prefix = "commonbase.engine.external-drivers")`，默认值在代码中，不需要修改 `application.yml`：

| 属性 | 默认值 | 说明 |
|---|---|---|
| `commonbase.engine.external-drivers.directory` | `""`（禁用） | 存放外部驱动 jar 的目录；直接子文件中的普通 `.jar` 才会被读取 |
| `commonbase.engine.external-drivers.fail-fast` | `false` | `true` 时，目录/驱动加载错误使应用启动失败；默认 warn-only |

覆盖方式（任选其一）：

- 环境变量（点与短横线都转成下划线并大写）：
  - `COMMONBASE_ENGINE_EXTERNAL_DRIVERS_DIRECTORY=/opt/commonbase/jdbc-drivers`
  - `COMMONBASE_ENGINE_EXTERNAL_DRIVERS_FAIL_FAST=true`
- 系统属性：`-Dcommonbase.engine.external-drivers.directory=/opt/commonbase/jdbc-drivers`
- 命令行参数：`--commonbase.engine.external-drivers.directory=/opt/commonbase/jdbc-drivers`
- 外部 `application.yml`/配置中心：使用上表的点分属性名

> 若使用环境变量，请以 `COMMONBASE_ENGINE_EXTERNAL_DRIVERS_*` 为准（`external-drivers` 中的 `-` 在环境变量名中写成 `_`，`fail-fast` 同理为 `FAIL_FAST`）。单元测试覆盖了这两个环境变量名绑定。

## 3. 部署目录与权限

推荐目录（任选，由部署方保证存在且只读挂载）：

```text
/opt/commonbase/jdbc-drivers/          # 生产/共享环境
./jdbc-drivers/                        # 本地开发（默认仍禁用，需显式配置）
```

权限建议（Linux）：

```bash
sudo install -d -o root -g commonbase -m 0750 /opt/commonbase/jdbc-drivers
sudo install -o root -g commonbase -m 0640 hive-jdbc-*.jar /opt/commonbase/jdbc-drivers/
# 其他依赖 jar（如驱动不是 standalone/uber jar）同样放在该目录
```

安全边界（必须遵守）：

- 应用 **不下载、不联网获取、不自动更新** 驱动；只读取启动时目录中已存在的文件。
- 驱动目录只有管理员/root 可写。**能把 jar 放进该目录的人即可在应用 JVM 内执行代码**；不要把目录开放给普通用户或其他租户，也不要使用可被非管理员写入的目录。
- 应用只读取配置目录的直接子文件，**不递归**；拒绝符号链接（目录本身或 `.jar` 条目）、越界路径（解析后不在目录内）、非普通文件、损坏的 jar；目录不合法时 **整个目录不加载**。
- 只加载硬编码允许列表中的驱动类（见下节），不支持通过配置、请求或 JDBC URL 指定任意类名，也不使用 `META-INF/services/java.sql.Driver` 自动发现。
- 启动时一次性加载，**不热更新**；修改驱动后需要重启应用。
- 默认 `warn-only` 不阻断启动；`fail-fast=true` 时，非法目录、损坏/越界/超限 jar、重复驱动类、允许类加载失败或注册失败会中止启动。**可选驱动“未安装”（目录中没有对应驱动类）和空目录不算错误**，即使 `fail-fast=true` 也不会因此阻断启动。
- 启动/失败日志只包含目录显示名（最后一段路径）、jar 文件名、允许的驱动类名、版本号和脱敏原因；不输出完整绝对路径、驱动原始异常消息或凭据。

安全限额（常量，见 `ExternalJdbcDriverLoader`）：

| 限制 | 默认值 |
|---|---|
| 单目录 jar 数量 | 32 |
| 单 jar 大小 | 256 MiB |
| 全部 jar 总大小 | 512 MiB |

其它文件（非 `.jar`）被忽略；目录内的子目录不会被扫描（但名为 `*.jar` 的目录会被判为非法条目）。

## 4. 允许的驱动类与兼容策略

| sourceType | 驱动家族 | 允许的驱动类（硬编码） | JDBC URL 前缀 |
|---|---|---|---|
| `HIVE`、`SPARK` | `HIVE/SPARK`（共用 Hive JDBC 驱动与同一隔离类加载器） | `org.apache.hive.jdbc.HiveDriver` | `jdbc:hive2://` |
| `IMPALA` | `IMPALA` | `com.cloudera.impala.jdbc.Driver`（优先）；旧版 `com.cloudera.impala.jdbc41.Driver` 兼容接受 | `jdbc:impala://` |

说明：

- Hive 与 Spark Thrift Server 都通过 Hive JDBC 驱动访问，因此共用一个驱动家族/类加载器；两个 sourceType 共享已加载的 Hive 驱动。
- Impala 驱动类名按“新类名优先、旧 JDBC 4.1 类名兼容”的顺序尝试；同一目录中若某个允许类出现在多个 jar 中（包括新旧类名分处两个 jar、或同一驱动重复放置两份），该家族被判为 `AMBIGUOUS`，**不会加载**，避免版本不确定。
- 同一目录内同一依赖出现多个版本时也只会按 jar 文件名字典序选择先找到的类，因此请只在目录中放置 **一套** 与所选驱动兼容的 jar 集合。
- 该列表是代码内允许列表，不是“任意类加载”。其他类即使放在 jar 中并带 JDBC service 文件也不会被加载/注册。

## 5. 隔离类加载与依赖

- 每个驱动家族创建一个独立的 `URLClassLoader`，parent 是 **JDK platform class loader**（不是应用 class loader）。因此：
  - 外部驱动与它的依赖看不到、也不会冲突于应用的 Spring/Jackson/SLF4J/Guava 等库版本；
  - 反过来，外部驱动 **不能依赖应用 classpath 中的第三方库**。目录必须包含驱动运行所需的全部依赖（使用厂商的 standalone/uber jar，或把完整依赖集一并放入该目录；例如 Hive JDBC 若需要 SLF4J 等，请使用自包含发行包或把所需 jar 一起放入）。
  - 驱动目录中所有 `.jar` 会按文件名字典序加入该家族类加载器。
- 驱动由隔离加载器实例化后，通过应用 classpath 可见的 `ExternalDriverShim` 包装并 `DriverManager.registerDriver` 注册；每次调用会把线程上下文类加载器临时切换到驱动类加载器，使驱动内部按 TCCL 加载依赖。
- 因此查询引擎（`JdbcQueryHandle`）与治理元数据连接器（`AbstractJdbcMetadataConnector`）都通过同一个 JVM 全局 `DriverManager` 使用外部驱动；应用关闭时 `DriverManager.deregisterDriver` 并关闭类加载器。
- 不递归、不扫描嵌套 jar、不联网下载、无热加载；类加载失败不注册该家族，其它家族仍可独立加载（默认 warn-only）。

## 6. 启动诊断

`ExternalDriverStartupReporter`（`ApplicationRunner`）在启动时输出：

- 未配置目录：INFO `External JDBC drivers are disabled (commonbase.engine.external-drivers.directory is not configured)`。
- 已配置：目录状态（`OK` / `EMPTY` / `INVALID`，`INVALID` 为 ERROR 并列出脱敏原因）；
- 每个驱动家族：
  - `LOADED`（INFO）：`loaded <driver-class> <major.minor> from <jar-file>`
  - `NOT_FOUND`（WARN）：`not installed (allowed classes: ...)`
  - `FAILED` / `AMBIGUOUS`（ERROR）：脱敏失败原因及涉及的 jar 文件名
  - `SKIPPED`（INFO）：目录不可用或未配置
- 诊断消息不包含完整绝对路径、驱动原始消息、用户名/密码或 JDBC URL 参数。

查询期缺驱动仍由 `JdbcFailures` 分类为 `DRIVER_UNAVAILABLE`（顶层消息只保留泛化类别、异常类名与 SQLState）。默认加载问题不会阻止应用启动；可用 `fail-fast=true` 在部署流水线中强制失败。

## 7. 常见驱动与许可

**项目不随构建分发任何 Hive/Spark/Impala JDBC 驱动**，请部署方自行获取并自行承担许可合规责任：

- **Hive JDBC（Apache Hive）**：Apache-2.0，通常可从 Maven Central 获取（如 `org.apache.hive:hive-jdbc`）。传递依赖很多（Hadoop、Thrift、Guava、Jackson 2、HTTP 客户端等）；请使用与目标 HiveServer2 兼容的版本，并优先使用自包含 jar 或把完整依赖集放入驱动目录。旧版本可能包含已知 CVE，入库前应做 SCA/漏洞扫描。
- **Spark Thrift Server**：使用 Hive JDBC 驱动连接（`jdbc:hive2://`）。Spark 自身为 Apache-2.0；请验证所选 Hive JDBC 版本与 Spark 2 / Spark 3+ / Spark 4 Thrift Server 的兼容性。本仓库的 Spark SQL 校验已覆盖 Spark 2/3+/4 词法模式；真实环境已验证 Spark 2.4.8（Hive JDBC 1.2.1 + Hadoop 2.7.3）与 Spark 3.4.4（Hive JDBC 2.3.9；3.1.3 交叉）；**Spark 3.5/4 与认证/SSL/非 default schema 未验证**。
- **Impala JDBC**：Cloudera（Simba）提供的 JDBC 驱动，通常需从 Cloudera 官方渠道获取，**受 Cloudera 商业/专有许可约束，一般不能再分发**；请部署方确认许可、Java 版本、驱动类名与版本，并只放在自己的驱动目录。`com.cloudera.impala.jdbc.Driver`（较新）与 `com.cloudera.impala.jdbc41.Driver`（旧版）为允许类名；未验证过的版本不要宣称兼容。
- 驱动版本、许可证文本与 CVE 状态由部署方负责确认；本项目的默认构建不新增驱动依赖，也不随发布镜像提供驱动 jar。

## 8. 部署示例

### 直接运行 Boot jar

```bash
export COMMONBASE_ENGINE_EXTERNAL_DRIVERS_DIRECTORY=/opt/commonbase/jdbc-drivers
# 仅在生产/严格部署时可选：
# export COMMONBASE_ENGINE_EXTERNAL_DRIVERS_FAIL_FAST=true
java -jar commonbase-app-0.1.0-SNAPSHOT.jar
```

### Docker / Compose（示例，只读挂载）

```yaml
services:
  app:
    # image: <your-release-image>
    environment:
      COMMONBASE_ENGINE_EXTERNAL_DRIVERS_DIRECTORY: /opt/commonbase/jdbc-drivers
      # COMMONBASE_ENGINE_EXTERNAL_DRIVERS_FAIL_FAST: "true"
    volumes:
      - ./jdbc-drivers:/opt/commonbase/jdbc-drivers:ro
```

宿主机目录权限仍按第 3 节管理；容器内进程只需要读取权限。不要把驱动 jar 打进应用镜像的默认层，也不要挂在可被普通用户修改的路径。

## 9. 验证与真实环境验收

已实现并通过自动化验证（无真实集群、无驱动二进制提交）：

- 测试使用 JDK `ToolProvider` + `JarOutputStream` 在临时目录动态生成 stub 驱动 jar；
- 未配置目录默认禁用、空目录；
- 允许类（Hive、Impala 新/旧类名）发现、隔离类加载与 `DriverManager` 注册；
- 非允许类（即使带 service 文件）不加载/不注册；
- 允许类名但非 `java.sql.Driver`、损坏 jar、重复驱动类、符号链接/越界、jar 数量/大小/总量限制；
- `fail-fast` 与默认 warn-only 行为、异常消息不泄露绝对路径；
- 启动诊断文本（含 jar、类、版本、失败原因，不含绝对路径）；
- 真实 `JdbcQueryHandle` 通过 Hive/Spark/Impala 适配器执行 stub 查询、真实治理元数据连接器读取 stub 元数据（表/列/注释/视图/类型归一化/主键索引用空结果）；
- 环境变量规范名与配置属性绑定、Spring 上下文默认禁用/属性绑定/销毁时注销驱动。

**GA 收尾真实环境验收（PASS，2027-01-01；日志 `commonbase-v1-real-spark-hive.log`）**：

| 环境 | 服务端 | 驱动（部署方提供） | 结果 |
|---|---|---|---|
| Spark 2 | Spark Thrift Server 2.4.8（自建 `spark2-thrift:2.4.8-java8`：OpenJDK 8u452） | Hive JDBC **1.2.1** + Hadoop 2.7.3 common/auth/annotations | **PASS**（含 Spark SQL metadata 回退） |
| Spark 3 | Spark Thrift Server 3.4.4（Temurin 11.0.26） | Hive JDBC 2.3.9（3.1.3 交叉 PASS） | **PASS** |
| Hive | HiveServer2 4.0.1 | Hive JDBC 4.0.1 standalone | **PASS** |
| Impala | Impala 4.5.3 quickstart（HMS + statestored + catalogd + impalad_coord_exec） | Cloudera Impala JDBC 2.6.33.1062（`com.cloudera.impala.jdbc.Driver`） | **PASS** |

- 四环境均验证 CREATE（带表/列注释）、INSERT、SELECT、SHOW、SQL guard、元数据读取、DROP；生产加载器报告对应家族 `LOADED`。
- **Spark 2 metadata 回退**：Spark 2.4.8 Thrift Server 的 `DatabaseMetaData.getTables/getColumns` 返回空。`SparkMetadataConnector` 保留 Spark 3/Hive 的既有 JDBC 路径，仅在返回空表/无列时回退 `SHOW TABLES IN <schema>` + `DESCRIBE [TABLE|FORMATTED] <schema>.<table>`；`nullable` 为 null（未知）、分区列不作为普通列上报、索引为空（不伪造主键/索引）。`SparkMetadataFallbackTest` 4/4，`RealBigDataEnvironmentTest` 1/1（定向合计 5 tests 0/0/0，environments executed=4 failures=0）。
- **H7 guard 与真实服务端**：Spark 2.4.8 服务端拒绝 nested-comment 与 raw-string；Spark 3.4.4 服务端接受二者，但共享 Spark 2/3 的 H7 guard 为兼容 Spark 2 保守拒绝（并拒绝 DDL/多语句）；Hive/Impala 拒绝 DDL/多语句。

**仍受限制/未验证（真实环境边界）**：

- Kerberos/SSL/用户名密码认证与权限受限用户、非 `default` schema、Spark 3.5/Spark 4、真实超时/取消专项未验证；以上验收使用无认证本地端点与 `default` schema（Impala user=impala；Hive/Spark user=hive）。
- Spark 2 metadata 回退的 `nullable=null`、无分区列/索引限制；Spark2 必须使用 Hive JDBC 1.2.1（2.3.9 协议不兼容，1.2.1 standalone 缺 Hadoop 依赖）；Spark 3.4 服务端接受 nested/raw 而 guard 保守拒绝是预期 H7 防御。
- 真实驱动版本/传递依赖由部署方选择与确认；Impala JDBC 受 Cloudera 商业/专有许可约束，需部署方自备并确认版本/许可；更广泛版本矩阵（Spark 4、Hive 3、其他 Impala）未测。
- 真实集群下的启动诊断只能证明加载/注册，不替代端到端验收；本文件结论以本次四环境验收为限，不外推到其他版本/部署形态。

## 10. 故障排查

| 现象 | 可能原因 | 处理 |
|---|---|---|
| 日志 `External JDBC drivers are disabled` | 未配置 `directory` | 设置配置项/环境变量后重启 |
| 查询 `DRIVER_UNAVAILABLE`，日志 `not installed` | 对应允许类不在目录的任何 jar 中，或 class 文件名不符 | 确认驱动 jar 属于对应家族、包含允许类；查看启动 WARN 中的允许类名 |
| `INVALID`：`does not exist` / `not a directory` / `is not readable` | 路径错误、目录未挂载、权限不足 | 检查挂载与目录权限（应用用户需可读/可遍历） |
| `INVALID`：`invalid jar file: x.jar` | 文件不是合法 zip/jar 或传输损坏 | 重新获取/校验 jar；不要放锁文件或临时文件 |
| `INVALID`：`symbolic links are not allowed` | 目录本身或 `.jar` 是符号链接 | 复制真实 jar 到目录；不要用符号链接 |
| `too many jar files` / `size limit` / `total jar size` | 超出安全限额 | 精简为单一自包含驱动及必要依赖；不要把无关依赖/多版本堆入目录 |
| `AMBIGUOUS` | 多个 jar 都包含同一家族允许的驱动类（重复驱动或多版本） | 只保留一套匹配的驱动 jar |
| `FAILED (driver class could not be loaded ...)` | 允许类加载失败、依赖缺失（例如 SLF4J 等未随驱动提供）、类版本与 Java 21 不兼容 | 使用厂商 standalone/uber jar 或补齐全部依赖；查看驱动文档与启动日志 |
| `FAILED (class does not implement java.sql.Driver)` | 放入了同名但不是 JDBC 驱动的类/错误 jar | 使用正确驱动 jar |
| 查询连接失败但不是 `DRIVER_UNAVAILABLE` | 驱动已加载，网络/认证/URL 配置或集群问题 | 检查 `connectTimeout`/驱动 URL 属性/认证配置；连接超时由部署方通过驱动 URL 属性保证（引擎不修改全局 `DriverManager` 登录超时） |
| 需要启动即失败 | 默认 warn-only | 设置 `COMMONBASE_ENGINE_EXTERNAL_DRIVERS_FAIL_FAST=true`（注意可选驱动未安装不算错误） |

## 11. 范围边界

- 本交付仅覆盖 Hive、Spark Thrift、Impala 的**查询引擎/元数据连接器共用外部驱动加载**。
- **HBase、Phoenix、列式数据库（含 Kylin 等旧 REST 引擎）不在 v1 范围，后续再评估**；不提供它们的加载器或允许类，也不在文档中宣称支持。
- 状态口径以 [README](../../README.md)、[ROADMAP](../../ROADMAP.md)、[phase-5.md](../architecture/phase-5.md) 与 [v1.0.0 发布说明](../releases/v1.0.0.md) 为准；本文件说明加载机制、真实环境验收结果与限制。
