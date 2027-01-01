package io.github.datagenplorix.commonbase.analytics.query;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.createRole;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.createUser;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.insertColumn;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.insertDataSource;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.insertPhysicalAsset;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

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

import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;

/**
 * Shared Phase 6A fixture: a commented PostgreSQL schema, a real data source
 * row, the physical assets/columns for {@code customers}, {@code orders} and
 * the {@code customer_contacts} view, and two datasets created through the
 * real analytics REST API.
 *
 * <p>Everything is created with unique codes and removed again in
 * {@link #tearDownAnalyticsFixture()} (datasets, templates, policies, users,
 * roles, assets, data source, schema). Tests only add rows they own.</p>
 */
@AnalyticsIntegrationTest
public abstract class AnalyticsIntegrationTestBase {

    protected static final String DATASET_CUSTOMER_NAME = "customer_name";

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
    protected UUID ordersAssetId;
    protected UUID contactsViewAssetId;
    protected final Map<String, UUID> customerColumns = new LinkedHashMap<>();
    protected final Map<String, UUID> orderColumns = new LinkedHashMap<>();
    protected final Map<String, UUID> viewColumns = new LinkedHashMap<>();
    protected UUID customersDatasetId;
    protected UUID ordersDatasetId;
    protected final Map<String, UUID> customerFields = new LinkedHashMap<>();
    protected final Map<String, UUID> orderFields = new LinkedHashMap<>();

    protected final List<UUID> datasetIds = new ArrayList<>();
    protected final List<Long> roleIds = new ArrayList<>();
    protected final List<Long> userIds = new ArrayList<>();
    protected final List<String> usernames = new ArrayList<>();
    protected final List<Long> policyIds = new ArrayList<>();
    protected final List<Long> extraSourceIds = new ArrayList<>();
    protected final List<UUID> extraAssets = new ArrayList<>();

    @BeforeEach
    void setUpAnalyticsFixture() {
        AnalyticsSampleSchema.create(jdbcTemplate);
        adminToken = adminToken(restTemplate);

        sourceId = insertDataSource(
                jdbcTemplate, passwordCipher, testJdbcUrl, testDbUsername, testDbPassword);
        customersAssetId = insertPhysicalAsset(
                jdbcTemplate, sourceId, "PHYSICAL_TABLE", "ana-customers", "analytics_sample", "customers");
        ordersAssetId = insertPhysicalAsset(
                jdbcTemplate, sourceId, "PHYSICAL_TABLE", "ana-orders", "analytics_sample", "orders");
        contactsViewAssetId = insertPhysicalAsset(
                jdbcTemplate, sourceId, "PHYSICAL_VIEW", "ana-contacts", "analytics_sample",
                "customer_contacts");

        customerColumns.put("id", insertColumn(
                jdbcTemplate, customersAssetId, "id", "id", "BIGINT", 1, true));
        customerColumns.put("name", insertColumn(
                jdbcTemplate, customersAssetId, "name", "name", "VARCHAR(64)", 2, true));
        customerColumns.put("phone", insertColumn(
                jdbcTemplate, customersAssetId, "phone", "phone", "VARCHAR(32)", 3, true));
        customerColumns.put("email", insertColumn(
                jdbcTemplate, customersAssetId, "email", "email", "VARCHAR(128)", 4, true));
        customerColumns.put("balance", insertColumn(
                jdbcTemplate, customersAssetId, "balance", "balance", "NUMERIC(12,2)", 5, true));
        customerColumns.put("status", insertColumn(
                jdbcTemplate, customersAssetId, "status", "status", "VARCHAR(16)", 6, true));
        customerColumns.put("note", insertColumn(
                jdbcTemplate, customersAssetId, "note", "note", "TEXT", 7, true));

        orderColumns.put("id", insertColumn(
                jdbcTemplate, ordersAssetId, "id", "id", "BIGINT", 1, true));
        orderColumns.put("customer_id", insertColumn(
                jdbcTemplate, ordersAssetId, "customer_id", "customer_id", "BIGINT", 2, true));
        orderColumns.put("amount", insertColumn(
                jdbcTemplate, ordersAssetId, "amount", "amount", "NUMERIC(12,2)", 3, true));
        orderColumns.put("order_date", insertColumn(
                jdbcTemplate, ordersAssetId, "order_date", "order_date", "DATE", 4, true));
        orderColumns.put("comment", insertColumn(
                jdbcTemplate, ordersAssetId, "comment", "comment", "VARCHAR(128)", 5, true));

        viewColumns.put("id", insertColumn(
                jdbcTemplate, contactsViewAssetId, "id", "id", "BIGINT", 1, true));
        viewColumns.put("name", insertColumn(
                jdbcTemplate, contactsViewAssetId, "name", "name", "VARCHAR(64)", 2, true));
        viewColumns.put("email", insertColumn(
                jdbcTemplate, contactsViewAssetId, "email", "email", "VARCHAR(128)", 3, true));

        customersDatasetId = createDataset(
                "customers_ds", "Customers", customersAssetId,
                List.of(
                        field("id", customerColumns.get("id")),
                        field("customer_name", customerColumns.get("name")),
                        field("phone", customerColumns.get("phone")),
                        field("email", customerColumns.get("email")),
                        field("balance", customerColumns.get("balance")),
                        field("status", customerColumns.get("status")),
                        field("note", customerColumns.get("note"))),
                customerFields);
        ordersDatasetId = createDataset(
                "orders_ds", "Orders", ordersAssetId,
                List.of(
                        field("id", orderColumns.get("id")),
                        field("customer_id", orderColumns.get("customer_id")),
                        field("amount", orderColumns.get("amount")),
                        field("order_date", orderColumns.get("order_date")),
                        field("comment", orderColumns.get("comment"))),
                orderFields);
    }

    @AfterEach
    void tearDownAnalyticsFixture() {
        for (UUID datasetId : datasetIds) {
            AnalyticsTestSupport.cleanupDataset(jdbcTemplate, datasetId);
        }
        datasetIds.clear();
        if (contactsViewAssetId != null) {
            cleanupAsset(contactsViewAssetId);
        }
        if (sourceId > 0) {
            AnalyticsTestSupport.cleanupSource(jdbcTemplate, sourceId);
            sourceId = 0;
        }
        for (Long extraSourceId : extraSourceIds) {
            AnalyticsTestSupport.cleanupSource(jdbcTemplate, extraSourceId);
        }
        extraSourceIds.clear();
        for (UUID assetId : extraAssets) {
            cleanupAsset(assetId);
        }
        extraAssets.clear();
        for (Long policyId : policyIds) {
            AnalyticsTestSupport.deletePolicy(jdbcTemplate, policyId);
        }
        policyIds.clear();
        AnalyticsTestSupport.cleanupUserAndRole(jdbcTemplate, userIds, usernames, roleIds);
        userIds.clear();
        usernames.clear();
        roleIds.clear();
        AnalyticsSampleSchema.drop(jdbcTemplate);
    }

    /**
     * Extra physical assets inserted by tests are tracked here so cleanup
     * removes their columns and rows after the source cleanup.
     */
    protected void cleanupAsset(UUID assetId) {
        jdbcTemplate.update("delete from gov_column where asset_id = ?", assetId);
        jdbcTemplate.update("delete from gov_asset where id = ?", assetId);
    }

    protected UUID createDataset(
            String codePrefix,
            String name,
            UUID assetId,
            List<Map<String, Object>> fields,
            Map<String, UUID> fieldIdsByName) {
        String code = unique(codePrefix);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/analytics/datasets",
                AnalyticsTestSupport.mapOf(
                        "code", code,
                        "name", name,
                        "description", "Phase 6 analytics test dataset",
                        "assetId", assetId,
                        "enabled", true,
                        "fields", fields),
                adminToken);
        assertThat(created.getStatusCode()).as("create dataset %s: %s", code, created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID datasetId = uuidOf(created, "id");
        datasetIds.add(datasetId);
        for (Object entry : listOf(created.getBody(), "fields")) {
            Map<String, Object> field = asMap(entry);
            fieldIdsByName.put(
                    (String) field.get("name"),
                    UUID.fromString((String) field.get("id")));
        }
        return datasetId;
    }

    protected static Map<String, Object> field(String name, UUID sourceColumnId) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("name", name);
        field.put("sourceColumnId", sourceColumnId);
        return field;
    }

    protected RestrictedUser createRestrictedUser(String... permissionCodes) {
        String username = unique("ana-user");
        long roleId = createRole(restTemplate, adminToken, permissionCodes);
        long userId = createUser(
                restTemplate, adminToken, username, AnalyticsTestSupport.USER_PASSWORD, roleId);
        roleIds.add(roleId);
        userIds.add(userId);
        usernames.add(username);
        String token = loginAndGetToken(restTemplate, username, AnalyticsTestSupport.USER_PASSWORD);
        return new RestrictedUser(userId, username, roleId, token);
    }

    protected long trackPolicy(long policyId) {
        policyIds.add(policyId);
        return policyId;
    }

    protected Map<String, Object> saveUserPolicy(
            RestrictedUser user, String resourceType, UUID resourceId, String action, String effect, String maskType) {
        long policyId = AnalyticsTestSupport.insertPolicy(
                jdbcTemplate,
                "USER",
                String.valueOf(user.userId()),
                resourceType,
                resourceId.toString(),
                action,
                effect,
                maskType);
        trackPolicy(policyId);
        return AnalyticsTestSupport.mapOf("id", policyId);
    }

    /**
     * Restricted user created through the real system APIs with a role that
     * holds only the given analytics API permission codes.
     */
    protected record RestrictedUser(long userId, String username, long roleId, String token) {
    }
}
