package io.github.datagenplorix.commonbase.governance.wide;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport;
import io.github.datagenplorix.commonbase.governance.model.GovernanceIntegrationTest;

/**
 * Opt-in real MySQL 8.4 acceptance for task-82. The class is skipped unless
 * {@code COMMONBASE_TEST_MYSQL_URL} is set; the dedicated test MySQL container
 * is the only MySQL instance this test may touch. The URL's account must be
 * allowed to create/drop the dedicated {@code r82_*} test databases (the
 * harness uses root on the isolated container).
 *
 * <p>Covered against a real MySQL server:</p>
 * <ul>
 *   <li>PostgreSQL → MySQL collection with TEXT/LONGTEXT (large text), JSONB,
 *       UUID, INET, DATE/TIME/TIMESTAMP, NUMERIC, BOOLEAN, BYTEA, BIT(1),
 *       NULL preservation, MySQL column/table case handling; rejection of
 *       TIMESTAMPTZ → MySQL and of MyISAM existing targets.</li>
 *   <li>MySQL → PostgreSQL collection with TINYINT(1) kept numeric (value 5 is
 *       not collapsed to boolean), YEAR numeric (2026, not a date), BIT(1)
 *       → BOOLEAN, JSON, LONGTEXT, LONGBLOB, DATETIME, DECIMAL; rejection of
 *       BIT(8) → PostgreSQL.</li>
 *   <li>MySQL → MySQL collection with BIT(1)/BIT(8) round-trip, TINYINT(1),
 *       YEAR, JSON, LONGTEXT, VARBINARY and a second FULL_OVERWRITE against the
 *       existing target (engine/case/type validation).</li>
 *   <li>MySQL wide-table materialization, rebuild (ownership), retarget
 *       (lineage replacement), comments/engine and unknown-target 409.</li>
 * </ul>
 *
 * <p>PG↔MySQL tests use the Spring test PostgreSQL database for governance
 * metadata and use the dedicated {@code r82_pg_src}/{@code r82_pg_tgt} schemas
 * plus dedicated MySQL databases {@code r82_mysql_src}/{@code r82_mysql_tgt}/
 * {@code r82_wide_src}/{@code r82_wide_tgt}; all are dropped in teardown.</p>
 */
@EnabledIfEnvironmentVariable(named = "COMMONBASE_TEST_MYSQL_URL", matches = ".+")
@GovernanceIntegrationTest
class RealMySqlGovernanceIntegrationTest {

    private static final String PG_SRC = "r82_pg_src";
    private static final String PG_TGT = "r82_pg_tgt";
    private static final String MYSQL_SRC = "r82_mysql_src";
    private static final String MYSQL_TGT = "r82_mysql_tgt";
    private static final String MYSQL_WIDE_SRC = "r82_wide_src";
    private static final String MYSQL_WIDE_TGT = "r82_wide_tgt";
    private static final String WIDE_SQL = "select c.id, c.name, c.email, c.phone, count(o.id) as order_count"
            + " from r82_wide_src.customers_src c left join r82_wide_src.orders_src o on o.customer_id = c.id"
            + " group by c.id, c.name, c.email, c.phone";
    private static final UUID PG_TRACE = UUID.fromString("123e4567-e89b-12d3-a456-4266141740aa");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private String mysqlUrl;
    private String mysqlUser;
    private String mysqlPassword;
    private long pgSourceId;
    private long pgTargetId;
    private long mysqlSourceId;
    private long mysqlTargetId;
    private final List<UUID> createdCollections = new ArrayList<>();
    private final List<UUID> modelIds = new ArrayList<>();
    private final List<Long> dataSourceIds = new ArrayList<>();
    private final List<String> mysqlDatabases = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        mysqlUrl = requireEnv("COMMONBASE_TEST_MYSQL_URL");
        mysqlUser = envOrDefault("COMMONBASE_TEST_MYSQL_USERNAME", "root");
        mysqlPassword = envOrDefault("COMMONBASE_TEST_MYSQL_PASSWORD", "cb_t82_root_pw");
        try (Connection connection = mysqlConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(
                        "SELECT VERSION(), @@lower_case_table_names, @@character_set_server")) {
            if (rs.next()) {
                System.out.println("REALMYSQL main version=" + rs.getString(1)
                        + " lower_case_table_names=" + rs.getInt(2)
                        + " character_set_server=" + rs.getString(3));
            }
        }
        adminToken = adminToken(restTemplate);
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + PG_SRC + " CASCADE");
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + PG_TGT + " CASCADE");
        jdbcTemplate.execute("CREATE SCHEMA " + PG_SRC);
        jdbcTemplate.execute("COMMENT ON SCHEMA " + PG_SRC + " IS 'task-82 real MySQL PG source schema'");
        jdbcTemplate.execute("CREATE SCHEMA " + PG_TGT);
        jdbcTemplate.execute("COMMENT ON SCHEMA " + PG_TGT + " IS 'task-82 real MySQL PG target schema'");
        pgSourceId = createDataSource("POSTGRESQL", testJdbcUrl, testDbUsername, testDbPassword);
        pgTargetId = createDataSource("POSTGRESQL", testJdbcUrl, testDbUsername, testDbPassword);
        mysqlSourceId = createDataSource("MYSQL", mysqlUrl, mysqlUser, mysqlPassword);
        mysqlTargetId = createDataSource("MYSQL", mysqlUrl, mysqlUser, mysqlPassword);
    }

    @AfterEach
    void tearDown() {
        for (UUID collectionId : createdCollections) {
            try {
                CollectionTestSupport.cleanupCollection(jdbcTemplate, collectionId);
            } catch (RuntimeException ignored) {
                // best effort cleanup of a failed test fixture
            }
        }
        createdCollections.clear();
        for (UUID modelId : modelIds) {
            try {
                WideTableTestSupport.cleanupScheduler(jdbcTemplate, "gov.wide-table." + modelId);
                WideTableTestSupport.cleanupModelAsset(jdbcTemplate, modelId);
            } catch (RuntimeException ignored) {
                // best effort cleanup of a failed test fixture
            }
        }
        modelIds.clear();
        for (Long dataSourceId : dataSourceIds) {
            try {
                cleanupSource(jdbcTemplate, dataSourceId);
            } catch (RuntimeException ignored) {
                // best effort cleanup of a failed test fixture
            }
        }
        dataSourceIds.clear();
        for (String database : mysqlDatabases) {
            try (Connection connection = mysqlConnection()) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("DROP DATABASE IF EXISTS `" + database + "`");
                }
            } catch (Exception ignored) {
                // best effort cleanup of the dedicated test databases
            }
        }
        mysqlDatabases.clear();
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + PG_SRC + " CASCADE");
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + PG_TGT + " CASCADE");
    }

    // ------------------------------------------------------------------
    // PostgreSQL -> MySQL
    // ------------------------------------------------------------------

    @Test
    void postgresToMysqlCopiesRichTypesAndRejectsTimeZoneAndMyIsamTargets() throws Exception {
        createMysqlDatabase(MYSQL_TGT);
        String bigText = "大文本-abcdef-".repeat(9000);
        jdbcTemplate.execute("CREATE TABLE " + PG_SRC + ".pg_rich ("
                + "id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(64), body TEXT, payload JSONB,"
                + " trace UUID, ip INET, d DATE, t TIME, ts TIMESTAMP(0), amount NUMERIC(12,2),"
                + " ratio DOUBLE PRECISION, flag BOOLEAN, raw BYTEA, bits BIT(1), bigtext TEXT)");
        commentPgTable("pg_rich", "PG类型来源表", List.of("id", "name", "body", "payload", "trace", "ip",
                "d", "t", "ts", "amount", "ratio", "flag", "raw", "bits", "bigtext"));
        jdbcTemplate.update("INSERT INTO " + PG_SRC + ".pg_rich (id, name, body, payload, trace, ip,"
                        + " d, t, ts, amount, ratio, flag, raw, bits, bigtext)"
                        + " VALUES (1, '类型', 'text-中文', CAST(? AS JSONB), ?, CAST(? AS INET),"
                        + " DATE '2026-12-31', TIME '13:14:15', TIMESTAMP '2026-12-31 13:14:15',"
                        + " 1234.56, 3.25, TRUE, decode('00ff10', 'hex'), B'1', ?)",
                "{\"a\": 1, \"b\": \"中文\"}", PG_TRACE, "192.168.1.10", bigText);
        jdbcTemplate.update("INSERT INTO " + PG_SRC + ".pg_rich (id) VALUES (2)");

        jdbcTemplate.execute("CREATE TABLE " + PG_SRC + ".pg_tstz ("
                + "id BIGINT NOT NULL PRIMARY KEY, created TIMESTAMPTZ NOT NULL)");
        commentPgTable("pg_tstz", "时区类型来源表", List.of("id", "created"));
        jdbcTemplate.update("INSERT INTO " + PG_SRC + ".pg_tstz (id, created)"
                + " VALUES (1, TIMESTAMPTZ '2026-12-31 13:14:15+08')");

        jdbcTemplate.execute("CREATE TABLE " + PG_SRC + ".pg_plain ("
                + "id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(32) NOT NULL)");
        commentPgTable("pg_plain", "普通来源表", List.of("id", "name"));
        jdbcTemplate.update("INSERT INTO " + PG_SRC + ".pg_plain (id, name) VALUES (1, 'from-pg')");

        jdbcTemplate.execute("CREATE TABLE " + PG_SRC + ".pg_case ("
                + "id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(32) NOT NULL)");
        commentPgTable("pg_case", "大小写来源表", List.of("id", "name"));
        jdbcTemplate.update("INSERT INTO " + PG_SRC + ".pg_case (id, name) VALUES (1, 'case-ok')");

        CollectionTestSupport.syncSource(restTemplate, adminToken, pgSourceId, PG_SRC);
        UUID richAsset = findPhysicalAssetId(pgSourceId, PG_SRC, "pg_rich");
        UUID tstzAsset = findPhysicalAssetId(pgSourceId, PG_SRC, "pg_tstz");
        UUID plainAsset = findPhysicalAssetId(pgSourceId, PG_SRC, "pg_plain");
        UUID caseAsset = findPhysicalAssetId(pgSourceId, PG_SRC, "pg_case");

        // --- supported PG types -> auto-created MySQL table -----------------
        UUID richCollection = createCollection(richAsset, mysqlTargetId, MYSQL_TGT, "pg_rich_copy", true);
        Map<String, Object> richRun = runAndAwait(richCollection);
        assertThat(richRun)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 2)
                .containsEntry("rowsWritten", 2);
        try (Connection mysql = mysqlConnection()) {
            assertThat(mysqlEngine(mysql, MYSQL_TGT, "pg_rich_copy")).isEqualToIgnoringCase("InnoDB");
            assertThat(mysqlColumnType(mysql, MYSQL_TGT, "pg_rich_copy", "body"))
                    .isEqualToIgnoringCase("longtext");
            assertThat(mysqlColumnType(mysql, MYSQL_TGT, "pg_rich_copy", "bigtext"))
                    .isEqualToIgnoringCase("longtext");
            assertThat(mysqlColumnType(mysql, MYSQL_TGT, "pg_rich_copy", "payload"))
                    .isEqualToIgnoringCase("json");
            assertThat(mysqlColumnType(mysql, MYSQL_TGT, "pg_rich_copy", "trace"))
                    .isEqualToIgnoringCase("varchar(36)");
            assertThat(mysqlColumnType(mysql, MYSQL_TGT, "pg_rich_copy", "ip"))
                    .isEqualToIgnoringCase("text");
            assertThat(mysqlColumnType(mysql, MYSQL_TGT, "pg_rich_copy", "raw"))
                    .isEqualToIgnoringCase("longblob");
            assertThat(mysqlColumnType(mysql, MYSQL_TGT, "pg_rich_copy", "bits"))
                    .isEqualToIgnoringCase("bit(1)");
            assertThat(mysqlColumnType(mysql, MYSQL_TGT, "pg_rich_copy", "amount"))
                    .isEqualToIgnoringCase("decimal(12,2)");
            assertThat(mysqlColumnType(mysql, MYSQL_TGT, "pg_rich_copy", "ts"))
                    .isEqualToIgnoringCase("datetime");

            try (PreparedStatement statement = mysql.prepareStatement(
                    "SELECT id, name, body, payload, trace, ip, d, t, ts, amount, ratio, flag, raw,"
                            + " bits, bigtext FROM `" + MYSQL_TGT + "`.`pg_rich_copy` WHERE id = 1");
                    ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong("id")).isEqualTo(1L);
                assertThat(rs.getString("name")).isEqualTo("类型");
                assertThat(rs.getString("body")).isEqualTo("text-中文");
                assertThat(rs.getString("payload")).contains("\"b\"").contains("中文");
                assertThat(rs.getString("trace")).isEqualTo(PG_TRACE.toString());
                assertThat(rs.getString("ip")).isEqualTo("192.168.1.10");
                assertThat(rs.getObject("d", LocalDate.class)).isEqualTo(LocalDate.of(2026, 12, 31));
                assertThat(rs.getObject("t", LocalTime.class)).isEqualTo(LocalTime.of(13, 14, 15));
                assertThat(rs.getObject("ts", LocalDateTime.class))
                        .isEqualTo(LocalDateTime.of(2026, 12, 31, 13, 14, 15));
                assertThat(rs.getBigDecimal("amount")).isEqualByComparingTo(new BigDecimal("1234.56"));
                assertThat(rs.getDouble("ratio")).isEqualTo(3.25d);
                // TINYINT(1) target is read back numerically (tinyInt1isBit=false).
                assertThat(rs.getLong("flag")).isEqualTo(1L);
                assertThat(rs.getBytes("raw"))
                        .containsExactly((byte) 0x00, (byte) 0xff, (byte) 0x10);
                assertThat(rs.getBoolean("bits")).isTrue();
                assertThat(rs.getString("bigtext")).isEqualTo(bigText).hasSize(bigText.length());
            }
            // NULL row stays NULL for every nullable column.
            try (PreparedStatement statement = mysql.prepareStatement(
                    "SELECT name, body, payload, trace, ip, d, t, ts, amount, ratio, flag, raw, bits,"
                            + " bigtext FROM `" + MYSQL_TGT + "`.`pg_rich_copy` WHERE id = 2");
                    ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                for (String column : List.of("name", "body", "payload", "trace", "ip", "d", "t",
                        "ts", "amount", "ratio", "flag", "raw", "bits", "bigtext")) {
                    assertThat(rs.getObject(column)).as("column %s", column).isNull();
                }
            }
        }

        // --- TIMESTAMPTZ -> MySQL is rejected before any target table exists --
        UUID tstzCollection = createCollection(tstzAsset, mysqlTargetId, MYSQL_TGT, "pg_tstz_copy", true);
        Map<String, Object> tstzRun = runAndAwait(tstzCollection);
        assertThat(tstzRun).containsEntry("status", "FAILED").containsEntry("rowsWritten", 0);
        assertThat(String.valueOf(tstzRun.get("errorMessage")))
                .contains("TIMESTAMP WITH TIME ZONE")
                .contains("time zone")
                .contains("MySQL target");
        try (Connection mysql = mysqlConnection()) {
            assertThat(mysqlTableCount(mysql, MYSQL_TGT, "pg_tstz_copy")).isZero();
        }

        // --- existing MyISAM target is rejected before DELETE/INSERT ----------
        try (Connection mysql = mysqlConnection()) {
            try (Statement statement = mysql.createStatement()) {
                statement.execute("CREATE TABLE `" + MYSQL_TGT + "`.`myisam_target` ("
                        + "id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(32) NOT NULL) ENGINE=MyISAM");
                statement.execute("INSERT INTO `" + MYSQL_TGT + "`.`myisam_target` (id, name)"
                        + " VALUES (99, 'KEEP')");
            }
        }
        UUID myisamCollection = createCollection(plainAsset, mysqlTargetId, MYSQL_TGT, "myisam_target", true);
        Map<String, Object> myisamRun = runAndAwait(myisamCollection);
        assertThat(myisamRun).containsEntry("status", "FAILED").containsEntry("rowsWritten", 0);
        assertThat(String.valueOf(myisamRun.get("errorMessage")))
                .contains("only InnoDB is supported")
                .contains("MyISAM");
        try (Connection mysql = mysqlConnection()) {
            try (PreparedStatement statement = mysql.prepareStatement(
                    "SELECT id, name FROM `" + MYSQL_TGT + "`.`myisam_target`");
                    ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong("id")).isEqualTo(99L);
                assertThat(rs.getString("name")).isEqualTo("KEEP");
                assertThat(rs.next()).isFalse();
            }
        }

        // --- MySQL column/table case handling: mixed-case target table and
        //     upper-case target columns matched case-insensitively --------------
        try (Connection mysql = mysqlConnection()) {
            try (Statement statement = mysql.createStatement()) {
                statement.execute("CREATE TABLE `" + MYSQL_TGT + "`.`CaseTarget` ("
                        + "`ID` BIGINT NOT NULL PRIMARY KEY, `NAME` VARCHAR(32) NOT NULL)");
            }
        }
        UUID caseCollection = createCollection(caseAsset, mysqlTargetId, MYSQL_TGT, "CaseTarget", true);
        Map<String, Object> caseRun = runAndAwait(caseCollection);
        assertThat(caseRun).containsEntry("status", "SUCCEEDED").containsEntry("rowsWritten", 1);
        try (Connection mysql = mysqlConnection()) {
            try (PreparedStatement statement = mysql.prepareStatement(
                    "SELECT `ID`, `NAME` FROM `" + MYSQL_TGT + "`.`CaseTarget`");
                    ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong("ID")).isEqualTo(1L);
                assertThat(rs.getString("NAME")).isEqualTo("case-ok");
                assertThat(rs.next()).isFalse();
            }
        }
    }

    // ------------------------------------------------------------------
    // MySQL -> PostgreSQL
    // ------------------------------------------------------------------

    @Test
    void mysqlToPostgresCopiesTypesWithTinyIntAndYearFidelityAndRejectsWideBits() throws Exception {
        createMysqlDatabase(MYSQL_SRC);
        String bigBody = "MySQL大文本-payload-".repeat(8000);
        try (Connection mysql = mysqlConnection()) {
            try (Statement statement = mysql.createStatement()) {
                statement.execute("CREATE TABLE `" + MYSQL_SRC + "`.`my_rich` ("
                        + "id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(64) COMMENT '名称',"
                        + " body LONGTEXT COMMENT '正文', payload JSON COMMENT 'JSON',"
                        + " d DATE COMMENT '日期', t TIME COMMENT '时间',"
                        + " dt DATETIME(6) COMMENT '时间戳', amount DECIMAL(12,2) COMMENT '金额',"
                        + " ratio DOUBLE COMMENT '比率', flag TINYINT(1) COMMENT '标志',"
                        + " raw LONGBLOB COMMENT '二进制', bits BIT(1) COMMENT '位',"
                        + " yr YEAR COMMENT '年份') COMMENT='MySQL类型来源表'");
                statement.execute("CREATE TABLE `" + MYSQL_SRC + "`.`my_bits` ("
                        + "id BIGINT NOT NULL PRIMARY KEY, bits8 BIT(8) COMMENT '八位') COMMENT='位宽测试表'");
            }
            try (PreparedStatement statement = mysql.prepareStatement(
                    "INSERT INTO `" + MYSQL_SRC + "`.`my_rich` (id, name, body, payload, d, t, dt,"
                            + " amount, ratio, flag, raw, bits, yr) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                            + " ?, b'1', ?)")) {
                statement.setLong(1, 1L);
                statement.setString(2, "类型");
                statement.setString(3, bigBody);
                statement.setString(4, "{\"a\": 1, \"b\": \"中文\"}");
                statement.setObject(5, LocalDate.of(2026, 12, 31));
                statement.setObject(6, LocalTime.of(13, 14, 15));
                statement.setObject(7, LocalDateTime.of(2026, 12, 31, 13, 14, 15, 123456000));
                statement.setBigDecimal(8, new BigDecimal("1234.56"));
                statement.setDouble(9, 3.25d);
                // TINYINT(1) carries the integer 5: it must not collapse to a boolean.
                statement.setInt(10, 5);
                statement.setBytes(11, new byte[] {0x00, (byte) 0xff, 0x10});
                statement.setInt(12, 2026);
                statement.executeUpdate();
            }
            try (Statement statement = mysql.createStatement()) {
                statement.executeUpdate("INSERT INTO `" + MYSQL_SRC + "`.`my_rich` (id) VALUES (2)");
                statement.executeUpdate("INSERT INTO `" + MYSQL_SRC + "`.`my_bits` (id, bits8)"
                        + " VALUES (1, b'10101010')");
            }
        }
        CollectionTestSupport.syncSource(restTemplate, adminToken, mysqlSourceId, MYSQL_SRC);
        UUID richAsset = findPhysicalAssetId(mysqlSourceId, MYSQL_SRC, "my_rich");
        UUID bitsAsset = findPhysicalAssetId(mysqlSourceId, MYSQL_SRC, "my_bits");

        // Metadata must classify TINYINT(1) as TINYINT (not BIT/BOOLEAN), real
        // BIT(1)/BIT(8) as BIT(n) and YEAR as YEAR.
        assertThat(columnCanonicalType(richAsset, "flag")).isEqualTo("TINYINT");
        assertThat(columnCanonicalType(mysqlSourceId, MYSQL_SRC, "my_rich", "flag")).isEqualTo("TINYINT");
        assertThat(columnCanonicalType(richAsset, "bits")).isEqualTo("BIT(1)");
        assertThat(columnCanonicalType(richAsset, "yr")).isEqualTo("YEAR");
        assertThat(columnCanonicalType(bitsAsset, "bits8")).isEqualTo("BIT(8)");

        UUID collection = createCollection(richAsset, pgTargetId, PG_TGT, "my_rich_copy", true);
        Map<String, Object> run = runAndAwait(collection);
        assertThat(run)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 2)
                .containsEntry("rowsWritten", 2);
        jdbcTemplate.query("SELECT id, name, body, payload, d, t, dt, amount, ratio, flag, raw, bits, yr"
                        + " FROM " + PG_TGT + ".my_rich_copy WHERE id = 1",
                rs -> {
                    assertThat(rs.getLong("id")).isEqualTo(1L);
                    assertThat(rs.getString("name")).isEqualTo("类型");
                    assertThat(rs.getString("body")).isEqualTo(bigBody);
                    assertThat(rs.getString("payload")).contains("\"b\"").contains("中文");
                    assertThat(rs.getObject("d", LocalDate.class)).isEqualTo(LocalDate.of(2026, 12, 31));
                    assertThat(rs.getObject("t", LocalTime.class)).isEqualTo(LocalTime.of(13, 14, 15));
                    assertThat(rs.getObject("dt", LocalDateTime.class))
                            .isEqualTo(LocalDateTime.of(2026, 12, 31, 13, 14, 15, 123456000));
                    assertThat(rs.getBigDecimal("amount")).isEqualByComparingTo(new BigDecimal("1234.56"));
                    assertThat(rs.getDouble("ratio")).isEqualTo(3.25d);
                    // The tinyint(1) value 5 must arrive as numeric 5, not boolean true/1.
                    assertThat(rs.getInt("flag")).isEqualTo(5);
                    assertThat(rs.getString("flag")).isEqualTo("5");
                    assertThat(rs.getBytes("raw"))
                            .containsExactly((byte) 0x00, (byte) 0xff, (byte) 0x10);
                    assertThat(rs.getBoolean("bits")).isTrue();
                    // YEAR must be numeric 2026, not a date.
                    assertThat(rs.getInt("yr")).isEqualTo(2026);
                });
        jdbcTemplate.query("SELECT name, body, payload, d, t, dt, amount, ratio, flag, raw, bits, yr"
                        + " FROM " + PG_TGT + ".my_rich_copy WHERE id = 2",
                rs -> {
                    for (String column : List.of("name", "body", "payload", "d", "t", "dt",
                            "amount", "ratio", "flag", "raw", "bits", "yr")) {
                        assertThat(rs.getObject(column)).as("column %s", column).isNull();
                    }
                });

        // BIT(8) cannot map to a PostgreSQL target without losing bit width.
        UUID bitsCollection = createCollection(bitsAsset, pgTargetId, PG_TGT, "my_bits_copy", true);
        Map<String, Object> bitsRun = runAndAwait(bitsCollection);
        assertThat(bitsRun).containsEntry("status", "FAILED").containsEntry("rowsWritten", 0);
        assertThat(String.valueOf(bitsRun.get("errorMessage")))
                .contains("BIT(8)")
                .contains("bit width");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT to_regclass('" + PG_TGT + ".my_bits_copy') IS NULL", Boolean.class)).isTrue();
    }

    // ------------------------------------------------------------------
    // MySQL -> MySQL
    // ------------------------------------------------------------------

    @Test
    void mysqlToMysqlCopiesBitFieldsTinyIntAndYearAndRebuildsIntoExistingTarget() throws Exception {
        createMysqlDatabase(MYSQL_SRC);
        createMysqlDatabase(MYSQL_TGT);
        String bigBody = "MySQL同库大文本-".repeat(7000);
        try (Connection mysql = mysqlConnection()) {
            try (Statement statement = mysql.createStatement()) {
                statement.execute("CREATE TABLE `" + MYSQL_SRC + "`.`my_same` ("
                        + "id BIGINT NOT NULL PRIMARY KEY, bit1 BIT(1) COMMENT '一位',"
                        + " bit8 BIT(8) COMMENT '八位', flag TINYINT(1) COMMENT '标志',"
                        + " yr YEAR COMMENT '年份', body LONGTEXT COMMENT '正文',"
                        + " payload JSON COMMENT 'JSON', amount DECIMAL(12,2) COMMENT '金额',"
                        + " raw VARBINARY(8) COMMENT '二进制', dt DATETIME COMMENT '时间戳',"
                        + " d DATE COMMENT '日期', t TIME COMMENT '时间') COMMENT='MySQL同库来源表'");
            }
            try (PreparedStatement statement = mysql.prepareStatement(
                    "INSERT INTO `" + MYSQL_SRC + "`.`my_same` (id, bit1, bit8, flag, yr, body,"
                            + " payload, amount, raw, dt, d, t) VALUES (?, b'1', b'10101010', ?, ?, ?,"
                            + " ?, ?, ?, ?, ?, ?)")) {
                statement.setLong(1, 1L);
                statement.setInt(2, 5);
                statement.setInt(3, 2026);
                statement.setString(4, bigBody);
                statement.setString(5, "{\"k\": \"v\"}");
                statement.setBigDecimal(6, new BigDecimal("12.34"));
                statement.setBytes(7, new byte[] {0x00, (byte) 0xff, 0x10});
                statement.setObject(8, LocalDateTime.of(2026, 12, 31, 13, 14, 15));
                statement.setObject(9, LocalDate.of(2026, 12, 31));
                statement.setObject(10, LocalTime.of(13, 14, 15));
                statement.executeUpdate();
            }
            try (Statement statement = mysql.createStatement()) {
                statement.executeUpdate("INSERT INTO `" + MYSQL_SRC + "`.`my_same` (id) VALUES (2)");
            }
        }
        CollectionTestSupport.syncSource(restTemplate, adminToken, mysqlSourceId, MYSQL_SRC);
        UUID sameAsset = findPhysicalAssetId(mysqlSourceId, MYSQL_SRC, "my_same");

        UUID collection = createCollection(sameAsset, mysqlTargetId, MYSQL_TGT, "my_same_copy", true);
        Map<String, Object> firstRun = runAndAwait(collection);
        assertThat(firstRun)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 2)
                .containsEntry("rowsWritten", 2);
        try (Connection mysql = mysqlConnection()) {
            assertThat(mysqlEngine(mysql, MYSQL_TGT, "my_same_copy")).isEqualToIgnoringCase("InnoDB");
            try (PreparedStatement statement = mysql.prepareStatement(
                    "SELECT id, bit1, bit8, flag, yr, body, payload, amount, raw, dt, d, t"
                            + " FROM `" + MYSQL_TGT + "`.`my_same_copy` WHERE id = 1");
                    ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBoolean("bit1")).isTrue();
                assertThat(rs.getBytes("bit8")).containsExactly((byte) 0xaa);
                assertThat(rs.getLong("flag")).isEqualTo(5L);
                assertThat(rs.getLong("yr")).isEqualTo(2026L);
                assertThat(rs.getString("body")).isEqualTo(bigBody);
                assertThat(rs.getString("payload")).contains("\"k\"").contains("v");
                assertThat(rs.getBigDecimal("amount")).isEqualByComparingTo(new BigDecimal("12.34"));
                assertThat(rs.getBytes("raw"))
                        .containsExactly((byte) 0x00, (byte) 0xff, (byte) 0x10);
                assertThat(rs.getObject("dt", LocalDateTime.class))
                        .isEqualTo(LocalDateTime.of(2026, 12, 31, 13, 14, 15));
                assertThat(rs.getObject("d", LocalDate.class)).isEqualTo(LocalDate.of(2026, 12, 31));
                assertThat(rs.getObject("t", LocalTime.class)).isEqualTo(LocalTime.of(13, 14, 15));
            }
            try (PreparedStatement statement = mysql.prepareStatement(
                    "SELECT bit1, bit8, flag, yr, body, payload, amount, raw, dt, d, t"
                            + " FROM `" + MYSQL_TGT + "`.`my_same_copy` WHERE id = 2");
                    ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                for (String column : List.of("bit1", "bit8", "flag", "yr", "body", "payload",
                        "amount", "raw", "dt", "d", "t")) {
                    assertThat(rs.getObject(column)).as("column %s", column).isNull();
                }
            }

            // Second run into the EXISTING MySQL target: target inspection must
            // accept TINYINT(1), YEAR and BIT(n) with tinyInt1isBit=false, and the
            // full overwrite must replace the rows.
            try (Statement statement = mysql.createStatement()) {
                statement.executeUpdate("UPDATE `" + MYSQL_SRC + "`.`my_same` SET bit1 = b'0',"
                        + " bit8 = b'00001111', flag = 7, yr = 2027, body = 'second',"
                        + " payload = '{\"k\": 2}', amount = 99.50, raw = x'0102',"
                        + " dt = '2027-01-02 03:04:05', d = '2027-01-02', t = '03:04:05'"
                        + " WHERE id = 2");
            }
        }
        Map<String, Object> secondRun = runAndAwait(collection);
        assertThat(secondRun)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 2)
                .containsEntry("rowsWritten", 2);
        try (Connection mysql = mysqlConnection()) {
            try (PreparedStatement statement = mysql.prepareStatement(
                    "SELECT bit1, bit8, flag, yr, body, payload, amount, raw, dt, d, t"
                            + " FROM `" + MYSQL_TGT + "`.`my_same_copy` WHERE id = 2");
                    ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBoolean("bit1")).isFalse();
                assertThat(rs.getBytes("bit8")).containsExactly((byte) 0x0f);
                assertThat(rs.getLong("flag")).isEqualTo(7L);
                assertThat(rs.getLong("yr")).isEqualTo(2027L);
                assertThat(rs.getString("body")).isEqualTo("second");
                assertThat(rs.getString("payload")).contains("\"k\"");
                assertThat(rs.getBigDecimal("amount")).isEqualByComparingTo(new BigDecimal("99.50"));
                assertThat(rs.getBytes("raw")).containsExactly((byte) 0x01, (byte) 0x02);
                assertThat(rs.getObject("dt", LocalDateTime.class))
                        .isEqualTo(LocalDateTime.of(2027, 1, 2, 3, 4, 5));
                assertThat(rs.getObject("d", LocalDate.class)).isEqualTo(LocalDate.of(2027, 1, 2));
                assertThat(rs.getObject("t", LocalTime.class)).isEqualTo(LocalTime.of(3, 4, 5));
            }
            assertThat(countMysqlRows(mysql, MYSQL_TGT, "my_same_copy")).isEqualTo(2L);
        }
    }

    // ------------------------------------------------------------------
    // MySQL wide-table materialization
    // ------------------------------------------------------------------

    @Test
    void mysqlWideTableMaterializesRebuildsRetargetsAndProtectsOwnership() throws Exception {
        createMysqlDatabase(MYSQL_WIDE_SRC);
        createMysqlDatabase(MYSQL_WIDE_TGT);
        try (Connection mysql = mysqlConnection()) {
            try (Statement statement = mysql.createStatement()) {
                statement.execute("CREATE TABLE `" + MYSQL_WIDE_SRC + "`.`customers_src` ("
                        + "id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(64) NOT NULL,"
                        + " email VARCHAR(128), phone VARCHAR(32)) COMMENT='MySQL宽表客户来源表'");
                statement.execute("CREATE TABLE `" + MYSQL_WIDE_SRC + "`.`orders_src` ("
                        + "id BIGINT NOT NULL PRIMARY KEY, customer_id BIGINT NOT NULL,"
                        + " amount DECIMAL(12,2) NOT NULL) COMMENT='MySQL宽表订单来源表'");
                statement.execute("INSERT INTO `" + MYSQL_WIDE_SRC + "`.`customers_src`"
                        + " (id, name, email, phone) VALUES (1, 'Alice', 'alice@example.com', '13800138000'),"
                        + " (2, 'Bob', 'bob@example.com', NULL), (3, 'Carol', 'carol@example.com', '13700137000')");
                statement.execute("INSERT INTO `" + MYSQL_WIDE_SRC + "`.`orders_src`"
                        + " (id, customer_id, amount) VALUES (101, 1, 50.00), (102, 1, 70.50),"
                        + " (103, 2, 20.00), (104, 3, 10.00)");
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", unique("wide_real_mysql"));
        body.put("name", "客户宽表");
        body.put("assetType", "WIDE_TABLE");
        body.put("description", "宽表MySQL物化验收");
        body.put("enabled", true);
        body.put("definitionSql", WIDE_SQL);
        body.put("targetSourceId", mysqlTargetId);
        body.put("targetSchemaName", MYSQL_WIDE_TGT);
        body.put("targetTableName", "WideCustomers");
        body.put("fields", List.of(
                WideTableTestSupport.field("id", "BIGINT", "客户主键"),
                WideTableTestSupport.field("name", "VARCHAR(64)", "客户名称"),
                WideTableTestSupport.field("email", "VARCHAR(128)", "客户邮箱"),
                WideTableTestSupport.field("phone", "VARCHAR(32)", "客户手机号"),
                WideTableTestSupport.field("order_count", "BIGINT", "订单数量")));
        ResponseEntity<Map<String, Object>> created =
                post(restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(created.getStatusCode()).as("create wide table: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID wideId = UUID.fromString((String) created.getBody().get("id"));
        modelIds.add(wideId);

        // First build: materialize into MySQL with comments and InnoDB engine.
        UUID firstRun = triggerBuild(wideId);
        Map<String, Object> firstBuild = awaitTerminal(wideId, firstRun);
        assertThat(firstBuild).containsEntry("status", "SUCCEEDED");
        assertThat(((Number) firstBuild.get("rowsWritten")).longValue()).isEqualTo(3L);
        try (Connection mysql = mysqlConnection()) {
            assertThat(mysqlEngine(mysql, MYSQL_WIDE_TGT, "WideCustomers"))
                    .isEqualToIgnoringCase("InnoDB");
            assertThat(countMysqlRows(mysql, MYSQL_WIDE_TGT, "WideCustomers")).isEqualTo(3L);
            assertThat(mysqlTableComment(mysql, MYSQL_WIDE_TGT, "WideCustomers"))
                    .isEqualTo("客户宽表 - 宽表MySQL物化验收");
            assertThat(mysqlColumnComment(mysql, MYSQL_WIDE_TGT, "WideCustomers", "email"))
                    .isEqualTo("客户邮箱");
            try (Statement statement = mysql.createStatement();
                    ResultSet rs = statement.executeQuery("SELECT id, name, order_count FROM `"
                            + MYSQL_WIDE_TGT + "`.`WideCustomers` ORDER BY id")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong("id")).isEqualTo(1L);
                assertThat(rs.getString("name")).isEqualTo("Alice");
                assertThat(rs.getLong("order_count")).isEqualTo(2L);
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("name")).isEqualTo("Bob");
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("name")).isEqualTo("Carol");
                assertThat(rs.next()).isFalse();
            }
        }
        UUID physicalFirst = materializedAssetId(wideId);
        assertThat(physicalFirst).isNotNull();
        assertThat(jdbcTemplate.queryForMap(
                "select asset_type, source_id, schema_name, physical_name from gov_asset where id = ?",
                physicalFirst))
                .containsEntry("asset_type", "PHYSICAL_TABLE")
                .containsEntry("source_id", mysqlTargetId)
                .containsEntry("schema_name", MYSQL_WIDE_TGT)
                .containsEntry("physical_name", "WideCustomers");
        assertThat(outgoingEdges(wideId, physicalFirst)).hasSize(5);

        // Rebuild: ownership is recognized for the MySQL target; rows are replaced.
        try (Connection mysql = mysqlConnection()) {
            try (Statement statement = mysql.createStatement()) {
                statement.executeUpdate("INSERT INTO `" + MYSQL_WIDE_SRC + "`.`customers_src`"
                        + " (id, name, email, phone) VALUES (4, 'Dave', 'dave@example.com', '13600136000')");
                statement.executeUpdate("INSERT INTO `" + MYSQL_WIDE_SRC + "`.`orders_src`"
                        + " (id, customer_id, amount) VALUES (105, 4, 5.00)");
            }
        }
        UUID secondRun = triggerBuild(wideId);
        Map<String, Object> secondBuild = awaitTerminal(wideId, secondRun);
        assertThat(secondBuild).containsEntry("status", "SUCCEEDED");
        assertThat(((Number) secondBuild.get("rowsWritten")).longValue()).isEqualTo(4L);
        assertThat(materializedAssetId(wideId)).isEqualTo(physicalFirst);
        try (Connection mysql = mysqlConnection()) {
            assertThat(countMysqlRows(mysql, MYSQL_WIDE_TGT, "WideCustomers")).isEqualTo(4L);
        }

        // Retarget: new materialized target, old target stays, lineage is replaced.
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/governance/models/" + wideId,
                Map.of("targetTableName", "WideCustomersV2"),
                adminToken);
        assertThat(updated.getStatusCode()).as("retarget: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        UUID thirdRun = triggerBuild(wideId);
        Map<String, Object> thirdBuild = awaitTerminal(wideId, thirdRun);
        assertThat(thirdBuild).containsEntry("status", "SUCCEEDED");
        assertThat(((Number) thirdBuild.get("rowsWritten")).longValue()).isEqualTo(4L);
        UUID physicalSecond = materializedAssetId(wideId);
        assertThat(physicalSecond).isNotNull().isNotEqualTo(physicalFirst);
        assertThat(outgoingEdges(wideId, physicalFirst)).isEmpty();
        assertThat(outgoingEdges(wideId, physicalSecond)).hasSize(5);
        try (Connection mysql = mysqlConnection()) {
            assertThat(countMysqlRows(mysql, MYSQL_WIDE_TGT, "WideCustomersV2")).isEqualTo(4L);
            assertThat(countMysqlRows(mysql, MYSQL_WIDE_TGT, "WideCustomers")).isEqualTo(4L);
        }

        // Unknown occupied target is refused with 409 (no overwrite, no build row).
        String occupied = "occupied_" + UUID.randomUUID().toString().substring(0, 8);
        try (Connection mysql = mysqlConnection()) {
            try (Statement statement = mysql.createStatement()) {
                statement.execute("CREATE TABLE `" + MYSQL_WIDE_TGT + "`.`" + occupied + "`"
                        + " (id BIGINT) COMMENT='未知占用表'");
                statement.execute("INSERT INTO `" + MYSQL_WIDE_TGT + "`.`" + occupied + "` (id)"
                        + " VALUES (42)");
            }
        }
        Map<String, Object> auxBody = new LinkedHashMap<>();
        auxBody.put("code", unique("wide_real_mysql_aux"));
        auxBody.put("name", "占用目标宽表");
        auxBody.put("assetType", "WIDE_TABLE");
        auxBody.put("description", "MySQL宽表占用测试");
        auxBody.put("enabled", true);
        auxBody.put("definitionSql", "select 1 as x");
        auxBody.put("targetSourceId", mysqlTargetId);
        auxBody.put("targetSchemaName", MYSQL_WIDE_TGT);
        auxBody.put("targetTableName", occupied);
        auxBody.put("fields", List.of(WideTableTestSupport.field("x", "BIGINT", "测试列")));
        ResponseEntity<Map<String, Object>> auxCreated =
                post(restTemplate, "/api/v1/governance/models", auxBody, adminToken);
        assertThat(auxCreated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID auxId = UUID.fromString((String) auxCreated.getBody().get("id"));
        modelIds.add(auxId);
        ResponseEntity<Map<String, Object>> rejected = post(
                restTemplate, "/api/v1/governance/models/" + auxId + "/build", null, adminToken);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(String.valueOf(rejected.getBody().get("message")))
                .contains("already exists")
                .contains(occupied);
        try (Connection mysql = mysqlConnection()) {
            assertThat(countMysqlRows(mysql, MYSQL_WIDE_TGT, occupied)).isEqualTo(1L);
        }
        assertThat(count("SELECT COUNT(*) FROM gov_wide_table_build WHERE asset_id = ?", auxId)).isZero();
    }

    // ------------------------------------------------------------------
    // Fixtures / helpers
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // lower_case_table_names=1 MySQL server
    // ------------------------------------------------------------------

    @Test
    void lowerCaseTableNamesServerResolvesActualNamesForCollectionAndWideOwnership() throws Exception {
        String lciUrl = System.getenv("COMMONBASE_TEST_MYSQL_LCI_URL");
        Assumptions.assumeTrue(
                lciUrl != null && !lciUrl.isBlank(),
                "set COMMONBASE_TEST_MYSQL_LCI_URL (lctn=1 server) to run lower_case_table_names acceptance");
        String lciUser = envOrDefault("COMMONBASE_TEST_MYSQL_LCI_USERNAME", "root");
        String lciPassword = envOrDefault("COMMONBASE_TEST_MYSQL_LCI_PASSWORD", "cb_t82_lci_root_pw");
        try (Connection connection = mysqlConnection(lciUrl, lciUser, lciPassword);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(
                        "SELECT VERSION(), @@lower_case_table_names, @@character_set_server")) {
            if (rs.next()) {
                System.out.println("REALMYSQL lci1 version=" + rs.getString(1)
                        + " lower_case_table_names=" + rs.getInt(2)
                        + " character_set_server=" + rs.getString(3));
            }
        }
        List<String> lciDatabases = List.of("r82_lci_src", "r82_lci_tgt");
        try {
            for (String database : lciDatabases) {
                try (Connection connection = mysqlConnection(lciUrl, lciUser, lciPassword);
                        Statement statement = connection.createStatement()) {
                    statement.execute("DROP DATABASE IF EXISTS `" + database + "`");
                    statement.execute("CREATE DATABASE `" + database + "` CHARACTER SET utf8mb4"
                            + " COLLATE utf8mb4_0900_ai_ci");
                }
            }
            try (Connection mysql = mysqlConnection(lciUrl, lciUser, lciPassword);
                    Statement statement = mysql.createStatement()) {
                statement.execute("CREATE TABLE `r82_lci_src`.`lci_people` ("
                        + "id BIGINT NOT NULL PRIMARY KEY, full_name VARCHAR(64) NOT NULL,"
                        + " age INT NOT NULL) COMMENT='LCI客户来源表'");
                statement.execute("INSERT INTO `r82_lci_src`.`lci_people` (id, full_name, age)"
                        + " VALUES (1, 'LciOne', 10), (2, 'LciTwo', 20)");
                statement.execute("CREATE TABLE `r82_lci_src`.`lci_case` ("
                        + "id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(32) NOT NULL) COMMENT='LCI大小写来源表'");
                statement.execute("INSERT INTO `r82_lci_src`.`lci_case` (id, name)"
                        + " VALUES (1, 'lci-case')");
                // On a lower_case_table_names=1 server the physical target table
                // name is stored lower-case even when created with mixed case.
                statement.execute("CREATE TABLE `r82_lci_tgt`.`CaseLci` ("
                        + "`ID` BIGINT NOT NULL PRIMARY KEY, `NAME` VARCHAR(32) NOT NULL) COMMENT='LCI大小写目标表'");
            }
            long lciSourceId = createDataSource("MYSQL", lciUrl, lciUser, lciPassword);
            long lciTargetId = createDataSource("MYSQL", lciUrl, lciUser, lciPassword);
            CollectionTestSupport.syncSource(restTemplate, adminToken, lciSourceId, "r82_lci_src");
            UUID peopleAsset = findPhysicalAssetId(lciSourceId, "r82_lci_src", "lci_people");
            UUID caseAsset = findPhysicalAssetId(lciSourceId, "r82_lci_src", "lci_case");

            // Auto-created target configured as "PeopleCopy" is physically "peoplecopy".
            UUID peopleCollection = createCollection(peopleAsset, lciTargetId, "r82_lci_tgt", "PeopleCopy", true);
            assertThat(runAndAwait(peopleCollection))
                    .containsEntry("status", "SUCCEEDED")
                    .containsEntry("rowsWritten", 2);
            try (Connection mysql = mysqlConnection(lciUrl, lciUser, lciPassword)) {
                assertThat(mysqlTableCount(mysql, "r82_lci_tgt", "peoplecopy")).isEqualTo(1L);
                assertThat(countMysqlRows(mysql, "r82_lci_tgt", "peoplecopy")).isEqualTo(2L);
                // Existing mixed-case target table (physically "caselci") with
                // upper-case target columns is resolved case-insensitively.
                UUID caseCollection = createCollection(caseAsset, lciTargetId, "r82_lci_tgt", "CaseLci", true);
                assertThat(runAndAwait(caseCollection))
                        .containsEntry("status", "SUCCEEDED")
                        .containsEntry("rowsWritten", 1);
                try (Statement statement = mysql.createStatement();
                        ResultSet rs = statement.executeQuery(
                                "SELECT `ID`, `NAME` FROM `r82_lci_tgt`.`caselci`")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong("ID")).isEqualTo(1L);
                    assertThat(rs.getString("NAME")).isEqualTo("lci-case");
                    assertThat(rs.next()).isFalse();
                }
            }

            // Wide table on lctn=1: configured mixed-case target "WideLci" is
            // physically "widelci"; the second build must recognize ownership of
            // that lower-case physical asset.
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("code", unique("wide_lci"));
            body.put("name", "LCI宽表");
            body.put("assetType", "WIDE_TABLE");
            body.put("description", "大小写验收");
            body.put("enabled", true);
            body.put("definitionSql", "select id, full_name as name, age as score from r82_lci_src.lci_people");
            body.put("targetSourceId", lciTargetId);
            body.put("targetSchemaName", "r82_lci_tgt");
            body.put("targetTableName", "WideLci");
            body.put("fields", List.of(
                    WideTableTestSupport.field("id", "BIGINT", "主键"),
                    WideTableTestSupport.field("name", "VARCHAR(64)", "姓名"),
                    WideTableTestSupport.field("score", "INT", "分值")));
            ResponseEntity<Map<String, Object>> created =
                    post(restTemplate, "/api/v1/governance/models", body, adminToken);
            assertThat(created.getStatusCode()).as("create LCI wide table: %s", created.getBody())
                    .isEqualTo(HttpStatus.CREATED);
            UUID wideId = UUID.fromString((String) created.getBody().get("id"));
            modelIds.add(wideId);

            UUID firstRun = triggerBuild(wideId);
            Map<String, Object> firstBuild = awaitTerminal(wideId, firstRun);
            assertThat(firstBuild).containsEntry("status", "SUCCEEDED");
            assertThat(((Number) firstBuild.get("rowsWritten")).longValue()).isEqualTo(2L);
            UUID materialized = materializedAssetId(wideId);
            assertThat(materialized).isNotNull();
            assertThat(jdbcTemplate.queryForMap(
                    "select asset_type, source_id, schema_name, physical_name from gov_asset where id = ?",
                    materialized))
                    .containsEntry("asset_type", "PHYSICAL_TABLE")
                    .containsEntry("source_id", lciTargetId)
                    .containsEntry("schema_name", "r82_lci_tgt")
                    .containsEntry("physical_name", "widelci");
            assertThat(outgoingEdges(wideId, materialized)).hasSize(3);
            try (Connection mysql = mysqlConnection(lciUrl, lciUser, lciPassword)) {
                assertThat(mysqlTableCount(mysql, "r82_lci_tgt", "widelci")).isEqualTo(1L);
                assertThat(mysqlEngine(mysql, "r82_lci_tgt", "widelci")).isEqualToIgnoringCase("InnoDB");
                assertThat(mysqlTableComment(mysql, "r82_lci_tgt", "widelci")).isEqualTo("LCI宽表 - 大小写验收");
                assertThat(countMysqlRows(mysql, "r82_lci_tgt", "widelci")).isEqualTo(2L);
                try (Statement statement = mysql.createStatement()) {
                    statement.executeUpdate("INSERT INTO `r82_lci_src`.`lci_people` (id, full_name, age)"
                            + " VALUES (3, 'LciThree', 30)");
                }
            }
            UUID secondRun = triggerBuild(wideId);
            Map<String, Object> secondBuild = awaitTerminal(wideId, secondRun);
            assertThat(secondBuild).containsEntry("status", "SUCCEEDED");
            assertThat(((Number) secondBuild.get("rowsWritten")).longValue()).isEqualTo(3L);
            assertThat(materializedAssetId(wideId)).isEqualTo(materialized);
            try (Connection mysql = mysqlConnection(lciUrl, lciUser, lciPassword)) {
                assertThat(countMysqlRows(mysql, "r82_lci_tgt", "widelci")).isEqualTo(3L);
            }
        } finally {
            for (String database : lciDatabases) {
                try (Connection connection = mysqlConnection(lciUrl, lciUser, lciPassword);
                        Statement statement = connection.createStatement()) {
                    statement.execute("DROP DATABASE IF EXISTS `" + database + "`");
                } catch (Exception ignored) {
                    // best effort cleanup of the dedicated LCI test databases
                }
            }
        }
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is not set");
        }
        return value.trim();
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private Connection mysqlConnection() throws Exception {
        return mysqlConnection(mysqlUrl, mysqlUser, mysqlPassword);
    }

    private static Connection mysqlConnection(String url, String user, String password) throws Exception {
        Properties properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("tinyInt1isBit", "false");
        properties.setProperty("yearIsDateType", "false");
        return DriverManager.getConnection(url, properties);
    }

    private void createMysqlDatabase(String name) throws Exception {
        try (Connection connection = mysqlConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + name + "`");
            statement.execute("CREATE DATABASE `" + name + "` CHARACTER SET utf8mb4"
                    + " COLLATE utf8mb4_0900_ai_ci");
        }
        mysqlDatabases.add(name);
    }

    private long createDataSource(String sourceType, String jdbcUrl, String username, String password) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", unique("real-" + sourceType.toLowerCase()));
        payload.put("name", "Real MySQL " + sourceType);
        payload.put("sourceType", sourceType);
        payload.put("jdbcUrl", jdbcUrl);
        payload.put("username", username);
        payload.put("password", password);
        payload.put("description", "task-82 real MySQL acceptance data source");
        payload.put("enabled", true);
        ResponseEntity<Map<String, Object>> response =
                post(restTemplate, "/api/v1/governance/data-sources", payload, adminToken);
        assertThat(response.getStatusCode()).as("create %s data source: %s", sourceType, response.getBody())
                .isEqualTo(HttpStatus.CREATED);
        long id = ((Number) response.getBody().get("id")).longValue();
        dataSourceIds.add(id);
        return id;
    }

    private UUID createCollection(
            UUID sourceAssetId,
            long targetSourceId,
            String targetSchema,
            String targetTable,
            boolean createTarget) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/collections",
                CollectionTestSupport.collectionBody(
                        unique("real-col"), "真实MySQL采集", null, sourceAssetId, targetSourceId,
                        targetSchema, targetTable, "FULL_OVERWRITE", createTarget, true),
                adminToken);
        assertThat(created.getStatusCode()).as("create collection: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID id = UUID.fromString((String) created.getBody().get("id"));
        createdCollections.add(id);
        return id;
    }

    private Map<String, Object> runAndAwait(UUID collectionId) {
        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate,
                "/api/v1/governance/collections/" + collectionId + "/run",
                Map.of(),
                adminToken);
        assertThat(triggered.getStatusCode()).as("run trigger: %s", triggered.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID runId = UUID.fromString((String) triggered.getBody().get("runId"));
        return CollectionTestSupport.awaitCollectionRun(restTemplate, adminToken, collectionId, runId);
    }

    private UUID findPhysicalAssetId(long sourceId, String schema, String physicalName) {
        UUID id = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_asset WHERE source_id = ? AND schema_name = ?"
                        + " AND physical_name = ? AND asset_type = 'PHYSICAL_TABLE'",
                UUID.class,
                sourceId,
                schema,
                physicalName);
        assertThat(id).as("PHYSICAL_TABLE asset %s.%s", schema, physicalName).isNotNull();
        return id;
    }

    private String columnCanonicalType(UUID assetId, String columnName) {
        return jdbcTemplate.queryForObject(
                "SELECT data_type FROM gov_column WHERE asset_id = ? AND name = ?",
                String.class,
                assetId,
                columnName);
    }

    private String columnCanonicalType(long sourceId, String schema, String table, String columnName) {
        return jdbcTemplate.queryForObject(
                "SELECT c.data_type FROM gov_column c JOIN gov_asset a ON a.id = c.asset_id"
                        + " WHERE a.source_id = ? AND a.schema_name = ? AND a.physical_name = ?"
                        + " AND c.name = ?",
                String.class,
                sourceId,
                schema,
                table,
                columnName);
    }

    private void commentPgTable(String table, String tableComment, List<String> columns) {
        jdbcTemplate.execute("COMMENT ON TABLE " + PG_SRC + "." + table + " IS '"
                + tableComment.replace("'", "''") + "'");
        for (String column : columns) {
            jdbcTemplate.execute("COMMENT ON COLUMN " + PG_SRC + "." + table + "." + column
                    + " IS '" + column + " column'");
        }
    }

    private static String mysqlColumnType(Connection connection, String db, String table, String column)
            throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COLUMN_TYPE FROM information_schema.columns WHERE table_schema = ?"
                        + " AND table_name = ? AND column_name = ?")) {
            statement.setString(1, db);
            statement.setString(2, table);
            statement.setString(3, column);
            try (ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).as("column %s.%s.%s", db, table, column).isTrue();
                return rs.getString(1);
            }
        }
    }

    private static String mysqlEngine(Connection connection, String db, String table) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT engine FROM information_schema.tables WHERE table_schema = ? AND table_name = ?")) {
            statement.setString(1, db);
            statement.setString(2, table);
            try (ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).as("table %s.%s", db, table).isTrue();
                return rs.getString(1);
            }
        }
    }

    private static String mysqlTableComment(Connection connection, String db, String table)
            throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT table_comment FROM information_schema.tables WHERE table_schema = ?"
                        + " AND table_name = ?")) {
            statement.setString(1, db);
            statement.setString(2, table);
            try (ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                return rs.getString(1);
            }
        }
    }

    private static String mysqlColumnComment(
            Connection connection, String db, String table, String column) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT column_comment FROM information_schema.columns WHERE table_schema = ?"
                        + " AND table_name = ? AND column_name = ?")) {
            statement.setString(1, db);
            statement.setString(2, table);
            statement.setString(3, column);
            try (ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                return rs.getString(1);
            }
        }
    }

    private static long countMysqlRows(Connection connection, String db, String table) throws Exception {
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM `" + db + "`.`" + table + "`")) {
            assertThat(rs.next()).isTrue();
            return rs.getLong(1);
        }
    }

    private static long mysqlTableCount(Connection connection, String db, String table) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = ? AND table_name = ?")) {
            statement.setString(1, db);
            statement.setString(2, table);
            try (ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                return rs.getLong(1);
            }
        }
    }

    private UUID triggerBuild(UUID assetId) {
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/models/" + assetId + "/build", null, adminToken);
        assertThat(response.getStatusCode()).as("build trigger: %s", response.getBody())
                .isEqualTo(HttpStatus.CREATED);
        return UUID.fromString((String) response.getBody().get("runId"));
    }

    private Map<String, Object> awaitTerminal(UUID assetId, UUID runId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        Map<String, Object> last = null;
        while (System.nanoTime() < deadline) {
            ResponseEntity<Map<String, Object>> history = get(
                    restTemplate,
                    "/api/v1/governance/models/" + assetId + "/builds?page=1&size=20",
                    adminToken);
            if (history.getStatusCode() == HttpStatus.OK) {
                for (Object item : (List<?>) history.getBody().get("items")) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> build = (Map<String, Object>) item;
                    if (runId.toString().equals(build.get("runId"))) {
                        last = build;
                    }
                }
                if (last != null) {
                    String status = String.valueOf(last.get("status"));
                    if (!"QUEUED".equals(status) && !"RUNNING".equals(status)
                            && schedulerRunTerminal(runId)) {
                        return last;
                    }
                }
            }
            Thread.sleep(200L);
        }
        throw new AssertionError("wide table build " + runId + " did not finish; last=" + last);
    }

    private boolean schedulerRunTerminal(UUID runId) {
        List<String> statuses = jdbcTemplate.queryForList(
                "select status from sched_task_run where run_id = ?", String.class, runId);
        if (statuses.isEmpty()) {
            return false;
        }
        String status = statuses.get(0);
        return !"QUEUED".equals(status) && !"RUNNING".equals(status);
    }

    private UUID materializedAssetId(UUID modelId) {
        return jdbcTemplate.queryForObject(
                "select materialized_asset_id from gov_asset where id = ?", UUID.class, modelId);
    }

    private List<Map<String, Object>> outgoingEdges(UUID assetId, UUID physicalAssetId) {
        return jdbcTemplate.queryForList(
                "select e.source_id, e.target_id, fc.name as field_name, pc.name as physical_name"
                        + " from gov_lineage_edge e"
                        + " join gov_column fc on fc.id = e.source_id"
                        + " join gov_column pc on pc.id = e.target_id"
                        + " where e.origin = 'WIDE_TABLE' and e.source_type = 'COLUMN'"
                        + " and e.target_type = 'COLUMN' and fc.asset_id = ? and pc.asset_id = ?"
                        + " order by fc.name",
                assetId,
                physicalAssetId);
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }
}
