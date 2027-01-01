package io.github.datagenplorix.commonbase.market;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsSampleSchema;
import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;
import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;

/**
 * Shared Phase 8 market fixture against real PostgreSQL:
 *
 * <ul>
 *   <li>a commented {@code analytics_sample} schema with the {@code customers}
 *       table and data (incl. formula-looking and quoted values);</li>
 *   <li>a real data source row, physical asset/columns and an analytics
 *       dataset created through the real analytics REST API (fields: id,
 *       customer_name, phone, email, balance, status, note);</li>
 *   <li>RBAC actors created through the real system APIs (roles, users, JWT
 *       login) with only the permissions a test needs.</li>
 * </ul>
 *
 * <p>Every test owns unique codes/usernames; cleanup removes only rows created
 * here: products (versions/applications/grants/audits), datasets, policies,
 * users/roles, the data source and the sample schema.</p>
 */
@MarketIntegrationTest
public abstract class MarketIntegrationTestBase {

    protected static final String USER_PASSWORD = MarketTestSupport.USER_PASSWORD;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected TestRestTemplate restTemplate;

    @Autowired
    protected PasswordCipher passwordCipher;

    @Value("${spring.datasource.url}")
    protected String testJdbcUrl;

    @Value("${spring.datasource.username}")
    protected String testDbUsername;

    @Value("${spring.datasource.password}")
    protected String testDbPassword;

    protected String adminToken;
    protected long sourceId;
    protected UUID customersAssetId;
    protected final Map<String, UUID> customerColumns = new LinkedHashMap<>();
    protected UUID datasetId;
    protected final Map<String, UUID> fieldIds = new LinkedHashMap<>();
    protected final List<UUID> productIds = new ArrayList<>();
    protected final List<UUID> datasetIds = new ArrayList<>();
    protected final List<Long> roleIds = new ArrayList<>();
    protected final List<Long> userIds = new ArrayList<>();
    protected final List<String> usernames = new ArrayList<>();
    protected final List<Long> policyIds = new ArrayList<>();

    private MarketActor reviewerActor;
    private MarketActor consumerActor;
    private MarketActor approverActor;

    @BeforeEach
    void setUpMarketFixture() {
        AnalyticsSampleSchema.create(jdbcTemplate);
        adminToken = MarketTestSupport.adminToken(restTemplate);

        sourceId = AnalyticsTestSupport.insertDataSource(
                jdbcTemplate, passwordCipher, testJdbcUrl, testDbUsername, testDbPassword);
        customersAssetId = AnalyticsTestSupport.insertPhysicalAsset(
                jdbcTemplate, sourceId, "PHYSICAL_TABLE", "market-customers",
                AnalyticsSampleSchema.SCHEMA, "customers");
        customerColumns.put("id", AnalyticsTestSupport.insertColumn(
                jdbcTemplate, customersAssetId, "id", "id", "BIGINT", 1, true));
        customerColumns.put("name", AnalyticsTestSupport.insertColumn(
                jdbcTemplate, customersAssetId, "name", "name", "VARCHAR(64)", 2, true));
        customerColumns.put("phone", AnalyticsTestSupport.insertColumn(
                jdbcTemplate, customersAssetId, "phone", "phone", "VARCHAR(32)", 3, true));
        customerColumns.put("email", AnalyticsTestSupport.insertColumn(
                jdbcTemplate, customersAssetId, "email", "email", "VARCHAR(128)", 4, true));
        customerColumns.put("balance", AnalyticsTestSupport.insertColumn(
                jdbcTemplate, customersAssetId, "balance", "balance", "NUMERIC(12,2)", 5, true));
        customerColumns.put("status", AnalyticsTestSupport.insertColumn(
                jdbcTemplate, customersAssetId, "status", "status", "VARCHAR(16)", 6, true));
        customerColumns.put("note", AnalyticsTestSupport.insertColumn(
                jdbcTemplate, customersAssetId, "note", "note", "TEXT", 7, true));

        createCustomersDatasetThroughApi();
    }

    @AfterEach
    void tearDownMarketFixture() {
        try {
            // Include products a test created for a tracked dataset but did not
            // explicitly track, so foreign keys never block cleanup.
            for (UUID trackedDatasetId : datasetIds) {
                for (UUID productId : jdbcTemplate.queryForList(
                        "select id from mkt_product where dataset_id = ?", UUID.class, trackedDatasetId)) {
                    if (!productIds.contains(productId)) {
                        productIds.add(productId);
                    }
                }
            }
            for (UUID productId : productIds) {
                MarketTestSupport.cleanupProduct(jdbcTemplate, productId);
            }
            productIds.clear();
            for (Long policyId : policyIds) {
                AnalyticsTestSupport.deletePolicy(jdbcTemplate, policyId);
            }
            policyIds.clear();
            for (UUID trackedDatasetId : datasetIds) {
                AnalyticsTestSupport.cleanupDataset(jdbcTemplate, trackedDatasetId);
            }
            datasetIds.clear();
            AnalyticsTestSupport.cleanupUserAndRole(jdbcTemplate, userIds, usernames, roleIds);
            userIds.clear();
            usernames.clear();
            roleIds.clear();
            if (sourceId > 0) {
                AnalyticsTestSupport.cleanupSource(jdbcTemplate, sourceId);
                sourceId = 0;
            }
        } finally {
            AnalyticsSampleSchema.drop(jdbcTemplate);
            reviewerActor = null;
            consumerActor = null;
            approverActor = null;
        }
    }

    private void createCustomersDatasetThroughApi() {
        List<Map<String, Object>> fields = List.of(
                field("id", customerColumns.get("id")),
                field("customer_name", customerColumns.get("name")),
                field("phone", customerColumns.get("phone")),
                field("email", customerColumns.get("email")),
                field("balance", customerColumns.get("balance")),
                field("status", customerColumns.get("status")),
                field("note", customerColumns.get("note")));
        ResponseEntity<Map<String, Object>> created = MarketTestSupport.post(
                restTemplate,
                "/api/v1/analytics/datasets",
                MarketTestSupport.mapOf(
                        "code", MarketTestSupport.unique("market_ds"),
                        "name", "Market test customers",
                        "description", "Phase 8 market test dataset",
                        "assetId", customersAssetId,
                        "enabled", true,
                        "fields", fields),
                adminToken);
        assertThat(created.getStatusCode()).as("create dataset: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        datasetId = MarketTestSupport.uuidOf(created, "id");
        datasetIds.add(datasetId);
        for (Object entry : MarketTestSupport.listOf(created.getBody(), "fields")) {
            Map<String, Object> field = MarketTestSupport.asMap(entry);
            fieldIds.put((String) field.get("name"), UUID.fromString((String) field.get("id")));
        }
        assertThat(fieldIds).containsKeys(
                "id", "customer_name", "phone", "email", "balance", "status", "note");
    }

    private static Map<String, Object> field(String name, UUID sourceColumnId) {
        return MarketTestSupport.mapOf("name", name, "sourceColumnId", sourceColumnId);
    }

    // ------------------------------------------------------------------
    // Actors (real system APIs + real JWT login)
    // ------------------------------------------------------------------

    protected record MarketActor(long userId, String username, long roleId, String token) {
    }

    protected record PublishedProduct(UUID id, String code, UUID versionId, int versionNo) {
    }

    protected record GrantFixture(UUID applicationId, UUID grantId) {
    }

    /**
     * Creates a user whose role holds exactly the given API resource codes.
     * The actor is tracked for cleanup.
     */
    protected MarketActor actor(String... permissionCodes) {
        String username = MarketTestSupport.unique("market-user");
        long roleId = AnalyticsTestSupport.createRole(restTemplate, adminToken, permissionCodes);
        long userId = AnalyticsTestSupport.createUser(
                restTemplate, adminToken, username, USER_PASSWORD, roleId);
        roleIds.add(roleId);
        userIds.add(userId);
        usernames.add(username);
        String token = MarketTestSupport.loginAndGetToken(restTemplate, username, USER_PASSWORD);
        return new MarketActor(userId, username, roleId, token);
    }

    /** Actor holding only {@code market:product:review}, used to approve products created by admin/others. */
    protected MarketActor reviewer() {
        if (reviewerActor == null) {
            reviewerActor = actor("market:product:review");
        }
        return reviewerActor;
    }

    /** Consumer with product catalog/request/grant/delivery permissions but NO analytics permission. */
    protected MarketActor consumer() {
        if (consumerActor == null) {
            consumerActor = actor(
                    "market:product:read",
                    "market:request:create",
                    "market:request:read",
                    "market:request:cancel",
                    "market:grant:read",
                    "market:delivery:query",
                    "market:delivery:export");
        }
        return consumerActor;
    }

    /** Approver/revoker role (approve, reject, grant read/revoke). */
    protected MarketActor approver() {
        if (approverActor == null) {
            approverActor = actor(
                    "market:request:approve",
                    "market:request:reject",
                    "market:grant:read",
                    "market:grant:revoke");
        }
        return approverActor;
    }

    // ------------------------------------------------------------------
    // Product / application helpers (real REST calls)
    // ------------------------------------------------------------------

    protected UUID createDraftProduct(
            String token,
            String code,
            List<UUID> fields,
            String deliveryMode,
            String category,
            List<String> tags) {
        String name = "Product " + code;
        ResponseEntity<Map<String, Object>> created = MarketTestSupport.post(
                restTemplate,
                "/api/v1/market/products",
                MarketTestSupport.mapOf(
                        "code", code,
                        "name", name,
                        "description", "Phase 8 test product",
                        "category", category,
                        "tags", tags,
                        "datasetId", datasetId,
                        "fieldIds", fields,
                        "deliveryMode", deliveryMode),
                token);
        assertThat(created.getStatusCode()).as("create product: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID productId = MarketTestSupport.uuidOf(created, "id");
        productIds.add(productId);
        return productId;
    }

    protected UUID createDraftProduct(String token, String code, List<UUID> fields, String deliveryMode) {
        return createDraftProduct(token, code, fields, deliveryMode, "sales", List.of("tag-a", "tag-b"));
    }

    /**
     * Creates, submits and approves a product with admin as creator/submitter
     * and the dedicated reviewer actor as approver; the product is PUBLISHED
     * with version 1.
     */
    protected PublishedProduct publishProduct(String codePrefix, List<UUID> fields, String deliveryMode) {
        String code = MarketTestSupport.unique(codePrefix);
        UUID productId = createDraftProduct(
                adminToken, code, fields, deliveryMode, "sales", List.of("tag-a", "tag-b"));
        ResponseEntity<Map<String, Object>> submitted = MarketTestSupport.post(
                restTemplate, "/api/v1/market/products/" + productId + "/submit", null, adminToken);
        assertThat(submitted.getStatusCode()).as("submit product: %s", submitted.getBody())
                .isEqualTo(HttpStatus.OK);
        UUID versionId = MarketTestSupport.uuidOf(submitted, "pendingVersionId");
        ResponseEntity<Map<String, Object>> reviewed = MarketTestSupport.post(
                restTemplate,
                "/api/v1/market/products/" + productId + "/review",
                MarketTestSupport.mapOf("decision", "APPROVE", "comment", "approved by reviewer"),
                reviewer().token());
        assertThat(reviewed.getStatusCode()).as("approve product: %s", reviewed.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(reviewed.getBody())
                .containsEntry("status", "PUBLISHED")
                .containsEntry("publishedVersionId", versionId.toString())
                .containsEntry("publishedVersionNo", 1);
        return new PublishedProduct(productId, code, versionId, 1);
    }

    protected PublishedProduct publishProduct(String codePrefix, List<UUID> fields) {
        return publishProduct(codePrefix, fields, "API");
    }

    /** Applies for a PUBLISHED product as {@code applicant} and approves it as {@code approver}. */
    protected GrantFixture grantFor(UUID productId, MarketActor applicant, MarketActor approver) {
        ResponseEntity<Map<String, Object>> applied = MarketTestSupport.post(
                restTemplate,
                "/api/v1/market/applications",
                MarketTestSupport.mapOf(
                        "productId", productId,
                        "purpose", "Phase 8 integration test usage"),
                applicant.token());
        assertThat(applied.getStatusCode()).as("apply: %s", applied.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID applicationId = MarketTestSupport.uuidOf(applied, "id");
        ResponseEntity<Map<String, Object>> approved = MarketTestSupport.post(
                restTemplate,
                "/api/v1/market/applications/" + applicationId + "/approve",
                MarketTestSupport.mapOf("comment", "approved for integration test"),
                approver.token());
        assertThat(approved.getStatusCode()).as("approve: %s", approved.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody()).containsEntry("status", "APPROVED");
        UUID grantId = MarketTestSupport.uuidOf(approved, "grantId");
        return new GrantFixture(applicationId, grantId);
    }

    protected void offlineProduct(String token, UUID productId) {
        ResponseEntity<Map<String, Object>> offline = MarketTestSupport.post(
                restTemplate, "/api/v1/market/products/" + productId + "/offline", null, token);
        assertThat(offline.getStatusCode()).as("offline: %s", offline.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(offline.getBody()).containsEntry("status", "OFFLINE");
    }

    // ------------------------------------------------------------------
    // Data policies (real system API)
    // ------------------------------------------------------------------

    protected long createColumnPolicy(
            long userId, UUID columnId, String action, String effect, String maskType) {
        ResponseEntity<Map<String, Object>> created = MarketTestSupport.post(
                restTemplate,
                "/api/v1/system/data-policies",
                MarketTestSupport.mapOf(
                        "subjectType", "USER",
                        "subjectId", String.valueOf(userId),
                        "resourceType", "COLUMN",
                        "resourceId", columnId.toString(),
                        "action", action,
                        "effect", effect,
                        "maskType", maskType,
                        "enabled", true),
                adminToken);
        assertThat(created.getStatusCode()).as("create policy: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        long policyId = MarketTestSupport.idOf(created);
        policyIds.add(policyId);
        return policyId;
    }

    /** Moves a grant's expiry into the past (database-level time travel for expiry tests). */
    protected void expireGrant(UUID grantId) {
        jdbcTemplate.update(
                "update mkt_product_grant set expires_at = ? where id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(60)),
                grantId);
    }
}
