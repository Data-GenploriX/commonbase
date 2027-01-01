package io.github.datagenplorix.commonbase.analytics.query;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.items;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Extra Phase 7 fixture on top of {@link AnalyticsIntegrationTestBase}: creates
 * logical models and materialized wide tables through the real governance
 * APIs, then removes them (datasets, lineage, build history, scheduler task/run
 * and target schema) BEFORE the Phase 6 base teardown removes the data source
 * and sample schema.
 */
abstract class ModelDatasetTestBase extends AnalyticsIntegrationTestBase {

    protected static final String MODEL_TARGET_SCHEMA = "ana_model_tgt";
    protected static final String MODEL_DEFINITION_SQL = "select id, name as customer_name, email, phone,"
            + " balance, status, note from analytics_sample.customers";

    protected final List<UUID> modelAssetIds = new ArrayList<>();

    @BeforeEach
    void createModelTargetSchema() {
        jdbcTemplate.execute("drop schema if exists " + MODEL_TARGET_SCHEMA + " cascade");
        jdbcTemplate.execute("create schema " + MODEL_TARGET_SCHEMA);
        jdbcTemplate.execute("comment on schema " + MODEL_TARGET_SCHEMA
                + " is 'Phase 7 model dataset target schema'");
    }

    @AfterEach
    void cleanupModelFixtures() {
        // Remove datasets bound to model/wide-table bases first (FK restrict).
        for (UUID assetId : modelAssetIds) {
            List<String> datasetIds = jdbcTemplate.queryForList(
                    "select id::text from ana_dataset where asset_id = ?", String.class, assetId);
            for (String datasetId : datasetIds) {
                AnalyticsTestSupport.cleanupDataset(jdbcTemplate, UUID.fromString(datasetId));
            }
        }
        for (UUID assetId : modelAssetIds) {
            cleanupScheduler("gov.wide-table." + assetId);
            cleanupModelAsset(assetId);
        }
        modelAssetIds.clear();
        jdbcTemplate.execute("drop schema if exists " + MODEL_TARGET_SCHEMA + " cascade");
    }

    protected record ModelFixture(UUID assetId, Map<String, UUID> fieldIds) {
    }

    protected record WideFixture(UUID assetId, Map<String, UUID> fieldIds, String targetTable,
            UUID materializedAssetId) {
    }

    /**
     * Creates a second real, enabled PostgreSQL governance data source pointing
     * at the same test database. Used to change a logical model's execution
     * source / a wide table's target source and verify that existing datasets
     * resolve the new source dynamically.
     */
    protected long createSecondRealSource() {
        long id = AnalyticsTestSupport.insertDataSource(
                jdbcTemplate, passwordCipher, testJdbcUrl, testDbUsername, testDbPassword);
        extraSourceIds.add(id);
        return id;
    }

    /** Asserts one JSON result row (list of raw JSON scalar values). */
    @SuppressWarnings("unchecked")
    protected static void assertRow(Object row, Object... expected) {
        assertThat((List<Object>) row).containsExactly(expected);
    }

    /** Logical model over analytics_sample.customers bound to the base data source. */
    protected ModelFixture createCustomerLogicalModel() {
        return createCustomerLogicalModel(true, MODEL_DEFINITION_SQL);
    }

    protected ModelFixture createCustomerLogicalModel(boolean enabled, String definitionSql) {
        return createLogicalModel(enabled, definitionSql, true);
    }

    protected ModelFixture createLogicalModel(
            boolean enabled, String definitionSql, boolean bindExecutionSource) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", unique("model_customers"));
        body.put("name", "客户逻辑模型");
        body.put("assetType", "LOGICAL_MODEL");
        body.put("description", "Phase 7 logical model dataset test");
        body.put("enabled", enabled);
        body.put("definitionSql", definitionSql);
        if (bindExecutionSource) {
            body.put("executionSourceId", sourceId);
        }
        body.put("fields", List.of(
                modelField("id", "BIGINT", "id", customerColumns.get("id")),
                modelField("customer_name", "VARCHAR(64)", "name", customerColumns.get("name")),
                modelField("email", "VARCHAR(128)", "email", customerColumns.get("email")),
                modelField("phone", "VARCHAR(32)", "phone", customerColumns.get("phone")),
                modelField("balance", "NUMERIC(12,2)", "balance", customerColumns.get("balance")),
                modelField("status", "VARCHAR(16)", "status", customerColumns.get("status")),
                modelField("note", "TEXT", "note", customerColumns.get("note"))));
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(created.getStatusCode()).as("create logical model: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        return recordModel(created);
    }

    protected Map<String, Object> wideTablePayload(String targetTable) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", unique("wide_customers"));
        body.put("name", "客户宽表");
        body.put("assetType", "WIDE_TABLE");
        body.put("description", "Phase 7 宽表数据集测试");
        body.put("enabled", true);
        body.put("definitionSql", MODEL_DEFINITION_SQL);
        body.put("targetSourceId", sourceId);
        body.put("targetSchemaName", MODEL_TARGET_SCHEMA);
        body.put("targetTableName", targetTable);
        body.put("fields", List.of(
                modelField("id", "BIGINT", "id", customerColumns.get("id")),
                modelField("customer_name", "VARCHAR(64)", "name", customerColumns.get("name")),
                modelField("email", "VARCHAR(128)", "email", customerColumns.get("email")),
                modelField("phone", "VARCHAR(32)", "phone", customerColumns.get("phone")),
                modelField("balance", "NUMERIC(12,2)", "balance", customerColumns.get("balance")),
                modelField("status", "VARCHAR(16)", "status", customerColumns.get("status")),
                modelField("note", "TEXT", "note", customerColumns.get("note"))));
        return body;
    }

    /** Creates a wide table (not yet materialized). */
    protected ModelFixture createCustomerWideTable(String targetTable) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/models", wideTablePayload(targetTable), adminToken);
        assertThat(created.getStatusCode()).as("create wide table: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        return recordModel(created);
    }

    /** Creates a wide table and materializes it through the real scheduler task. */
    protected WideFixture createMaterializedCustomerWideTable(String targetTable) throws Exception {
        ModelFixture model = createCustomerWideTable(targetTable);
        UUID runId = triggerBuild(model.assetId());
        Map<String, Object> build = awaitBuild(model.assetId(), runId);
        assertThat(build).as("wide table build result").containsEntry("status", "SUCCEEDED");
        UUID materializedAssetId = jdbcTemplate.queryForObject(
                "select materialized_asset_id from gov_asset where id = ?",
                UUID.class,
                model.assetId());
        assertThat(materializedAssetId).isNotNull();
        return new WideFixture(model.assetId(), model.fieldIds(), targetTable, materializedAssetId);
    }

    protected UUID triggerBuild(UUID assetId) {
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/models/" + assetId + "/build", null, adminToken);
        assertThat(response.getStatusCode()).as("trigger wide build: %s", response.getBody())
                .isEqualTo(HttpStatus.CREATED);
        return uuidOf(response, "runId");
    }

    protected Map<String, Object> awaitBuild(UUID assetId, UUID runId) throws InterruptedException {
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

    private boolean schedulerRunTerminal(UUID runId) {
        List<String> statuses = jdbcTemplate.queryForList(
                "select status from sched_task_run where run_id = ?", String.class, runId);
        if (statuses.isEmpty()) {
            return false;
        }
        String status = statuses.get(0);
        return !"QUEUED".equals(status) && !"RUNNING".equals(status);
    }

    /** Finds the materialized physical column of a wide table field. */
    protected UUID materializedColumnId(UUID materializedAssetId, String columnName) {
        return jdbcTemplate.queryForObject(
                "select id from gov_column where asset_id = ? and physical_name = ? and active = true",
                UUID.class,
                materializedAssetId,
                columnName);
    }

    private ModelFixture recordModel(ResponseEntity<Map<String, Object>> created) {
        UUID assetId = uuidOf(created, "id");
        modelAssetIds.add(assetId);
        Map<String, UUID> fieldIds = new LinkedHashMap<>();
        for (Object entry : (List<?>) created.getBody().get("fields")) {
            Map<String, Object> field = asMap(entry);
            fieldIds.put((String) field.get("name"), UUID.fromString((String) field.get("id")));
        }
        return new ModelFixture(assetId, fieldIds);
    }

    private static Map<String, Object> modelField(
            String name, String dataType, String expression, UUID sourceColumnId) {
        return mapOf(
                "name", name,
                "dataType", dataType,
                "expression", expression,
                "description", "Phase 7 test field " + name,
                "sourceColumnIds", List.of(sourceColumnId));
    }

    private void cleanupScheduler(String taskCode) {
        jdbcTemplate.update(
                "delete from sched_task_run_log where run_id in"
                        + " (select run_id from sched_task_run where task_code = ?)",
                taskCode);
        jdbcTemplate.update("delete from sched_task_run where task_code = ?", taskCode);
        jdbcTemplate.update("delete from sched_task_definition where code = ?", taskCode);
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'scheduler_task' and resource_id = ?",
                taskCode);
    }

    private void cleanupModelAsset(UUID assetId) {
        jdbcTemplate.update(
                "delete from gov_quality_rule where asset_id = ?"
                        + " or column_id in (select id from gov_column where asset_id = ?)",
                assetId,
                assetId);
        jdbcTemplate.update(
                "delete from gov_lineage_edge"
                        + " where (source_type = 'ASSET' and source_id = ?)"
                        + " or (target_type = 'ASSET' and target_id = ?)"
                        + " or (source_type = 'COLUMN' and source_id in"
                        + "     (select id from gov_column where asset_id = ?))"
                        + " or (target_type = 'COLUMN' and target_id in"
                        + "     (select id from gov_column where asset_id = ?))",
                assetId,
                assetId,
                assetId,
                assetId);
        jdbcTemplate.update(
                "delete from gov_classification_assignment"
                        + " where (target_type = 'ASSET' and target_id = ?)"
                        + " or (target_type = 'COLUMN' and target_id in"
                        + "     (select id from gov_column where asset_id = ?))",
                assetId,
                assetId);
        jdbcTemplate.update("delete from gov_wide_table_build where asset_id = ?", assetId);
        jdbcTemplate.update("delete from gov_column where asset_id = ?", assetId);
        jdbcTemplate.update("delete from gov_asset where id = ?", assetId);
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'model' and resource_id = ?",
                assetId.toString());
    }
}
