package io.github.datagenplorix.commonbase.governance.metadata;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.governance.source.GovernanceApiTestBase;
import io.github.datagenplorix.commonbase.governance.source.GovernanceIntegrationTest;
import io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport;
import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;
import io.github.datagenplorix.commonbase.scheduler.api.TaskLogger;
import io.github.datagenplorix.commonbase.scheduler.handler.TaskHandlerRegistry;

/**
 * Metadata synchronization coverage: real PostgreSQL sample schema, tables and
 * views, types/nullability/defaults/comments, primary keys/indexes, stable
 * UUIDs across idempotent re-syncs, inactive marking + reactivation, default
 * full-schema sync, concurrent sync serialization and the scheduler handler.
 */
@GovernanceIntegrationTest
class MetadataSyncIntegrationTest extends GovernanceApiTestBase {

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    @Autowired
    private TaskHandlerRegistry taskHandlerRegistry;

    @Autowired
    private MetadataSyncService metadataSyncService;

    private final List<Long> createdSourceIds = new ArrayList<>();
    private String adminToken;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        SampleMetadataSchema.create(jdbcTemplate);
    }

    @AfterEach
    void tearDown() {
        for (Long sourceId : createdSourceIds) {
            cleanupSource(jdbcTemplate, sourceId);
        }
        createdSourceIds.clear();
        SampleMetadataSchema.drop(jdbcTemplate);
    }

    @Test
    void syncReadsTablesViewsColumnsKeysCommentsAndKeepsStableUuids() {
        String sourceCode = unique("gov-src");
        long sourceId = createSource(sourceCode);
        ResponseEntity<Map<String, Object>> first = sync(sourceId, List.of(SampleMetadataSchema.SCHEMA));
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> firstRun = first.getBody();
        assertThat(firstRun).containsEntry("sourceId", (int) sourceId)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("tableCount", 5)
                .containsEntry("columnCount", 16)
                .containsEntry("requestedBy", GovernanceTestSupport.ADMIN_USERNAME);
        assertThat(firstRun.get("id")).isInstanceOf(Number.class);
        assertThat(firstRun.get("finishedAt")).isNotNull();
        assertThat(firstRun.get("startedAt")).isNotNull();
        assertThat(firstRun.get("errorMessage")).isNull();
        assertThat(castList(firstRun.get("requestedSchemas"))).containsExactly(SampleMetadataSchema.SCHEMA);
        long firstRunId = ((Number) firstRun.get("id")).longValue();

        Map<String, Map<String, Object>> assets = assetsByPhysicalName(sourceId, SampleMetadataSchema.SCHEMA);
        assertThat(assets.keySet()).containsExactlyInAnyOrder(
                "orders", "customers", "events", "mv_order_stats", "v_order_summary");
        Map<String, Object> orders = assets.get("orders");
        assertThat(orders)
                .containsEntry("assetType", "PHYSICAL_TABLE")
                .containsEntry("code", sourceCode + "." + SampleMetadataSchema.SCHEMA + ".orders")
                .containsEntry("name", "orders")
                .containsEntry("schemaName", SampleMetadataSchema.SCHEMA)
                .containsEntry("physicalName", "orders")
                .containsEntry("sourceCode", sourceCode)
                .containsEntry("sourceType", "POSTGRESQL")
                .containsEntry("sourceName", "演示数据源")
                .containsEntry("sourceComment", "订单表")
                .containsEntry("enabled", true)
                .containsEntry("active", true)
                .containsEntry("columnCount", 5);
        assertThat(orders.get("description")).isNull();
        assertThat(orders.get("definitionSql")).isNull();
        assertThat(orders.get("targetSourceId")).isNull();
        assertThat(orders.get("targetTableName")).isNull();
        assertThat(orders.get("lastSeenAt")).isNotNull();
        assertThat(castList(orders.get("classifications"))).isEmpty();
        assertThat(orders.get("id")).isInstanceOf(String.class);

        String ordersId = (String) orders.get("id");
        Map<String, Object> ordersDetail = detail(ordersId);
        Map<String, Map<String, Object>> orderColumns = byName(castList(ordersDetail.get("columns")));
        assertThat(orderColumns.keySet())
                .containsExactlyInAnyOrder("id", "order_no", "amount", "note", "created_at");
        assertThat(orderColumns.get("id"))
                .containsEntry("dataType", "BIGINT")
                .containsEntry("nullable", false)
                .containsEntry("ordinalPosition", 1)
                .containsEntry("physicalName", "id")
                .containsEntry("sourceComment", "订单主键")
                .containsEntry("active", true)
                .containsEntry("assetId", ordersId);
        assertThat(orderColumns.get("id").get("defaultValue")).isNull();
        assertThat(orderColumns.get("order_no"))
                .containsEntry("dataType", "VARCHAR(64)")
                .containsEntry("nullable", false)
                .containsEntry("sourceComment", "订单号");
        assertThat(orderColumns.get("amount"))
                .containsEntry("dataType", "NUMERIC(12,2)")
                .containsEntry("nullable", false)
                .containsEntry("sourceComment", "订单金额");
        assertThat(orderColumns.get("amount").get("defaultValue").toString()).contains("0");
        assertThat(orderColumns.get("note"))
                .containsEntry("dataType", "TEXT")
                .containsEntry("nullable", true)
                .containsEntry("sourceComment", "备注");
        assertThat(orderColumns.get("created_at"))
                .containsEntry("dataType", "TIMESTAMP WITH TIME ZONE")
                .containsEntry("nullable", false)
                .containsEntry("sourceComment", "创建时间");
        assertThat(orderColumns.get("created_at").get("defaultValue").toString()).contains("now");
        for (Map<String, Object> column : orderColumns.values()) {
            assertThat(column.get("id")).isInstanceOf(String.class);
            assertThat(column.get("lastSeenAt")).isNotNull();
            assertThat(column.get("classifications")).isEqualTo(List.of());
        }

        Map<String, Map<String, Object>> orderIndexes = byName(castList(ordersDetail.get("indexes")));
        assertThat(orderIndexes.keySet())
                .containsExactlyInAnyOrder("PRIMARY", "uk_orders_order_no", "idx_orders_created_at");
        assertThat(orderIndexes.get("PRIMARY"))
                .containsEntry("primaryKey", true)
                .containsEntry("unique", true);
        assertThat(castList(orderIndexes.get("PRIMARY").get("columnNames"))).containsExactly("id");
        assertThat(orderIndexes.get("uk_orders_order_no"))
                .containsEntry("primaryKey", false)
                .containsEntry("unique", true);
        assertThat(castList(orderIndexes.get("uk_orders_order_no").get("columnNames")))
                .containsExactly("order_no");
        assertThat(orderIndexes.get("idx_orders_created_at"))
                .containsEntry("primaryKey", false)
                .containsEntry("unique", false);
        assertThat(castList(orderIndexes.get("idx_orders_created_at").get("columnNames")))
                .containsExactly("created_at");

        Map<String, Object> customers = assets.get("customers");
        assertThat(customers).containsEntry("assetType", "PHYSICAL_TABLE")
                .containsEntry("sourceComment", "客户表")
                .containsEntry("columnCount", 3);
        Map<String, Object> customersDetail = detail((String) customers.get("id"));
        Map<String, Map<String, Object>> customerIndexes = byName(castList(customersDetail.get("indexes")));
        assertThat(customerIndexes.keySet())
                .containsExactlyInAnyOrder("PRIMARY", "idx_customers_email");
        assertThat(customerIndexes.get("idx_customers_email"))
                .containsEntry("primaryKey", false)
                .containsEntry("unique", false);

        Map<String, Object> view = assets.get("v_order_summary");
        assertThat(view).containsEntry("assetType", "PHYSICAL_VIEW")
                .containsEntry("sourceComment", "订单汇总视图")
                .containsEntry("columnCount", 3);
        Map<String, Object> viewDetail = detail((String) view.get("id"));
        Map<String, Map<String, Object>> viewColumns = byName(castList(viewDetail.get("columns")));
        assertThat(viewColumns.keySet()).containsExactlyInAnyOrder("order_id", "order_no", "amount");
        assertThat(viewColumns.get("order_id")).containsEntry("dataType", "BIGINT")
                .containsEntry("sourceComment", "订单主键");
        assertThat(viewColumns.get("order_no")).containsEntry("dataType", "VARCHAR(64)");
        assertThat(viewColumns.get("amount")).containsEntry("dataType", "NUMERIC(12,2)");
        assertThat(castList(viewDetail.get("indexes"))).isEmpty();

        Map<String, Object> partitioned = assets.get("events");
        assertThat(partitioned).containsEntry("assetType", "PHYSICAL_TABLE")
                .containsEntry("sourceComment", "事件表（分区表）")
                .containsEntry("columnCount", 3);
        Map<String, Object> partitionedDetail = detail((String) partitioned.get("id"));
        Map<String, Map<String, Object>> partitionedColumns =
                byName(castList(partitionedDetail.get("columns")));
        assertThat(partitionedColumns.keySet()).containsExactlyInAnyOrder("id", "event_type", "created_at");
        assertThat(partitionedColumns.get("id")).containsEntry("dataType", "BIGINT")
                .containsEntry("sourceComment", "事件主键");
        assertThat(partitionedColumns.get("event_type")).containsEntry("dataType", "VARCHAR(32)")
                .containsEntry("sourceComment", "事件类型");
        assertThat(partitionedColumns.get("created_at"))
                .containsEntry("dataType", "TIMESTAMP WITH TIME ZONE")
                .containsEntry("sourceComment", "事件时间");
        Map<String, Map<String, Object>> partitionedIndexes =
                byName(castList(partitionedDetail.get("indexes")));
        assertThat(partitionedIndexes).containsKey("PRIMARY");
        assertThat(partitionedIndexes.get("PRIMARY")).containsEntry("primaryKey", true);
        assertThat(castList(partitionedIndexes.get("PRIMARY").get("columnNames")))
                .containsExactly("id", "created_at");

        Map<String, Object> materialized = assets.get("mv_order_stats");
        assertThat(materialized).containsEntry("assetType", "PHYSICAL_VIEW")
                .containsEntry("sourceComment", "金额统计物化视图")
                .containsEntry("columnCount", 2);
        Map<String, Object> materializedDetail = detail((String) materialized.get("id"));
        Map<String, Map<String, Object>> materializedColumns =
                byName(castList(materializedDetail.get("columns")));
        assertThat(materializedColumns.keySet()).containsExactlyInAnyOrder("order_no", "amount");
        assertThat(materializedColumns.get("order_no")).containsEntry("dataType", "VARCHAR(64)")
                .containsEntry("sourceComment", "订单号");
        assertThat(materializedColumns.get("amount")).containsEntry("dataType", "NUMERIC(12,2)")
                .containsEntry("sourceComment", "订单金额");
        assertThat(castList(materializedDetail.get("indexes"))).isEmpty();

        Map<String, String> firstIds = assetIds(assets);
        Map<String, String> firstColumnIds = columnIds(castList(ordersDetail.get("columns")));

        ResponseEntity<Map<String, Object>> second = sync(sourceId, List.of(SampleMetadataSchema.SCHEMA));
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getBody()).containsEntry("status", "SUCCEEDED")
                .containsEntry("tableCount", 5)
                .containsEntry("columnCount", 16);
        Map<String, Map<String, Object>> secondAssets =
                assetsByPhysicalName(sourceId, SampleMetadataSchema.SCHEMA);
        assertThat(assetIds(secondAssets)).isEqualTo(firstIds);
        Map<String, Object> secondOrdersDetail = detail((String) secondAssets.get("orders").get("id"));
        assertThat(columnIds(castList(secondOrdersDetail.get("columns")))).isEqualTo(firstColumnIds);

        ResponseEntity<Map<String, Object>> renamed = put(
                restTemplate,
                "/api/v1/governance/assets/" + ordersId,
                Map.of("name", "订单业务名", "description", "业务描述", "enabled", true),
                adminToken);
        assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
        jdbcTemplate.execute(
                "comment on table " + SampleMetadataSchema.SCHEMA + ".orders is '订单表（更新）'");
        ResponseEntity<Map<String, Object>> third = sync(sourceId, List.of(SampleMetadataSchema.SCHEMA));
        assertThat(third.getBody()).containsEntry("status", "SUCCEEDED");
        Map<String, Object> thirdOrders = detail(ordersId);
        assertThat(thirdOrders).containsEntry("name", "订单业务名")
                .containsEntry("description", "业务描述")
                .containsEntry("sourceComment", "订单表（更新）")
                .containsEntry("assetType", "PHYSICAL_TABLE")
                .containsEntry("code", sourceCode + "." + SampleMetadataSchema.SCHEMA + ".orders");
        assertThat(columnIds(castList(thirdOrders.get("columns")))).isEqualTo(firstColumnIds);

        ResponseEntity<Map<String, Object>> runs = get(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId + "/sync-runs?page=1&size=10",
                adminToken);
        assertThat(runs.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Number) runs.getBody().get("total")).longValue()).isGreaterThanOrEqualTo(3L);
        List<Map<String, Object>> runItems = castList(runs.getBody().get("items"));
        assertThat(runItems).isNotEmpty();
        assertThat(runItems.get(0)).containsEntry("status", "SUCCEEDED");
        assertThat(((Number) runItems.get(0).get("id")).longValue())
                .isEqualTo(((Number) third.getBody().get("id")).longValue());
        assertThat(castList(runItems.get(0).get("requestedSchemas")))
                .containsExactly(SampleMetadataSchema.SCHEMA);
        assertThat(firstRunId).isLessThan(((Number) runItems.get(0).get("id")).longValue());
    }

    @Test
    void deletedTableIsMarkedInactiveAndRestoredWithSameUuids() {
        long sourceId = createSource(unique("gov-src"));
        assertThat(sync(sourceId, List.of(SampleMetadataSchema.SCHEMA)).getBody())
                .containsEntry("status", "SUCCEEDED");
        Map<String, Map<String, Object>> assets = assetsByPhysicalName(sourceId, SampleMetadataSchema.SCHEMA);
        String ordersId = (String) assets.get("orders").get("id");
        String customersId = (String) assets.get("customers").get("id");
        String viewId = (String) assets.get("v_order_summary").get("id");
        Map<String, String> customersColumnIds =
                columnIds(castList(detail(customersId).get("columns")));

        SampleMetadataSchema.dropCustomers(jdbcTemplate);
        ResponseEntity<Map<String, Object>> afterDrop = sync(sourceId, List.of(SampleMetadataSchema.SCHEMA));
        assertThat(afterDrop.getBody()).containsEntry("status", "SUCCEEDED")
                .containsEntry("tableCount", 4)
                .containsEntry("columnCount", 13);

        Map<String, Object> customers = detail(customersId);
        assertThat(customers).containsEntry("active", false).containsEntry("enabled", true);
        for (Map<String, Object> column : maps(customers.get("columns"))) {
            assertThat(column).containsEntry("active", false);
        }
        assertThat(detail(ordersId)).containsEntry("active", true);
        assertThat(detail(viewId)).containsEntry("active", true);

        ResponseEntity<Map<String, Object>> inactive = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&active=false&size=50",
                adminToken);
        assertThat(assetIdsFromList(inactive)).contains(customersId);
        ResponseEntity<Map<String, Object>> active = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&active=true&size=50",
                adminToken);
        assertThat(assetIdsFromList(active)).contains(ordersId, viewId).doesNotContain(customersId);

        SampleMetadataSchema.createCustomers(jdbcTemplate);
        ResponseEntity<Map<String, Object>> afterRestore = sync(sourceId, List.of(SampleMetadataSchema.SCHEMA));
        assertThat(afterRestore.getBody()).containsEntry("status", "SUCCEEDED")
                .containsEntry("tableCount", 5)
                .containsEntry("columnCount", 16);
        Map<String, Object> restored = detail(customersId);
        assertThat(restored).containsEntry("active", true);
        assertThat(columnIds(castList(restored.get("columns")))).isEqualTo(customersColumnIds);
        for (Map<String, Object> column : maps(restored.get("columns"))) {
            assertThat(column).containsEntry("active", true);
        }
        Map<String, Map<String, Object>> afterAssets =
                assetsByPhysicalName(sourceId, SampleMetadataSchema.SCHEMA);
        assertThat(afterAssets.get("customers").get("id")).isEqualTo(customersId);
    }

    @Test
    void defaultSyncUsesAllNonSystemSchemas() {
        long sourceId = createSource(unique("gov-src"));
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId + "/sync",
                Map.of(),
                adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).containsEntry("status", "SUCCEEDED");
        assertThat(castList(response.getBody().get("requestedSchemas"))).isEmpty();
        int tableCount = ((Number) response.getBody().get("tableCount")).intValue();
        assertThat(tableCount).isGreaterThanOrEqualTo(5);

        ResponseEntity<Map<String, Object>> listed = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&size=200",
                adminToken);
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Number) listed.getBody().get("total")).longValue()).isEqualTo(tableCount);
        List<Map<String, Object>> items = castList(listed.getBody().get("items"));
        assertThat(items).anySatisfy(item -> assertThat(item)
                .containsEntry("schemaName", SampleMetadataSchema.SCHEMA)
                .containsEntry("physicalName", "orders"));
        assertThat(items).anySatisfy(item -> assertThat(item)
                .containsEntry("schemaName", "public")
                .containsEntry("physicalName", "sys_user"));
        for (Map<String, Object> item : items) {
            String schemaName = (String) item.get("schemaName");
            assertThat(schemaName).isNotIn("pg_catalog", "information_schema");
            assertThat(schemaName).doesNotStartWith("pg_");
        }
    }

    @Test
    void concurrentSyncRequestsForSameSourceAreSerialized() throws Exception {
        long sourceId = createSource(unique("gov-src"));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ResponseEntity<Map<String, Object>>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    return post(
                            restTemplate,
                            "/api/v1/governance/data-sources/" + sourceId + "/sync",
                            Map.of("schemas", List.of(SampleMetadataSchema.SCHEMA)),
                            adminToken);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<ResponseEntity<Map<String, Object>>> future : futures) {
                ResponseEntity<Map<String, Object>> response = future.get(60, TimeUnit.SECONDS);
                assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
                assertThat(response.getBody()).containsEntry("status", "SUCCEEDED");
            }
        } finally {
            pool.shutdownNow();
        }
        Map<String, Map<String, Object>> assets = assetsByPhysicalName(sourceId, SampleMetadataSchema.SCHEMA);
        assertThat(assets).hasSize(5);
        ResponseEntity<Map<String, Object>> runs = get(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId + "/sync-runs?page=1&size=10",
                adminToken);
        assertThat(((Number) runs.getBody().get("total")).longValue()).isEqualTo(2L);
        for (Map<String, Object> run : maps(runs.getBody().get("items"))) {
            assertThat(run).containsEntry("status", "SUCCEEDED");
        }
    }

    @Test
    void schedulerHandlerIsRegisteredAndRunsMetadataSync() throws Exception {
        long sourceId = createSource(unique("gov-src"));
        TaskHandler handler = taskHandlerRegistry.find(MetadataSyncTaskHandler.TYPE).orElseThrow();
        String taskCode = unique("gov-task");
        RecordingTaskContext context = new RecordingTaskContext(
                taskCode, Map.of("sourceId", sourceId, "schemas", List.of(SampleMetadataSchema.SCHEMA)));

        handler.execute(context);

        assertThat(context.logs).anySatisfy(line -> assertThat(line)
                .contains("governance.metadata-sync")
                .contains("status=SUCCEEDED")
                .contains("tables=5")
                .contains("columns=16"));
        ResponseEntity<Map<String, Object>> runs = get(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId + "/sync-runs?page=1&size=10",
                adminToken);
        Map<String, Object> firstRun = maps(runs.getBody().get("items")).get(0);
        assertThat(firstRun).containsEntry("status", "SUCCEEDED")
                .containsEntry("requestedBy", "scheduler:" + taskCode);
        assertThat(castList(firstRun.get("requestedSchemas"))).containsExactly(SampleMetadataSchema.SCHEMA);
        Long auditCount = jdbcTemplate.queryForObject(
                "select count(*) from audit_log where actor = ? and action = 'GOV_DATA_SOURCE_SYNC' "
                        + "and result = 'success'",
                Long.class,
                "scheduler:" + taskCode);
        assertThat(auditCount).isEqualTo(1L);

        RecordingTaskContext missingSource = new RecordingTaskContext(unique("gov-task"), Map.of());
        assertThatThrownBy(() -> handler.execute(missingSource))
                .isInstanceOf(IllegalArgumentException.class);

        ResponseEntity<Map<String, Object>> handlers =
                get(restTemplate, "/api/v1/scheduler/handlers", adminToken);
        assertThat(handlers.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> handlerItems = castList(handlers.getBody().get("items"));
        assertThat(handlerItems).anySatisfy(item -> assertThat(item)
                .containsEntry("handlerType", MetadataSyncTaskHandler.TYPE));
    }

    @Test
    void staleRunningRunsAreMarkedFailedByRecovery() {
        long sourceId = createSource(unique("gov-src"));
        jdbcTemplate.update(
                "insert into gov_metadata_sync_run (source_id, status, started_at, requested_by) "
                        + "values (?, 'RUNNING', now() - interval '10 minutes', 'crashed-runner')",
                sourceId);
        Long runId = jdbcTemplate.queryForObject(
                "select max(id) from gov_metadata_sync_run where source_id = ?", Long.class, sourceId);

        int recovered = metadataSyncService.recoverStaleRuns();

        assertThat(recovered).isGreaterThanOrEqualTo(1);
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select status, finished_at, error_message from gov_metadata_sync_run where id = ?",
                runId);
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("finished_at")).isNotNull();
        assertThat(row.get("error_message").toString()).contains("interrupted");
        ResponseEntity<Map<String, Object>> source =
                get(restTemplate, "/api/v1/governance/data-sources/" + sourceId, adminToken);
        assertThat(source.getBody()).containsEntry("lastSyncStatus", "FAILED");
    }

    @Test
    void newSyncClosesStaleRunningRunsOfTheSameSource() {
        long sourceId = createSource(unique("gov-src"));
        jdbcTemplate.update(
                "insert into gov_metadata_sync_run (source_id, status, started_at, requested_by) "
                        + "values (?, 'RUNNING', now() - interval '10 minutes', 'crashed-runner')",
                sourceId);
        Long staleRunId = jdbcTemplate.queryForObject(
                "select max(id) from gov_metadata_sync_run where source_id = ?", Long.class, sourceId);

        ResponseEntity<Map<String, Object>> response = sync(sourceId, List.of(SampleMetadataSchema.SCHEMA));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).containsEntry("status", "SUCCEEDED");
        assertThat(jdbcTemplate.queryForObject(
                "select status from gov_metadata_sync_run where id = ?", String.class, staleRunId))
                .isEqualTo("FAILED");
        Long running = jdbcTemplate.queryForObject(
                "select count(*) from gov_metadata_sync_run where source_id = ? and status = 'RUNNING'",
                Long.class,
                sourceId);
        assertThat(running).isZero();
    }

    @Test
    void startupRecoveryOnlyClosesRunsStartedBeforeThisProcess() {
        long sourceId = createSource(unique("gov-src"));
        jdbcTemplate.update(
                "insert into gov_metadata_sync_run (source_id, status, started_at, requested_by) "
                        + "values (?, 'RUNNING', now() - interval '10 minutes', 'old-runner')",
                sourceId);
        Long oldRunId = jdbcTemplate.queryForObject(
                "select max(id) from gov_metadata_sync_run where source_id = ? and requested_by = 'old-runner'",
                Long.class,
                sourceId);
        jdbcTemplate.update(
                "insert into gov_metadata_sync_run (source_id, status, started_at, requested_by) "
                        + "values (?, 'RUNNING', CURRENT_TIMESTAMP, 'fresh-runner')",
                sourceId);
        Long freshRunId = jdbcTemplate.queryForObject(
                "select max(id) from gov_metadata_sync_run where source_id = ? and requested_by = 'fresh-runner'",
                Long.class,
                sourceId);

        // Startup recovery uses the service bean creation time as cutoff: the old
        // run is interrupted by a previous process, the fresh RUNNING run started
        // after this process came up must not be touched.
        int recovered = metadataSyncService.recoverStaleRuns();
        assertThat(recovered).isGreaterThanOrEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "select status from gov_metadata_sync_run where id = ?", String.class, oldRunId))
                .isEqualTo("FAILED");
        assertThat(jdbcTemplate.queryForObject(
                "select status from gov_metadata_sync_run where id = ?", String.class, freshRunId))
                .isEqualTo("RUNNING");
        // The explicit cutoff overload leaves even old rows untouched when the
        // cutoff precedes them (used to simulate a stable process start).
        assertThat(metadataSyncService.recoverStaleRuns(Instant.now().minusSeconds(3600)))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                "select status from gov_metadata_sync_run where id = ?", String.class, oldRunId))
                .isEqualTo("FAILED");

        // Per-source recovery under the advisory lock still closes any RUNNING row
        // of that source (no other sync can be active while the lock is held).
        ResponseEntity<Map<String, Object>> response = sync(sourceId, List.of(SampleMetadataSchema.SCHEMA));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).containsEntry("status", "SUCCEEDED");
        assertThat(jdbcTemplate.queryForObject(
                "select status from gov_metadata_sync_run where id = ?", String.class, freshRunId))
                .isEqualTo("FAILED");
    }

    @Test
    void auditFailureRollsBackMetadataAndLeavesRunFailed() throws Exception {
        long sourceId = createSource(unique("gov-src"));
        TaskHandler handler = taskHandlerRegistry.find(MetadataSyncTaskHandler.TYPE).orElseThrow();
        String taskCode = unique("gov-auditfail");
        jdbcTemplate.execute("drop trigger if exists gov_a_fail_sync_audit_trg on audit_log");
        jdbcTemplate.execute("drop function if exists gov_a_fail_sync_audit()");
        jdbcTemplate.execute("create function gov_a_fail_sync_audit() returns trigger language plpgsql as $$ "
                + "begin if NEW.action = 'GOV_DATA_SOURCE_SYNC' and NEW.result = 'success' "
                + "and NEW.actor like 'scheduler:gov-auditfail%' then "
                + "raise exception 'simulated audit failure'; end if; return NEW; end $$");
        jdbcTemplate.execute("create trigger gov_a_fail_sync_audit_trg before insert on audit_log "
                + "for each row execute function gov_a_fail_sync_audit()");
        try {
            RecordingTaskContext context = new RecordingTaskContext(
                    taskCode, Map.of("sourceId", sourceId, "schemas", List.of(SampleMetadataSchema.SCHEMA)));
            assertThatThrownBy(() -> handler.execute(context))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("metadata sync failed");

            assertThat(jdbcTemplate.queryForObject(
                    "select count(*) from gov_asset where source_id = ?", Long.class, sourceId))
                    .as("metadata writes must roll back with the failed success transaction")
                    .isZero();
            Map<String, Object> latestRun = jdbcTemplate.queryForMap(
                    "select status, error_message from gov_metadata_sync_run "
                            + "where source_id = ? order by id desc limit 1",
                    sourceId);
            assertThat(latestRun.get("status")).isEqualTo("FAILED");
            assertThat(latestRun.get("error_message").toString()).contains("simulated audit failure");
            Map<String, Object> source = jdbcTemplate.queryForMap(
                    "select last_sync_status from gov_data_source where id = ?", sourceId);
            assertThat(source.get("last_sync_status")).isEqualTo("FAILED");
            Long successAudits = jdbcTemplate.queryForObject(
                    "select count(*) from audit_log where actor = ? and action = 'GOV_DATA_SOURCE_SYNC' "
                            + "and result = 'success'",
                    Long.class,
                    "scheduler:" + taskCode);
            assertThat(successAudits).isZero();
            Long failedAudits = jdbcTemplate.queryForObject(
                    "select count(*) from audit_log where actor = ? and action = 'GOV_DATA_SOURCE_SYNC' "
                            + "and result = 'failed'",
                    Long.class,
                    "scheduler:" + taskCode);
            assertThat(failedAudits).isEqualTo(1L);
        } finally {
            jdbcTemplate.execute("drop trigger if exists gov_a_fail_sync_audit_trg on audit_log");
            jdbcTemplate.execute("drop function if exists gov_a_fail_sync_audit()");
        }
    }

    @Test
    void physicalAssetCodeConflictWithExistingAssetIsReportedClearly() {
        String sourceCode = unique("gov-src");
        long sourceId = createSource(sourceCode);
        String conflictingCode = sourceCode + "." + SampleMetadataSchema.SCHEMA + ".orders";
        String existingAssetId = UUID.randomUUID().toString();
        jdbcTemplate.update(
                "insert into gov_asset (id, asset_type, code, name, enabled, active, created_at, updated_at) "
                        + "values (?::uuid, 'LOGICAL_MODEL', ?, '冲突逻辑模型', true, true, now(), now())",
                existingAssetId,
                conflictingCode);
        try {
            ResponseEntity<Map<String, Object>> response =
                    sync(sourceId, List.of(SampleMetadataSchema.SCHEMA));
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(response.getBody()).containsEntry("status", "FAILED");
            assertThat(response.getBody().get("errorMessage").toString())
                    .contains("asset code already exists")
                    .contains(conflictingCode)
                    .contains("existing assetType: LOGICAL_MODEL");
            assertThat(jdbcTemplate.queryForObject(
                    "select count(*) from gov_asset where source_id = ?", Long.class, sourceId)).isZero();
        } finally {
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'asset' and resource_id = ?", existingAssetId);
            jdbcTemplate.update("delete from gov_asset where id = ?::uuid", existingAssetId);
        }
    }

    private long createSource(String code) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        payload.put("name", "演示数据源");
        payload.put("sourceType", "POSTGRESQL");
        payload.put("jdbcUrl", testJdbcUrl);
        payload.put("username", testDbUsername);
        payload.put("password", testDbPassword);
        payload.put("description", "Phase 4A metadata sync");
        payload.put("enabled", true);
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/data-sources", payload, adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = idOf(response);
        createdSourceIds.add(id);
        return id;
    }

    private ResponseEntity<Map<String, Object>> sync(long sourceId, List<String> schemas) {
        return post(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId + "/sync",
                Map.of("schemas", schemas),
                adminToken);
    }

    private Map<String, Object> detail(String assetId) {
        ResponseEntity<Map<String, Object>> response =
                get(restTemplate, "/api/v1/governance/assets/" + assetId, adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private Map<String, Map<String, Object>> assetsByPhysicalName(long sourceId, String schemaName) {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&size=200",
                adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Map<String, Object> item : maps(response.getBody().get("items"))) {
            if (schemaName.equals(item.get("schemaName"))) {
                result.put((String) item.get("physicalName"), item);
            }
        }
        return result;
    }

    private static Map<String, String> assetIds(Map<String, Map<String, Object>> assets) {
        Map<String, String> ids = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : assets.entrySet()) {
            ids.put(entry.getKey(), (String) entry.getValue().get("id"));
        }
        return ids;
    }

    private static Map<String, String> columnIds(List<Map<String, Object>> columns) {
        Map<String, String> ids = new LinkedHashMap<>();
        for (Map<String, Object> column : columns) {
            ids.put((String) column.get("name"), (String) column.get("id"));
        }
        return ids;
    }

    private static Map<String, Map<String, Object>> byName(List<Map<String, Object>> items) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            result.put((String) item.get("name"), item);
        }
        return result;
    }

    private static List<String> assetIdsFromList(ResponseEntity<Map<String, Object>> response) {
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> item : maps(response.getBody().get("items"))) {
            ids.add((String) item.get("id"));
        }
        return ids;
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> castList(Object value) {
        return (List<T>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return (List<Map<String, Object>>) value;
    }

    /**
     * Minimal in-memory TaskContext for invoking the handler without Quartz.
     */
    private static final class RecordingTaskContext implements TaskContext {

        private final String taskCode;
        private final Map<String, Object> params;
        private final List<String> logs = new ArrayList<>();
        private final TaskLogger logger = new TaskLogger() {
            @Override
            public void debug(String message) {
                logs.add("DEBUG " + message);
            }

            @Override
            public void info(String message) {
                logs.add("INFO " + message);
            }

            @Override
            public void warn(String message) {
                logs.add("WARN " + message);
            }

            @Override
            public void error(String message) {
                logs.add("ERROR " + message);
            }
        };

        private RecordingTaskContext(String taskCode, Map<String, Object> params) {
            this.taskCode = taskCode;
            this.params = params;
        }

        @Override
        public UUID runId() {
            return UUID.randomUUID();
        }

        @Override
        public String taskCode() {
            return taskCode;
        }

        @Override
        public int attempt() {
            return 1;
        }

        @Override
        public String idempotencyKey() {
            return taskCode;
        }

        @Override
        public Map<String, Object> params() {
            return params;
        }

        @Override
        public TaskLogger logger() {
            return logger;
        }

        @Override
        public Integer timeoutSeconds() {
            return null;
        }

        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public boolean isTimedOut() {
            return false;
        }
    }
}
