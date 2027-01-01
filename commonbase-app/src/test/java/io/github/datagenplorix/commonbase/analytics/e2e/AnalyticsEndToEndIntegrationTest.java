package io.github.datagenplorix.commonbase.analytics.e2e;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.createRole;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.createUser;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.idOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.items;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.postForBytes;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsIntegrationTest;
import io.github.datagenplorix.commonbase.analytics.query.AnalyticsSampleSchema;
import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;

/**
 * Phase 6 acceptance closure against real PostgreSQL, exercising every layer
 * with real APIs instead of direct fixtures where possible:
 *
 * <pre>
 * governance data source API -> metadata sync -> catalog API -> analytics
 * dataset API -> system role/user API -> system data policy API ->
 * restricted user query (DENY/MASK) -> CSV export (EXPORT policy) -> audits
 * </pre>
 *
 * Queries and exports execute through the Phase 5 {@code QueryService}; data
 * policies are evaluated by the Phase 2 {@code PermissionEvaluator} called by
 * the engine. Test data is removed afterwards.
 */
@AnalyticsIntegrationTest
class AnalyticsEndToEndIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TestRestTemplate restTemplate;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private long sourceId;
    private UUID customersAssetId;
    private UUID datasetId;
    private final Map<String, UUID> columnIds = new LinkedHashMap<>();
    private final Map<String, UUID> fieldIds = new LinkedHashMap<>();
    private final List<UUID> datasetIds = new ArrayList<>();
    private final List<Long> roleIds = new ArrayList<>();
    private final List<Long> userIds = new ArrayList<>();
    private final List<String> usernames = new ArrayList<>();
    private final List<Long> policyIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        AnalyticsSampleSchema.create(jdbcTemplate);
        adminToken = adminToken(restTemplate);
    }

    @AfterEach
    void tearDown() {
        for (UUID id : datasetIds) {
            AnalyticsTestSupport.cleanupDataset(jdbcTemplate, id);
        }
        datasetIds.clear();
        for (Long policyId : policyIds) {
            AnalyticsTestSupport.deletePolicy(jdbcTemplate, policyId);
        }
        policyIds.clear();
        AnalyticsTestSupport.cleanupUserAndRole(jdbcTemplate, userIds, usernames, roleIds);
        userIds.clear();
        usernames.clear();
        roleIds.clear();
        if (sourceId > 0) {
            AnalyticsTestSupport.cleanupSource(jdbcTemplate, sourceId);
            sourceId = 0;
        }
        AnalyticsSampleSchema.drop(jdbcTemplate);
    }

    @Test
    void dataSourceToDatasetToPolicyToQueryMaskExportAndAudit() {
        createGovernanceSourceAndSync();
        createDatasetFromCatalogAsset();
        RestrictedUserActor restricted = createRestrictedActor();
        createPoliciesThroughSystemApi(restricted.userId());

        // Dataset detail for the restricted user: DENY fields hidden, MASK field marked.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/datasets/" + datasetId, restricted.token());
        assertThat(detail.getStatusCode()).as("detail: %s", detail.getBody()).isEqualTo(HttpStatus.OK);
        List<String> visible = listOf(detail.getBody(), "fields").stream()
                .map(entry -> (String) asMap(entry).get("name"))
                .toList();
        assertThat(visible).doesNotContain("email", "note");
        assertThat(visible).contains("id", "customer_name", "phone", "balance", "status");
        Map<String, Object> phoneField = listOf(detail.getBody(), "fields").stream()
                .map(AnalyticsTestSupport::asMap)
                .filter(field -> "phone".equals(field.get("name")))
                .findFirst()
                .orElseThrow();
        assertThat(phoneField).containsEntry("masked", true).containsEntry("maskType", "PARTIAL");
        assertThat(((Number) detail.getBody().get("fieldCount")).longValue()).isEqualTo(7L);

        // Query: status filter is evaluated although status is not selected and
        // has no policy; phone is masked by the engine.
        String maskedPhone = "1" + "*".repeat(9) + "0";
        Map<String, Object> queryBody = mapOf(
                "fields", List.of(
                        fieldIds.get("id"),
                        fieldIds.get("customer_name"),
                        fieldIds.get("phone"),
                        fieldIds.get("balance")),
                "filters", List.of(mapOf(
                        "fieldId", fieldIds.get("status"), "operator", "EQ", "value", "active")),
                "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC")),
                "page", 1,
                "size", 2);
        ResponseEntity<Map<String, Object>> queried = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                queryBody,
                restricted.token());
        assertThat(queried.getStatusCode()).as("query: %s", queried.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(queried.getBody()).containsEntry("page", 1).containsEntry("size", 2)
                .containsEntry("truncated", true);
        List<?> columns = listOf(queried.getBody(), "columns");
        assertThat(columns.stream().map(entry -> (String) asMap(entry).get("name")).toList())
                .containsExactly("id", "customer_name", "phone", "balance");
        assertThat(columns.stream().map(entry -> asMap(entry).get("masked")).toList())
                .containsExactly(false, false, true, false);
        List<?> rows = listOf(queried.getBody(), "rows");
        assertThat(rows).hasSize(2);
        List<?> firstRow = (List<?>) rows.get(0);
        assertThat(((Number) firstRow.get(0)).longValue()).isEqualTo(1L);
        assertThat(firstRow.get(1)).isEqualTo("Alice");
        assertThat(firstRow.get(2)).isEqualTo(maskedPhone);
        assertThat(((Number) firstRow.get(3)).doubleValue()).isEqualTo(12345.67);
        List<?> secondRow = (List<?>) rows.get(1);
        assertThat(((Number) secondRow.get(0)).longValue()).isEqualTo(3L);
        assertThat(secondRow.get(1)).isEqualTo("C, \"quoted\"");
        assertThat(secondRow.get(2)).isEqualTo(maskedPhone);
        assertThat((String) queried.getBody().toString()).doesNotContain("13800138000");

        // Query touching DENY columns is rejected (selected and filter-only).
        ResponseEntity<Map<String, Object>> deniedEmail = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf("fields", List.of(fieldIds.get("id"), fieldIds.get("email"))),
                restricted.token());
        assertThat(deniedEmail.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(deniedEmail.getBody()).containsEntry("error", "forbidden");
        assertThat((String) deniedEmail.getBody().get("message"))
                .contains("column access denied")
                .contains(columnIds.get("email").toString());

        ResponseEntity<Map<String, Object>> deniedFilter = post(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/query",
                mapOf(
                        "fields", List.of(fieldIds.get("id")),
                        "filters", List.of(mapOf(
                                "fieldId", fieldIds.get("note"), "operator", "EQ", "value", "plain"))),
                restricted.token());
        assertThat(deniedFilter.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Export: masked CSV through the engine with EXPORT action.
        Map<String, Object> exportBody = mapOf(
                "fields", List.of(
                        fieldIds.get("id"),
                        fieldIds.get("customer_name"),
                        fieldIds.get("phone")),
                "filters", List.of(mapOf(
                        "fieldId", fieldIds.get("status"), "operator", "EQ", "value", "active")),
                "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC")));
        ResponseEntity<byte[]> exported = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/export",
                exportBody,
                restricted.token());
        assertThat(exported.getStatusCode()).as("export status").isEqualTo(HttpStatus.OK);
        assertThat(exported.getHeaders().getContentType().toString()).contains("text/csv");
        assertThat(exported.getHeaders().getFirst("Content-Disposition"))
                .contains("attachment")
                .contains("dataset-" + datasetId + ".csv");
        String csv = new String(exported.getBody(), StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        assertThat(lines[0]).isEqualTo("id,customer_name,phone");
        assertThat(lines).hasSize(4);
        assertThat(lines[1]).isEqualTo("1,Alice," + maskedPhone);
        assertThat(csv).doesNotContain("13800138000");

        // Export policy (EXPORT DENY on balance) cannot be bypassed by the
        // successful QUERY on balance; the error body is still JSON.
        ResponseEntity<byte[]> deniedExport = postForBytes(
                restTemplate,
                "/api/v1/analytics/datasets/" + datasetId + "/export",
                mapOf(
                        "fields", List.of(fieldIds.get("id"), fieldIds.get("balance")),
                        "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC"))),
                restricted.token());
        assertThat(deniedExport.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(deniedExport.getHeaders().getContentType().toString()).contains("application/json");
        String deniedBody = new String(deniedExport.getBody(), StandardCharsets.UTF_8);
        assertThat(deniedBody).contains("\"error\":\"forbidden\"").doesNotContain("12345.67");

        // Audit closure under the restricted actor: policy denials, masks,
        // query success/failure and export success/failure.
        List<Map<String, Object>> audits = AnalyticsTestSupport.auditRows(
                jdbcTemplate, restricted.username());
        assertThat(audits).isNotEmpty();
        assertThat(audits).allSatisfy(row -> {
            Object resourceType = row.get("resource_type");
            if ("data_source".equals(resourceType)) {
                assertThat(row.get("resource_id")).isEqualTo(String.valueOf(sourceId));
            }
        });
        List<Map<String, Object>> denyAudits = audits.stream()
                .filter(row -> "POLICY_DENY".equals(row.get("action")))
                .toList();
        assertThat(denyAudits).hasSize(3);
        assertThat(denyAudits).allSatisfy(row -> {
            assertThat(row).containsEntry("result", "denied");
            assertThat((String) row.get("detail")).doesNotContain("13800138000").doesNotContain("alice@example.com");
        });
        assertThat(denyAudits.stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(auditDetail -> auditDetail.contains("action=QUERY")
                        && auditDetail.contains("columnIds=" + columnIds.get("email")))
                .anyMatch(auditDetail -> auditDetail.contains("action=QUERY")
                        && auditDetail.contains("columnIds=" + columnIds.get("note")))
                .anyMatch(auditDetail -> auditDetail.contains("action=EXPORT")
                        && auditDetail.contains("columnIds=" + columnIds.get("balance")));
        List<Map<String, Object>> maskAudits = audits.stream()
                .filter(row -> "POLICY_MASK".equals(row.get("action")))
                .toList();
        assertThat(maskAudits).hasSize(2);
        assertThat(maskAudits.stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(auditDetail -> auditDetail.contains("action=QUERY")
                        && auditDetail.contains("maskedColumns=1"))
                .anyMatch(auditDetail -> auditDetail.contains("action=EXPORT")
                        && auditDetail.contains("maskedColumns=1"));
        assertThat(audits.stream().filter(row -> "QUERY".equals(row.get("action"))
                && "success".equals(row.get("result"))).count()).isEqualTo(1);
        assertThat(audits.stream().filter(row -> "QUERY".equals(row.get("action"))
                && "failed".equals(row.get("result"))).count()).isEqualTo(2);
        assertThat(audits.stream().filter(row -> "EXPORT".equals(row.get("action"))
                && "success".equals(row.get("result"))).count()).isEqualTo(1);
        assertThat(audits.stream().filter(row -> "EXPORT".equals(row.get("action"))
                && "failed".equals(row.get("result"))).count()).isEqualTo(1);
        // No audit detail anywhere contains result values or the raw phone.
        for (Map<String, Object> row : audits) {
            String auditDetail = String.valueOf(row.get("detail"));
            assertThat(auditDetail)
                    .doesNotContain("13800138000")
                    .doesNotContain("13900139000")
                    .doesNotContain("alice@example.com")
                    .doesNotContain("12345.67");
        }
        assertThat(AnalyticsTestSupport.auditRows(jdbcTemplate, restricted.username(), "EXPORT", "success"))
                .hasSize(1);

        // Dataset creation by admin is audited as ANA_DATASET_CREATE.
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from audit_log where actor = 'test-admin' and action = 'ANA_DATASET_CREATE' "
                        + "and result = 'success' and resource_type = 'dataset' and resource_id = ?",
                datasetId.toString())).isEqualTo(1L);
        // Five policies were created through the system API and audited.
        assertThat(AnalyticsTestSupport.count(
                jdbcTemplate,
                "select count(*) from audit_log where actor = 'test-admin' and action = 'DATA_POLICY_CREATE' "
                        + "and result = 'success' and resource_type = 'data_policy' "
                        + "and resource_id in (?, ?, ?, ?, ?)",
                String.valueOf(policyIds.get(0)),
                String.valueOf(policyIds.get(1)),
                String.valueOf(policyIds.get(2)),
                String.valueOf(policyIds.get(3)),
                String.valueOf(policyIds.get(4)))).isEqualTo(5L);
    }

    // ------------------------------------------------------------------

    private void createGovernanceSourceAndSync() {
        ResponseEntity<Map<String, Object>> createdSource = post(
                restTemplate,
                "/api/v1/governance/data-sources",
                mapOf(
                        "code", unique("e2e_src"),
                        "name", "E2E analytics source",
                        "sourceType", "POSTGRESQL",
                        "jdbcUrl", testJdbcUrl,
                        "username", testDbUsername,
                        "password", testDbPassword,
                        "description", "Phase 6 end-to-end test source",
                        "enabled", true),
                adminToken);
        assertThat(createdSource.getStatusCode()).as("create source: %s", createdSource.getBody())
                .isEqualTo(HttpStatus.CREATED);
        sourceId = idOf(createdSource);
        assertThat(createdSource.getBody()).doesNotContainKey("password");
        assertThat(createdSource.getBody()).doesNotContainKey("passwordCipher");

        ResponseEntity<Map<String, Object>> sync = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + sourceId + "/sync",
                mapOf("schemas", List.of(AnalyticsSampleSchema.SCHEMA)),
                adminToken);
        assertThat(sync.getStatusCode()).as("sync: %s", sync.getBody()).isEqualTo(HttpStatus.CREATED);
        assertThat(sync.getBody()).containsEntry("status", "SUCCEEDED");
        assertThat(((Number) sync.getBody().get("tableCount")).intValue()).isGreaterThanOrEqualTo(3);

        ResponseEntity<Map<String, Object>> assets = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId
                        + "&assetType=PHYSICAL_TABLE&keyword=customers&size=50",
                adminToken);
        assertThat(assets.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> customers = items(assets).stream()
                .filter(asset -> "customers".equals(asset.get("physicalName")))
                .findFirst()
                .orElseThrow();
        customersAssetId = UUID.fromString((String) customers.get("id"));
        assertThat(customers).containsEntry("active", true).containsEntry("enabled", true);

        ResponseEntity<Map<String, Object>> assetDetail = get(
                restTemplate, "/api/v1/governance/assets/" + customersAssetId, adminToken);
        assertThat(assetDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        for (Object entry : listOf(assetDetail.getBody(), "columns")) {
            Map<String, Object> column = asMap(entry);
            columnIds.put((String) column.get("name"), UUID.fromString((String) column.get("id")));
        }
        assertThat(columnIds).containsKeys("id", "name", "phone", "email", "balance", "status", "note");
    }

    private void createDatasetFromCatalogAsset() {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                mapOf(
                        "code", unique("e2e_customers_ds"),
                        "name", "E2E customers",
                        "description", "End-to-end dataset from synced physical asset",
                        "assetId", customersAssetId,
                        "enabled", true,
                        "fields", List.of(
                                mapOf("name", "id", "sourceColumnId", columnIds.get("id")),
                                mapOf("name", "customer_name", "sourceColumnId", columnIds.get("name")),
                                mapOf("name", "phone", "sourceColumnId", columnIds.get("phone")),
                                mapOf("name", "email", "sourceColumnId", columnIds.get("email")),
                                mapOf("name", "balance", "sourceColumnId", columnIds.get("balance")),
                                mapOf("name", "status", "sourceColumnId", columnIds.get("status")),
                                mapOf("name", "note", "sourceColumnId", columnIds.get("note")))),
                adminToken);
        assertThat(created.getStatusCode()).as("create dataset: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        datasetId = uuidOf(created, "id");
        datasetIds.add(datasetId);
        assertThat(((Number) created.getBody().get("fieldCount")).longValue()).isEqualTo(7L);
        for (Object entry : listOf(created.getBody(), "fields")) {
            Map<String, Object> field = asMap(entry);
            fieldIds.put((String) field.get("name"), UUID.fromString((String) field.get("id")));
        }
    }

    private RestrictedUserActor createRestrictedActor() {
        String username = unique("e2e-user");
        long roleId = createRole(
                restTemplate,
                adminToken,
                "analytics:dataset:read",
                "analytics:dataset:query",
                "analytics:dataset:export");
        long userId = createUser(
                restTemplate, adminToken, username, AnalyticsTestSupport.USER_PASSWORD, roleId);
        roleIds.add(roleId);
        userIds.add(userId);
        usernames.add(username);
        String token = loginAndGetToken(restTemplate, username, AnalyticsTestSupport.USER_PASSWORD);
        return new RestrictedUserActor(userId, username, token);
    }

    private void createPoliciesThroughSystemApi(long userId) {
        // QUERY DENY on email and note (selected and filter-only denial).
        createPolicy(userId, "COLUMN", columnIds.get("email"), "QUERY", "DENY", null);
        createPolicy(userId, "COLUMN", columnIds.get("note"), "QUERY", "DENY", null);
        // QUERY MASK PARTIAL on phone.
        createPolicy(userId, "COLUMN", columnIds.get("phone"), "QUERY", "MASK", "PARTIAL");
        // EXPORT is evaluated with its own action: mask phone on export too so
        // the CSV never contains the raw value.
        createPolicy(userId, "COLUMN", columnIds.get("phone"), "EXPORT", "MASK", "PARTIAL");
        // EXPORT DENY on balance: QUERY is allowed, EXPORT is not.
        createPolicy(userId, "COLUMN", columnIds.get("balance"), "EXPORT", "DENY", null);
    }

    private void createPolicy(
            long userId,
            String resourceType,
            UUID resourceId,
            String action,
            String effect,
            String maskType) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("subjectType", "USER");
        body.put("subjectId", String.valueOf(userId));
        body.put("resourceType", resourceType);
        body.put("resourceId", resourceId.toString());
        body.put("action", action);
        body.put("effect", effect);
        body.put("maskType", maskType);
        body.put("enabled", true);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/system/data-policies", body, adminToken);
        assertThat(created.getStatusCode()).as("create policy: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        policyIds.add(idOf(created));
    }

    private record RestrictedUserActor(long userId, String username, String token) {
    }
}
