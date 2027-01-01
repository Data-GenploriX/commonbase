package io.github.datagenplorix.commonbase.governance.wide;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.createRole;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.createUser;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.items;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.total;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;
import io.github.datagenplorix.commonbase.governance.model.GovernanceIntegrationTest;
import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;

/**
 * Phase 7C wide-table materialization against a real PostgreSQL target:
 * full rebuild through a temporary table, ownership protection (409), failure
 * preserving the old target table and cleaning the temporary table, target
 * metadata refresh + materialized-asset association, table/column comments,
 * build history, audit, scheduler manual task and permission checks.
 */
@GovernanceIntegrationTest
class WideTableBuildIntegrationTest {

    private static final String SOURCE_SQL = "select c.id, c.name, c.email, c.phone, count(o.id) as order_count"
            + " from wide_src.customers_src c left join wide_src.orders_src o on o.customer_id = c.id"
            + " group by c.id, c.name, c.email, c.phone";

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordCipher passwordCipher;

    @Autowired
    private WideTableBuildService wideTableBuildService;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private long sourceId;
    private UUID wideId;
    private String targetTable;
    private String wideCode;
    private final Map<String, UUID> fieldIdsByName = new LinkedHashMap<>();
    private final Map<String, UUID> customerColumns = new LinkedHashMap<>();
    private final Map<String, UUID> orderColumns = new LinkedHashMap<>();
    private final List<UUID> modelIds = new ArrayList<>();
    private final List<Long> dataSourceIds = new ArrayList<>();
    private final List<Long> userIds = new ArrayList<>();
    private final List<String> usernames = new ArrayList<>();
    private final List<Long> roleIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        WideTableTestSupport.createSourceSchema(jdbcTemplate);
        WideTableTestSupport.createTargetSchema(jdbcTemplate);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        sourceId = WideTableTestSupport.insertPostgresSource(
                jdbcTemplate, passwordCipher, testJdbcUrl, testDbUsername, testDbPassword, unique("wide-src"));
        dataSourceIds.add(sourceId);

        WideTableTestSupport.PhysicalAsset customers = WideTableTestSupport.insertPhysicalAsset(
                jdbcTemplate,
                sourceId,
                unique("wide-customers-src"),
                WideTableTestSupport.SRC_SCHEMA,
                "customers_src",
                "PHYSICAL_TABLE",
                List.of(
                        new String[] {"id", "BIGINT"},
                        new String[] {"name", "VARCHAR(64)"},
                        new String[] {"email", "VARCHAR(128)"},
                        new String[] {"phone", "VARCHAR(32)"}));
        customerColumns.putAll(customers.columns());
        WideTableTestSupport.PhysicalAsset orders = WideTableTestSupport.insertPhysicalAsset(
                jdbcTemplate,
                sourceId,
                unique("wide-orders-src"),
                WideTableTestSupport.SRC_SCHEMA,
                "orders_src",
                "PHYSICAL_TABLE",
                List.of(
                        new String[] {"id", "BIGINT"},
                        new String[] {"customer_id", "BIGINT"},
                        new String[] {"amount", "NUMERIC(12,2)"}));
        orderColumns.putAll(orders.columns());

        targetTable = "wide_customers_" + suffix;
        wideCode = "wide_customers_" + suffix;
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/models",
                wideTablePayload(
                        wideCode, "客户宽表", true, SOURCE_SQL,
                        sourceId, WideTableTestSupport.TGT_SCHEMA, targetTable,
                        List.of(
                                WideTableTestSupport.field("id", "BIGINT", "客户主键", customerColumns.get("id")),
                                WideTableTestSupport.field("name", "VARCHAR(64)", "客户名称", customerColumns.get("name")),
                                WideTableTestSupport.field("email", "VARCHAR(128)", "客户邮箱", customerColumns.get("email")),
                                WideTableTestSupport.field("phone", "VARCHAR(32)", "客户手机号", customerColumns.get("phone")),
                                WideTableTestSupport.field("order_count", "BIGINT", "订单数量", orderColumns.get("id")))),
                adminToken);
        assertThat(created.getStatusCode()).as("create wide table: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        wideId = uuidOf(created, "id");
        modelIds.add(wideId);
        for (Object entry : (List<?>) created.getBody().get("fields")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> field = (Map<String, Object>) entry;
            fieldIdsByName.put((String) field.get("name"), UUID.fromString((String) field.get("id")));
        }
    }

    @AfterEach
    void cleanup() {
        for (UUID modelId : modelIds) {
            WideTableTestSupport.cleanupScheduler(jdbcTemplate, "gov.wide-table." + modelId);
            WideTableTestSupport.cleanupModelAsset(jdbcTemplate, modelId);
        }
        modelIds.clear();
        for (Long dataSourceId : dataSourceIds) {
            WideTableTestSupport.cleanupSource(jdbcTemplate, dataSourceId);
        }
        dataSourceIds.clear();
        AnalyticsTestSupport.cleanupUserAndRole(jdbcTemplate, userIds, usernames, roleIds);
        userIds.clear();
        usernames.clear();
        roleIds.clear();
        WideTableTestSupport.dropSchemas(jdbcTemplate);
    }

    @Test
    void materializesTargetRefreshesMetadataAndAssociatesPhysicalAsset() throws Exception {
        ResponseEntity<Map<String, Object>> triggered = triggerBuild(wideId);
        Map<String, Object> body = triggered.getBody();
        assertThat(body).isNotNull();
        UUID runId = uuidOf(triggered, "runId");
        String taskCode = "gov.wide-table." + wideId;
        assertThat(body)
                .containsEntry("assetId", wideId.toString())
                .containsEntry("taskCode", taskCode)
                .containsEntry("targetSchemaName", WideTableTestSupport.TGT_SCHEMA)
                .containsEntry("targetTableName", targetTable)
                .containsEntry("createdBy", "test-admin");
        assertThat(((Number) body.get("targetSourceId")).longValue()).isEqualTo(sourceId);
        assertThat(body.get("status")).isIn("QUEUED", "RUNNING", "SUCCEEDED");

        Map<String, Object> build = awaitTerminal(wideId, runId);
        assertThat(build)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("assetId", wideId.toString())
                .containsEntry("targetSchemaName", WideTableTestSupport.TGT_SCHEMA)
                .containsEntry("targetTableName", targetTable);
        assertThat(((Number) build.get("rowsWritten")).longValue()).isEqualTo(3L);
        assertThat(build.get("errorMessage")).isNull();
        assertThat(build.get("startedAt")).isNotNull();
        assertThat(build.get("finishedAt")).isNotNull();
        assertThat(build.get("createdAt")).isNotNull();

        // Real target table contents.
        assertThat(count("select count(*) from wide_tgt." + targetTable)).isEqualTo(3L);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "select id, name, email, phone, order_count from wide_tgt." + targetTable + " order by id");
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0)).containsEntry("name", "Alice").containsEntry("order_count", 2L);
        assertThat(rows.get(1)).containsEntry("name", "Bob");
        assertThat(rows.get(1).get("phone")).isNull();
        assertThat(rows.get(2)).containsEntry("order_count", 1L);

        // Table and column comments were applied before the switch.
        String expectedTableComment = "客户宽表 - Phase 7 宽表物化测试";
        assertThat(tableComment(WideTableTestSupport.TGT_SCHEMA, targetTable))
                .isEqualTo(expectedTableComment);
        assertThat(columnComment(WideTableTestSupport.TGT_SCHEMA, targetTable, "email"))
                .isEqualTo("客户邮箱");
        assertThat(columnComment(WideTableTestSupport.TGT_SCHEMA, targetTable, "order_count"))
                .isEqualTo("订单数量");

        // Temporary tables (build and swap) are gone.
        assertThat(tempTableCount()).isZero();

        // Target metadata was refreshed and the physical asset associated.
        Map<String, Object> wideRow = jdbcTemplate.queryForMap(
                "select materialized_asset_id, materialized_at from gov_asset where id = ?", wideId);
        UUID physicalAssetId = (UUID) wideRow.get("materialized_asset_id");
        assertThat(physicalAssetId).isNotNull();
        assertThat(wideRow.get("materialized_at")).isNotNull();
        Map<String, Object> physicalAsset = jdbcTemplate.queryForMap(
                "select asset_type, source_id, schema_name, physical_name, source_comment"
                        + " from gov_asset where id = ?",
                physicalAssetId);
        assertThat(physicalAsset)
                .containsEntry("asset_type", "PHYSICAL_TABLE")
                .containsEntry("source_id", sourceId)
                .containsEntry("schema_name", WideTableTestSupport.TGT_SCHEMA)
                .containsEntry("physical_name", targetTable)
                .containsEntry("source_comment", expectedTableComment);
        assertThat(count("select count(*) from gov_column where asset_id = ? and active = true", physicalAssetId))
                .isEqualTo(5L);
        assertThat(jdbcTemplate.queryForObject(
                "select source_comment from gov_column where asset_id = ? and name = 'email'",
                String.class,
                physicalAssetId)).isEqualTo("客户邮箱");
        assertThat(jdbcTemplate.queryForObject(
                "select source_comment from gov_column where asset_id = ? and name = 'order_count'",
                String.class,
                physicalAssetId)).isEqualTo("订单数量");

        // Audit summary (completed) and scheduler manual-only task/run.
        assertThat(count(
                "select count(*) from audit_log where action = 'GOV_WIDE_TABLE_BUILD'"
                        + " and resource_type = 'model' and resource_id = ? and result = 'success'"
                        + " and detail like ? and detail like '%stage=completed%'"
                        + " and detail like '%rowsWritten=3%' and detail like ?",
                wideId.toString(),
                "%runId=" + runId + "%",
                "%physicalAssetId=" + physicalAssetId + "%")).isEqualTo(1L);
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "select handler_type, cron_expression, params, timeout_seconds"
                        + " from sched_task_definition where code = ?",
                taskCode);
        assertThat(task).containsEntry("handler_type", "governance.wide-table-build");
        assertThat(task.get("cron_expression")).isNull();
        // The manual build task carries the finite default timeout so the
        // scheduler bounds the run and target DDL/DML statements get a query
        // timeout.
        assertThat(((Number) task.get("timeout_seconds")).intValue())
                .isEqualTo(WideTableBuildService.DEFAULT_BUILD_TIMEOUT_SECONDS)
                .isEqualTo(3600);
        assertThat(jdbcTemplate.queryForObject(
                "select status from sched_task_run where run_id = ?", String.class, runId))
                .isEqualTo("SUCCEEDED");

        // Build history exposes the run.
        ResponseEntity<Map<String, Object>> history = get(
                restTemplate, "/api/v1/governance/models/" + wideId + "/builds?page=1&size=10", adminToken);
        assertThat(total(history)).isEqualTo(1L);
        assertThat(items(history).get(0))
                .containsEntry("runId", runId.toString())
                .containsEntry("status", "SUCCEEDED");
    }

    @Test
    void rebuildReplacesRowsAndReusesThePhysicalAssetAssociation() throws Exception {
        UUID firstRun = uuidOf(triggerBuild(wideId), "runId");
        Map<String, Object> firstBuild = awaitTerminal(wideId, firstRun);
        assertThat(firstBuild).containsEntry("status", "SUCCEEDED");
        UUID firstPhysicalAssetId = materializedAssetId(wideId);
        Instant firstMaterializedAt = materializedAt(wideId);
        assertThat(firstPhysicalAssetId).isNotNull();

        jdbcTemplate.update("insert into wide_src.customers_src (id, name, email, phone)"
                + " values (4, 'Dave', 'dave@example.com', '13600136000')");
        jdbcTemplate.update("insert into wide_src.orders_src (id, customer_id, amount)"
                + " values (105, 4, 5.00)");

        UUID secondRun = uuidOf(triggerBuild(wideId), "runId");
        Map<String, Object> secondBuild = awaitTerminal(wideId, secondRun);
        assertThat(secondBuild).containsEntry("status", "SUCCEEDED");
        assertThat(((Number) secondBuild.get("rowsWritten")).longValue()).isEqualTo(4L);
        assertThat(count("select count(*) from wide_tgt." + targetTable)).isEqualTo(4L);
        assertThat(jdbcTemplate.queryForObject(
                "select name from wide_tgt." + targetTable + " where id = 4", String.class))
                .isEqualTo("Dave");

        // Same physical asset (stable UUID by natural key) re-associated.
        assertThat(materializedAssetId(wideId)).isEqualTo(firstPhysicalAssetId);
        assertThat(materializedAt(wideId)).isAfterOrEqualTo(firstMaterializedAt);
        assertThat(count(
                "select count(*) from gov_asset where source_id = ? and schema_name = ? and physical_name = ?"
                        + " and asset_type = 'PHYSICAL_TABLE'",
                sourceId,
                WideTableTestSupport.TGT_SCHEMA,
                targetTable)).isEqualTo(1L);
        assertThat(tempTableCount()).isZero();

        ResponseEntity<Map<String, Object>> history = get(
                restTemplate, "/api/v1/governance/models/" + wideId + "/builds?page=1&size=10", adminToken);
        assertThat(total(history)).isEqualTo(2L);
        assertThat(items(history).get(0))
                .containsEntry("runId", secondRun.toString())
                .containsEntry("status", "SUCCEEDED");
        assertThat(items(history).get(1)).containsEntry("runId", firstRun.toString());
    }

    @Test
    void failedRebuildKeepsOldTargetAndCleansTemporaryTable() throws Exception {
        UUID firstRun = uuidOf(triggerBuild(wideId), "runId");
        assertThat(awaitTerminal(wideId, firstRun)).containsEntry("status", "SUCCEEDED");
        UUID physicalAssetId = materializedAssetId(wideId);
        Instant firstMaterializedAt = materializedAt(wideId);
        assertThat(count("select count(*) from wide_tgt." + targetTable)).isEqualTo(3L);

        // A read-only query that fails at execution time (missing relation).
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/governance/models/" + wideId,
                mapOf("definitionSql", "select id from wide_src.missing_table_xyz"),
                adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);

        UUID failedRun = uuidOf(triggerBuild(wideId), "runId");
        Map<String, Object> failedBuild = awaitTerminal(wideId, failedRun);
        assertThat(failedBuild).containsEntry("status", "FAILED");
        assertThat(failedBuild.get("errorMessage")).isNotNull();
        String error = String.valueOf(failedBuild.get("errorMessage"));
        // Target database errors are redacted to a self-generated summary and
        // SQLState only: 42P01 (undefined table), no driver message/table text.
        assertThat(error).contains("SQLState").contains("42P01");
        assertThat(error).doesNotContain("missing_table_xyz").doesNotContain("password");

        // Old target table and its data are preserved; the temporary table is gone.
        assertThat(count("select count(*) from wide_tgt." + targetTable)).isEqualTo(3L);
        assertThat(tableComment(WideTableTestSupport.TGT_SCHEMA, targetTable))
                .isEqualTo("客户宽表 - Phase 7 宽表物化测试");
        assertThat(tempTableCount()).isZero();
        assertThat(materializedAssetId(wideId)).isEqualTo(physicalAssetId);
        assertThat(materializedAt(wideId)).isEqualTo(firstMaterializedAt);
        // No metadata sync ran for the failed build.
        assertThat(count("select count(*) from gov_metadata_sync_run where source_id = ?", sourceId))
                .isEqualTo(1L);

        assertThat(count(
                "select count(*) from audit_log where action = 'GOV_WIDE_TABLE_BUILD'"
                        + " and resource_type = 'model' and resource_id = ? and result = 'failed'"
                        + " and detail like ? and detail like '%status=FAILED%'",
                wideId.toString(),
                "%runId=" + failedRun + "%")).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "select status from sched_task_run where run_id = ?", String.class, failedRun))
                .isEqualTo("FAILED");
    }

    @Test
    void refusesExistingUnknownTargetWith409() throws Exception {
        String occupiedTable = "occupied_" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.execute("create table wide_tgt." + occupiedTable + " (id bigint)");
        jdbcTemplate.execute("comment on table wide_tgt." + occupiedTable + " is '未知占用表'");
        jdbcTemplate.execute("comment on column wide_tgt." + occupiedTable + ".id is '占用表主键'");
        jdbcTemplate.update("insert into wide_tgt." + occupiedTable + " (id) values (42)");

        UUID otherWide = createWideTable(
                "占用目标宽表",
                "select 1 as x",
                sourceId,
                WideTableTestSupport.TGT_SCHEMA,
                occupiedTable,
                List.of(WideTableTestSupport.field("x", "BIGINT", "测试列")));
        ResponseEntity<Map<String, Object>> rejected = post(
                restTemplate, "/api/v1/governance/models/" + otherWide + "/build", null, adminToken);
        assertError(rejected, HttpStatus.CONFLICT, "conflict");
        assertThat((String) rejected.getBody().get("message"))
                .contains("already exists")
                .contains(occupiedTable);
        assertThat(count("select count(*) from gov_wide_table_build where asset_id = ?", otherWide)).isZero();
        assertThat(count(
                "select count(*) from sched_task_definition where code = ?", "gov.wide-table." + otherWide))
                .isZero();
        assertThat(count("select count(*) from wide_tgt." + occupiedTable)).isEqualTo(1L);

        // A wide table whose previous materialization points at another target
        // is still refused when the new target already exists.
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/governance/models/" + wideId,
                mapOf("targetTableName", occupiedTable),
                adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> retargeted = post(
                restTemplate, "/api/v1/governance/models/" + wideId + "/build", null, adminToken);
        assertError(retargeted, HttpStatus.CONFLICT, "conflict");
        assertThat((String) retargeted.getBody().get("message")).contains("already exists");
        assertThat(count("select count(*) from wide_tgt." + occupiedTable)).isEqualTo(1L);
    }

    @Test
    void validatesMaterializationPrerequisites() throws Exception {
        // LOGICAL_MODEL cannot be materialized.
        Map<String, Object> logical = new LinkedHashMap<>();
        logical.put("code", unique("logical_build"));
        logical.put("name", "逻辑模型");
        logical.put("assetType", "LOGICAL_MODEL");
        logical.put("enabled", true);
        logical.put("definitionSql", "select 1 as x");
        logical.put("executionSourceId", sourceId);
        logical.put("fields", List.of());
        ResponseEntity<Map<String, Object>> logicalCreated = post(
                restTemplate, "/api/v1/governance/models", logical, adminToken);
        assertThat(logicalCreated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID logicalId = uuidOf(logicalCreated, "id");
        modelIds.add(logicalId);
        assertError(post(restTemplate, "/api/v1/governance/models/" + logicalId + "/build", null, adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/governance/models/" + logicalId + "/builds", adminToken),
                HttpStatus.BAD_REQUEST, "bad_request");

        // Missing target fields are rejected before a scheduler run exists.
        UUID incomplete = createWideTable("缺少目标宽表", "select 1 as x", null, null, null, List.of());
        ResponseEntity<Map<String, Object>> noSource = post(
                restTemplate, "/api/v1/governance/models/" + incomplete + "/build", null, adminToken);
        assertError(noSource, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) noSource.getBody().get("message")).contains("targetSourceId");
        put(restTemplate, "/api/v1/governance/models/" + incomplete,
                mapOf("targetSourceId", sourceId), adminToken);
        ResponseEntity<Map<String, Object>> noSchema = post(
                restTemplate, "/api/v1/governance/models/" + incomplete + "/build", null, adminToken);
        assertError(noSchema, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) noSchema.getBody().get("message")).contains("targetSchemaName");
        put(restTemplate, "/api/v1/governance/models/" + incomplete,
                mapOf("targetSchemaName", WideTableTestSupport.TGT_SCHEMA), adminToken);
        ResponseEntity<Map<String, Object>> noTable = post(
                restTemplate, "/api/v1/governance/models/" + incomplete + "/build", null, adminToken);
        assertError(noTable, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) noTable.getBody().get("message")).contains("targetTableName");
        put(restTemplate, "/api/v1/governance/models/" + incomplete,
                mapOf("targetTableName", "unused_target", "definitionSql", "  "), adminToken);
        ResponseEntity<Map<String, Object>> noSql = post(
                restTemplate, "/api/v1/governance/models/" + incomplete + "/build", null, adminToken);
        assertError(noSql, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) noSql.getBody().get("message")).contains("definitionSql");
        assertThat(count("select count(*) from sched_task_definition where code like ?",
                "gov.wide-table." + incomplete)).isZero();

        // Disabled wide table is a conflict.
        UUID disabled = createWideTable(
                "停用宽表", "select 1 as x", sourceId, WideTableTestSupport.TGT_SCHEMA,
                "disabled_target_" + UUID.randomUUID().toString().substring(0, 8),
                List.of());
        put(restTemplate, "/api/v1/governance/models/" + disabled, mapOf("enabled", false), adminToken);
        ResponseEntity<Map<String, Object>> disabledResponse = post(
                restTemplate, "/api/v1/governance/models/" + disabled + "/build", null, adminToken);
        assertError(disabledResponse, HttpStatus.CONFLICT, "conflict");
        assertThat((String) disabledResponse.getBody().get("message")).contains("disabled");

        // Unsupported target source type (Hive) is rejected with 400.
        long hiveSourceId = WideTableTestSupport.insertHiveSource(jdbcTemplate, unique("wide-hive"));
        dataSourceIds.add(hiveSourceId);
        UUID hiveWide = createWideTable(
                "Hive目标宽表", "select 1 as x", hiveSourceId, WideTableTestSupport.TGT_SCHEMA,
                "hive_target_" + UUID.randomUUID().toString().substring(0, 8),
                List.of());
        ResponseEntity<Map<String, Object>> hiveResponse = post(
                restTemplate, "/api/v1/governance/models/" + hiveWide + "/build", null, adminToken);
        assertError(hiveResponse, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) hiveResponse.getBody().get("message")).contains("POSTGRESQL and MYSQL");

        // Missing target schema fails in the handler, keeps no target table and
        // records a FAILED build.
        String missingSchemaTable = "missing_schema_" + UUID.randomUUID().toString().substring(0, 8);
        UUID missingSchema = createWideTable(
                "缺失schema宽表", "select 1 as x", sourceId,
                "missing_schema_" + UUID.randomUUID().toString().substring(0, 8),
                missingSchemaTable,
                List.of());
        UUID missingRun = uuidOf(triggerBuild(missingSchema), "runId");
        Map<String, Object> missingBuild = awaitTerminal(missingSchema, missingRun);
        assertThat(missingBuild).containsEntry("status", "FAILED");
        assertThat(missingBuild.get("errorMessage")).isNotNull();
        assertThat(materializedAssetId(missingSchema)).isNull();
        assertThat(count("select count(*) from information_schema.tables where table_name = ?",
                missingSchemaTable)).isZero();
        assertThat(tempTableCount()).isZero();

        // Unknown build history target is a 404.
        assertError(get(restTemplate, "/api/v1/governance/models/" + UUID.randomUUID() + "/builds", adminToken),
                HttpStatus.NOT_FOUND, "not_found");
    }

    @Test
    void buildEndpointsEnforceWideTablePermissions() throws Exception {
        // Read permission only: history is allowed, build is forbidden.
        String reader = unique("wide-reader");
        long readerRole = createRole(restTemplate, adminToken, "governance:wide-table:read");
        long readerUser = createUser(
                restTemplate, adminToken, reader, AnalyticsTestSupport.USER_PASSWORD, readerRole);
        roleIds.add(readerRole);
        userIds.add(readerUser);
        usernames.add(reader);
        String readerToken = loginAndGetToken(restTemplate, reader, AnalyticsTestSupport.USER_PASSWORD);
        assertError(post(restTemplate, "/api/v1/governance/models/" + wideId + "/build", null, readerToken),
                HttpStatus.FORBIDDEN, "forbidden");
        ResponseEntity<Map<String, Object>> readerHistory = get(
                restTemplate, "/api/v1/governance/models/" + wideId + "/builds", readerToken);
        assertThat(readerHistory.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(readerHistory)).isZero();

        // Build permission only: build is allowed, history is forbidden.
        String builder = unique("wide-builder");
        long builderRole = createRole(restTemplate, adminToken, "governance:wide-table:build");
        long builderUser = createUser(
                restTemplate, adminToken, builder, AnalyticsTestSupport.USER_PASSWORD, builderRole);
        roleIds.add(builderRole);
        userIds.add(builderUser);
        usernames.add(builder);
        String builderToken = loginAndGetToken(restTemplate, builder, AnalyticsTestSupport.USER_PASSWORD);
        ResponseEntity<Map<String, Object>> built = post(
                restTemplate, "/api/v1/governance/models/" + wideId + "/build", null, builderToken);
        assertThat(built.getStatusCode()).as("builder trigger: %s", built.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID runId = uuidOf(built, "runId");
        Map<String, Object> build = awaitTerminal(wideId, runId);
        assertThat(build).containsEntry("status", "SUCCEEDED").containsEntry("createdBy", builder);
        assertError(get(restTemplate, "/api/v1/governance/models/" + wideId + "/builds", builderToken),
                HttpStatus.FORBIDDEN, "forbidden");
        // The admin history still sees the builder's run.
        ResponseEntity<Map<String, Object>> adminHistory = get(
                restTemplate, "/api/v1/governance/models/" + wideId + "/builds", adminToken);
        assertThat(adminHistory.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(adminHistory).get(0))
                .containsEntry("runId", runId.toString())
                .containsEntry("createdBy", builder);
    }

    @Test
    void redactsTargetDatabaseErrorsAndKeepsOnlySqlState() throws Exception {
        String secretTable = "redact_" + UUID.randomUUID().toString().substring(0, 8);
        UUID redactWide = createWideTable(
                "错误脱敏宽表",
                // The cast fails in PostgreSQL with SQLState 22P02 and the driver
                // message embeds the literal (data value + password-like text).
                "select 'SECRET_WIDE_VALUE password=hunter2'::integer as id",
                sourceId,
                WideTableTestSupport.TGT_SCHEMA,
                secretTable,
                List.of(WideTableTestSupport.field("id", "BIGINT", "测试主键")));
        UUID runId = uuidOf(triggerBuild(redactWide), "runId");
        Map<String, Object> build = awaitTerminal(redactWide, runId);
        assertThat(build).containsEntry("status", "FAILED");
        String error = String.valueOf(build.get("errorMessage"));
        assertThat(error)
                .contains("SQLState")
                .contains("22P02")
                .doesNotContain("SECRET_WIDE_VALUE")
                .doesNotContain("hunter2")
                .doesNotContain("invalid input syntax");

        // Audit, scheduler run error and scheduler run logs must be redacted too.
        String auditDetail = jdbcTemplate.queryForObject(
                "select detail from audit_log where action = 'GOV_WIDE_TABLE_BUILD'"
                        + " and resource_type = 'model' and resource_id = ? and result = 'failed'"
                        + " order by id desc limit 1",
                String.class,
                redactWide.toString());
        assertThat(auditDetail).contains("22P02")
                .doesNotContain("SECRET_WIDE_VALUE")
                .doesNotContain("hunter2");
        String runError = jdbcTemplate.queryForObject(
                "select error_message from sched_task_run where run_id = ?", String.class, runId);
        assertThat(runError).contains("22P02")
                .doesNotContain("SECRET_WIDE_VALUE")
                .doesNotContain("hunter2");
        List<String> logs = jdbcTemplate.queryForList(
                "select message from sched_task_run_log where run_id = ?", String.class, runId);
        assertThat(logs).isNotEmpty().allSatisfy(message -> assertThat(message)
                .doesNotContain("SECRET_WIDE_VALUE")
                .doesNotContain("hunter2"));

        // The failed build created no target table and no temporary table.
        assertThat(count(
                "select count(*) from information_schema.tables where table_schema = ? and table_name = ?",
                WideTableTestSupport.TGT_SCHEMA,
                secretTable)).isZero();
        assertThat(tempTableCount()).isZero();
        assertThat(materializedAssetId(redactWide)).isNull();
    }

    @Test
    void metadataRefreshFailureAfterSwitchIsRetryable() throws Exception {
        // Force the metadata sync that runs after the successful table switch to
        // fail: a dummy physical asset already uses the asset code the sync
        // would create for the target table (different natural key), so the
        // sync transaction rolls back and returns a FAILED sync run.
        String sourceCode = jdbcTemplate.queryForObject(
                "select code from gov_data_source where id = ?", String.class, sourceId);
        String collidingCode = sourceCode + "." + WideTableTestSupport.TGT_SCHEMA + "." + targetTable;
        UUID dummyId = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into gov_asset (id, asset_type, code, name, source_id, schema_name, physical_name,"
                        + " enabled, active, version, created_by, created_at, updated_by, updated_at)"
                        + " values (?, 'PHYSICAL_TABLE', ?, 'code collision fixture', ?, 'collision_schema',"
                        + " 'collision_table', true, true, 0, 'wide-test', current_timestamp,"
                        + " 'wide-test', current_timestamp)",
                dummyId,
                collidingCode,
                sourceId);

        UUID firstRun = uuidOf(triggerBuild(wideId), "runId");
        Map<String, Object> firstBuild = awaitTerminal(wideId, firstRun);
        // The data switch succeeded, so the build is SUCCEEDED with a retry
        // warning instead of FAILED.
        assertThat(firstBuild).containsEntry("status", "SUCCEEDED");
        assertThat(((Number) firstBuild.get("rowsWritten")).longValue()).isEqualTo(3L);
        assertThat(String.valueOf(firstBuild.get("errorMessage")))
                .contains("metadata refresh failed")
                .contains("retry");
        assertThat(count("select count(*) from wide_tgt." + targetTable)).isEqualTo(3L);
        assertThat(materializedAssetId(wideId)).isNull();
        assertThat(count(
                "select count(*) from gov_metadata_sync_run where source_id = ? and status = 'FAILED'",
                sourceId)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "select status from sched_task_run where run_id = ?", String.class, firstRun))
                .isEqualTo("SUCCEEDED");
        assertThat(count(
                "select count(*) from audit_log where action = 'GOV_WIDE_TABLE_BUILD'"
                        + " and resource_type = 'model' and resource_id = ? and result = 'success'"
                        + " and detail like '%stage=completed%' and detail like '%metadataRefresh=FAILED%'",
                wideId.toString())).isEqualTo(1L);

        // Remove the code collision; the retry must NOT be rejected with 409
        // even though the target table exists and materialized_asset_id is still
        // null, because the target was switched by a SUCCEEDED build of this
        // wide table.
        jdbcTemplate.update("delete from gov_asset where id = ?", dummyId);
        UUID secondRun = uuidOf(triggerBuild(wideId), "runId");
        Map<String, Object> secondBuild = awaitTerminal(wideId, secondRun);
        assertThat(secondBuild).containsEntry("status", "SUCCEEDED");
        assertThat(secondBuild.get("errorMessage")).isNull();
        UUID physicalAssetId = materializedAssetId(wideId);
        assertThat(physicalAssetId).isNotNull();
        Map<String, Object> physicalAsset = jdbcTemplate.queryForMap(
                "select asset_type, source_id, schema_name, physical_name from gov_asset where id = ?",
                physicalAssetId);
        assertThat(physicalAsset)
                .containsEntry("asset_type", "PHYSICAL_TABLE")
                .containsEntry("source_id", sourceId)
                .containsEntry("schema_name", WideTableTestSupport.TGT_SCHEMA)
                .containsEntry("physical_name", targetTable);
        assertThat(count("select count(*) from wide_tgt." + targetTable)).isEqualTo(3L);
        assertThat(count(
                "select count(*) from audit_log where action = 'GOV_WIDE_TABLE_BUILD'"
                        + " and resource_type = 'model' and resource_id = ? and result = 'success'"
                        + " and detail like '%metadataRefresh=SUCCEEDED%' and detail like '%physicalAssetId="
                        + physicalAssetId + "%'",
                wideId.toString())).isEqualTo(1L);

        ResponseEntity<Map<String, Object>> history = get(
                restTemplate, "/api/v1/governance/models/" + wideId + "/builds?page=1&size=10", adminToken);
        assertThat(total(history)).isEqualTo(2L);
    }

    @Test
    void materializationRequiresOutputColumnsToMatchDeclaredFields() throws Exception {
        String missingTable = "missing_cols_" + UUID.randomUUID().toString().substring(0, 8);
        UUID missingWide = createWideTable(
                "缺列宽表",
                "select id from wide_src.customers_src",
                sourceId,
                WideTableTestSupport.TGT_SCHEMA,
                missingTable,
                List.of(
                        WideTableTestSupport.field("id", "BIGINT", "客户主键"),
                        WideTableTestSupport.field("name", "VARCHAR(64)", "客户名称")));
        UUID missingRun = uuidOf(triggerBuild(missingWide), "runId");
        Map<String, Object> missingBuild = awaitTerminal(missingWide, missingRun);
        assertThat(missingBuild).containsEntry("status", "FAILED");
        assertThat(String.valueOf(missingBuild.get("errorMessage")))
                .contains("not produced")
                .contains("name");
        assertThat(count(
                "select count(*) from information_schema.tables where table_schema = ? and table_name = ?",
                WideTableTestSupport.TGT_SCHEMA,
                missingTable)).isZero();

        String extraTable = "extra_cols_" + UUID.randomUUID().toString().substring(0, 8);
        UUID extraWide = createWideTable(
                "多列宽表",
                "select id, name, email from wide_src.customers_src",
                sourceId,
                WideTableTestSupport.TGT_SCHEMA,
                extraTable,
                List.of(
                        WideTableTestSupport.field("id", "BIGINT", "客户主键"),
                        WideTableTestSupport.field("name", "VARCHAR(64)", "客户名称")));
        UUID extraRun = uuidOf(triggerBuild(extraWide), "runId");
        Map<String, Object> extraBuild = awaitTerminal(extraWide, extraRun);
        assertThat(extraBuild).containsEntry("status", "FAILED");
        assertThat(String.valueOf(extraBuild.get("errorMessage")))
                .contains("not declared")
                .contains("email");
        assertThat(count(
                "select count(*) from information_schema.tables where table_schema = ? and table_name = ?",
                WideTableTestSupport.TGT_SCHEMA,
                extraTable)).isZero();
        assertThat(tempTableCount()).isZero();
    }

    @Test
    void switchSuccessIsPersistedBeforeMetadataRefreshCompletes() throws Exception {
        // Hold the per-source metadata-sync advisory lock so the metadata
        // refresh that follows the table switch blocks. The build row must
        // already be SUCCEEDED (ownership marker persisted) while the sync is
        // still waiting, and a retry would therefore never be rejected as 409.
        long lockKey = syncLockKey(sourceId);
        UUID runId = null;
        try (Connection lockConnection = DriverManager.getConnection(
                testJdbcUrl, testDbUsername, testDbPassword)) {
            try (PreparedStatement lock = lockConnection.prepareStatement("select pg_advisory_lock(?)")) {
                lock.setLong(1, lockKey);
                try (ResultSet ignored = lock.executeQuery()) {
                    ignored.next();
                }
            }
            runId = uuidOf(triggerBuild(wideId), "runId");
            Map<String, Object> row = null;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (System.nanoTime() < deadline) {
                List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                        "select status, error_message from gov_wide_table_build where run_id = ?", runId);
                if (!rows.isEmpty()) {
                    String status = String.valueOf(rows.get(0).get("status"));
                    if ("SUCCEEDED".equals(status)) {
                        row = rows.get(0);
                        break;
                    }
                    if ("FAILED".equals(status)) {
                        throw new AssertionError(
                                "build failed before the switch: " + rows.get(0).get("error_message"));
                    }
                }
                Thread.sleep(100L);
            }
            assertThat(row).as("SUCCEEDED row persisted while metadata sync is blocked").isNotNull();
            assertThat(row.get("error_message")).isNull();
            // Target table already switched/readable; association not written yet.
            assertThat(count("select count(*) from wide_tgt." + targetTable)).isEqualTo(3L);
            assertThat(materializedAssetId(wideId)).isNull();
            assertThat(jdbcTemplate.queryForObject(
                    "select status from sched_task_run where run_id = ?", String.class, runId))
                    .isEqualTo("RUNNING");
        }
        assertThat(runId).isNotNull();
        // Closing the lock connection releases the advisory lock; the blocked
        // metadata sync continues and associates the physical asset.
        Map<String, Object> build = awaitTerminal(wideId, runId);
        assertThat(build).containsEntry("status", "SUCCEEDED");
        assertThat(build.get("errorMessage")).isNull();
        assertThat(materializedAssetId(wideId)).isNotNull();
        assertThat(count("select count(*) from wide_tgt." + targetTable)).isEqualTo(3L);
        assertThat(count(
                "select count(*) from audit_log where action = 'GOV_WIDE_TABLE_BUILD'"
                        + " and resource_type = 'model' and resource_id = ? and result = 'success'"
                        + " and detail like '%stage=completed%'"
                        + " and detail like '%metadataRefresh=SUCCEEDED%'",
                wideId.toString())).isEqualTo(1L);
    }

    @Test
    void startupRecoveryMarksOnlyStaleBuildRows() {
        Instant now = Instant.now();
        Instant old = now.minusSeconds(3600);
        UUID staleRunning = UUID.randomUUID();
        UUID staleQueued = UUID.randomUUID();
        UUID freshRunning = UUID.randomUUID();
        UUID freshQueued = UUID.randomUUID();
        insertBuildRow(staleRunning, "RUNNING", old, old);
        insertBuildRow(staleQueued, "QUEUED", old, null);
        insertBuildRow(freshRunning, "RUNNING", now, now);
        insertBuildRow(freshQueued, "QUEUED", now, null);

        int recovered = wideTableBuildService.recoverStaleBuilds(now.minusSeconds(60));
        assertThat(recovered).isGreaterThanOrEqualTo(2);
        assertBuildRow(staleRunning, "FAILED", "interrupted");
        assertBuildRow(staleQueued, "CANCELLED", "interrupted");
        // Runs created after the cutoff (this process) are not harmed.
        assertBuildRow(freshRunning, "RUNNING", null);
        assertBuildRow(freshQueued, "QUEUED", null);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private void insertBuildRow(UUID runId, String status, Instant createdAt, Instant startedAt) {
        jdbcTemplate.update(
                "insert into gov_wide_table_build (run_id, asset_id, task_code, status, target_source_id,"
                        + " target_schema_name, target_table_name, rows_written, started_at, created_at,"
                        + " created_by) values (?, ?, ?, ?, ?, ?, ?, 0, ?, ?, 'wide-test')",
                runId,
                wideId,
                "gov.wide-table." + wideId,
                status,
                sourceId,
                WideTableTestSupport.TGT_SCHEMA,
                targetTable,
                startedAt == null ? null : Timestamp.from(startedAt),
                Timestamp.from(createdAt));
    }

    private void assertBuildRow(UUID runId, String status, String errorFragment) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select status, error_message, finished_at from gov_wide_table_build where run_id = ?",
                runId);
        assertThat(row).containsEntry("status", status);
        if (errorFragment == null) {
            assertThat(row.get("error_message")).isNull();
            assertThat(row.get("finished_at")).isNull();
        } else {
            assertThat((String) row.get("error_message")).contains(errorFragment);
            assertThat(row.get("finished_at")).isNotNull();
        }
    }

    /** Same FNV-1a key derivation as MetadataSyncService.lockKey. */
    private static long syncLockKey(long sourceId) {
        byte[] prefix = "GOVSYNC:".getBytes(StandardCharsets.US_ASCII);
        long hash = 0xcbf29ce484222325L;
        for (byte value : prefix) {
            hash ^= (value & 0xffL);
            hash *= 0x100000001b3L;
        }
        hash ^= (sourceId & 0xffffffffL) * 0x9e3779b97f4a7c15L;
        return hash;
    }

    private ResponseEntity<Map<String, Object>> triggerBuild(UUID assetId) {
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/models/" + assetId + "/build", null, adminToken);
        assertThat(response.getStatusCode()).as("build trigger: %s", response.getBody())
                .isEqualTo(HttpStatus.CREATED);
        return response;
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
                for (Map<String, Object> item : items(history)) {
                    if (runId.toString().equals(item.get("runId"))) {
                        last = item;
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

    /**
     * The scheduler records the terminal run status after the handler returns
     * (including the completed/failed audit), so waiting for it makes the
     * post-build assertions deterministic.
     */
    private boolean schedulerRunTerminal(UUID runId) {
        List<String> statuses = jdbcTemplate.queryForList(
                "select status from sched_task_run where run_id = ?", String.class, runId);
        if (statuses.isEmpty()) {
            return false;
        }
        String status = statuses.get(0);
        return !"QUEUED".equals(status) && !"RUNNING".equals(status);
    }

    private UUID createWideTable(
            String name,
            String definitionSql,
            Long targetSourceId,
            String targetSchema,
            String targetTable,
            List<Map<String, Object>> fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", unique("wide_aux"));
        body.put("name", name);
        body.put("assetType", "WIDE_TABLE");
        body.put("description", "Phase 7 宽表物化测试");
        body.put("enabled", true);
        body.put("definitionSql", definitionSql);
        body.put("targetSourceId", targetSourceId);
        body.put("targetSchemaName", targetSchema);
        body.put("targetTableName", targetTable);
        body.put("fields", fields);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(created.getStatusCode()).as("create auxiliary wide table: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID id = uuidOf(created, "id");
        modelIds.add(id);
        return id;
    }

    private static Map<String, Object> wideTablePayload(
            String code,
            String name,
            boolean enabled,
            String definitionSql,
            Long targetSourceId,
            String targetSchema,
            String targetTable,
            List<Map<String, Object>> fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", name);
        body.put("assetType", "WIDE_TABLE");
        body.put("description", "Phase 7 宽表物化测试");
        body.put("enabled", enabled);
        body.put("definitionSql", definitionSql);
        body.put("targetSourceId", targetSourceId);
        body.put("targetSchemaName", targetSchema);
        body.put("targetTableName", targetTable);
        body.put("fields", fields);
        return body;
    }

    private String tableComment(String schema, String table) {
        return jdbcTemplate.queryForObject(
                "select obj_description(c.oid) from pg_class c"
                        + " join pg_namespace n on n.oid = c.relnamespace"
                        + " where n.nspname = ? and c.relname = ?",
                String.class,
                schema,
                table);
    }

    private String columnComment(String schema, String table, String column) {
        return jdbcTemplate.queryForObject(
                "select col_description(c.oid, a.attnum) from pg_class c"
                        + " join pg_namespace n on n.oid = c.relnamespace"
                        + " join pg_attribute a on a.attrelid = c.oid and a.attname = ?"
                        + " where n.nspname = ? and c.relname = ? and a.attnum > 0",
                String.class,
                column,
                schema,
                table);
    }

    private long tempTableCount() {
        return count(
                "select count(*) from information_schema.tables where table_schema = ?"
                        + " and (starts_with(table_name, '__cbwt_') or starts_with(table_name, '__cbol_'))",
                WideTableTestSupport.TGT_SCHEMA);
    }

    private UUID materializedAssetId(UUID modelId) {
        return jdbcTemplate.queryForObject(
                "select materialized_asset_id from gov_asset where id = ?", UUID.class, modelId);
    }

    private Instant materializedAt(UUID modelId) {
        OffsetDateTime value = jdbcTemplate.queryForObject(
                "select materialized_at from gov_asset where id = ?", OffsetDateTime.class, modelId);
        return value == null ? null : value.toInstant();
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }
}
