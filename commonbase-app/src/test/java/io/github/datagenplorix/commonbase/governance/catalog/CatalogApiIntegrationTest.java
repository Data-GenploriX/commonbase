package io.github.datagenplorix.commonbase.governance.catalog;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupUsersAndRoles;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.createRole;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.createUser;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.put;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.resourceId;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.governance.metadata.SampleMetadataSchema;
import io.github.datagenplorix.commonbase.governance.source.GovernanceApiTestBase;
import io.github.datagenplorix.commonbase.governance.source.GovernanceIntegrationTest;
import io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport;

/**
 * Asset catalog coverage: list filters/pagination, detail with columns and
 * indexes, business metadata update, audit and permissions.
 */
@GovernanceIntegrationTest
class CatalogApiIntegrationTest extends GovernanceApiTestBase {

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private final List<Long> createdSourceIds = new ArrayList<>();
    private final List<Long> createdRoleIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<String> createdUsernames = new ArrayList<>();
    private String adminToken;
    private long sourceId;
    private String ordersId;
    private String viewId;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        SampleMetadataSchema.create(jdbcTemplate);
        sourceId = createSyncedSource();
        Map<String, Map<String, Object>> assets = assetsByPhysicalName();
        ordersId = (String) assets.get("orders").get("id");
        viewId = (String) assets.get("v_order_summary").get("id");
    }

    @AfterEach
    void tearDown() {
        for (Long id : createdSourceIds) {
            cleanupSource(jdbcTemplate, id);
        }
        createdSourceIds.clear();
        SampleMetadataSchema.drop(jdbcTemplate);
        cleanupUsersAndRoles(jdbcTemplate, createdUserIds, createdUsernames, createdRoleIds);
        createdSourceIds.clear();
        createdRoleIds.clear();
        createdUserIds.clear();
        createdUsernames.clear();
    }

    @Test
    void listFiltersPaginationDetailAndUpdate() {
        ResponseEntity<Map<String, Object>> byKeyword = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&keyword=orders&size=50",
                adminToken);
        assertThat(byKeyword.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(byKeyword.getBody()).containsEntry("page", 1).containsEntry("size", 50);
        List<Map<String, Object>> keywordItems = items(byKeyword);
        assertThat(keywordItems).hasSize(1);
        assertThat(keywordItems.get(0)).containsEntry("id", ordersId)
                .containsEntry("assetType", "PHYSICAL_TABLE")
                .containsEntry("columnCount", 5);

        ResponseEntity<Map<String, Object>> byComment = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&keyword=" + "订单" + "&size=50",
                adminToken);
        assertThat(items(byComment)).hasSize(2);

        ResponseEntity<Map<String, Object>> viewsOnly = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&assetType=PHYSICAL_VIEW",
                adminToken);
        assertThat(items(viewsOnly)).hasSize(2);
        assertThat(items(viewsOnly)).anySatisfy(item -> assertThat(item)
                .containsEntry("id", viewId)
                .containsEntry("physicalName", "v_order_summary"));
        assertThat(items(viewsOnly)).anySatisfy(item -> assertThat(item)
                .containsEntry("physicalName", "mv_order_stats")
                .containsEntry("assetType", "PHYSICAL_VIEW"));

        ResponseEntity<Map<String, Object>> activeTables = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId
                        + "&assetType=PHYSICAL_TABLE&active=true&enabled=true&size=50",
                adminToken);
        assertThat(items(activeTables)).hasSize(3);

        ResponseEntity<Map<String, Object>> paged = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&page=1&size=2",
                adminToken);
        assertThat(paged.getBody()).containsEntry("page", 1).containsEntry("size", 2);
        assertThat(((Number) paged.getBody().get("total")).longValue()).isEqualTo(5L);
        assertThat(items(paged)).hasSize(2);

        assertThat(get(restTemplate, "/api/v1/governance/assets?assetType=UNKNOWN", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/governance/assets?page=0", adminToken).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<Map<String, Object>> detail =
                get(restTemplate, "/api/v1/governance/assets/" + ordersId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = detail.getBody();
        assertThat(body).containsEntry("id", ordersId)
                .containsEntry("assetType", "PHYSICAL_TABLE")
                .containsEntry("sourceId", (int) sourceId)
                .containsEntry("columnCount", 5);
        assertThat(castList(body.get("columns"))).hasSize(5);
        assertThat(castList(body.get("indexes"))).hasSize(3);

        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/governance/assets/" + ordersId,
                Map.of("name", "核心订单表", "description", "订单业务描述", "enabled", false),
                adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("name", "核心订单表")
                .containsEntry("description", "订单业务描述")
                .containsEntry("enabled", false)
                .containsEntry("assetType", "PHYSICAL_TABLE")
                .containsEntry("schemaName", SampleMetadataSchema.SCHEMA)
                .containsEntry("physicalName", "orders");
        assertThat(updated.getBody().get("code")).asString().endsWith(".".concat(SampleMetadataSchema.SCHEMA).concat(".orders"));
        Map<String, Object> afterUpdate = get(
                restTemplate, "/api/v1/governance/assets/" + ordersId, adminToken).getBody();
        assertThat(afterUpdate).containsEntry("name", "核心订单表")
                .containsEntry("description", "订单业务描述")
                .containsEntry("enabled", false);
        ResponseEntity<Map<String, Object>> disabledList = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&enabled=false&size=50",
                adminToken);
        assertThat(items(disabledList)).extracting(item -> item.get("id")).containsExactly(ordersId);

        Long auditCount = jdbcTemplate.queryForObject(
                "select count(*) from audit_log where resource_type = 'asset' and resource_id = ? "
                        + "and action = 'GOV_ASSET_UPDATE' and actor = ?",
                Long.class,
                ordersId,
                GovernanceTestSupport.ADMIN_USERNAME);
        assertThat(auditCount).isEqualTo(1L);
        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "select detail from audit_log where resource_type = 'asset' and resource_id = ? "
                        + "and action = 'GOV_ASSET_UPDATE'",
                ordersId);
        assertThat(audit.get("detail").toString()).contains("name=核心订单表").contains("enabled=false");

        assertThat(put(restTemplate, "/api/v1/governance/assets/" + ordersId,
                Map.of("name", "  ", "enabled", true), adminToken).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(put(restTemplate, "/api/v1/governance/assets/" + "not-a-uuid",
                Map.of("name", "x"), adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate,
                "/api/v1/governance/assets/00000000-0000-0000-0000-000000000000", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(put(restTemplate,
                "/api/v1/governance/assets/00000000-0000-0000-0000-000000000000",
                Map.of("name", "x"), adminToken).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void permissionsAreEnforcedForReadAndUpdate() {
        assertThat(get(restTemplate, "/api/v1/governance/assets", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(put(restTemplate, "/api/v1/governance/assets/" + ordersId,
                Map.of("name", "匿名"), null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        long readResourceId = resourceId(restTemplate, adminToken, "governance:asset:read");
        long readRoleId = createRole(restTemplate, adminToken, "GOV_ASSET_READ", List.of(readResourceId));
        createdRoleIds.add(readRoleId);
        String readerName = unique("gov-asset-reader");
        String readerPassword = "reader-pass-123";
        createdUserIds.add(createUser(
                restTemplate, adminToken, readerName, readerPassword, List.of(readRoleId)));
        createdUsernames.add(readerName);
        String readerToken = loginAndGetToken(restTemplate, readerName, readerPassword);

        assertThat(get(restTemplate, "/api/v1/governance/assets", readerToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate, "/api/v1/governance/assets/" + ordersId, readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(put(restTemplate, "/api/v1/governance/assets/" + ordersId,
                Map.of("name", "越权修改"), readerToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        long noPermRoleId = createRole(restTemplate, adminToken, "GOV_ASSET_NONE", List.of());
        createdRoleIds.add(noPermRoleId);
        String noPermName = unique("gov-asset-noperm");
        String noPermPassword = "noperm-pass-123";
        createdUserIds.add(createUser(
                restTemplate, adminToken, noPermName, noPermPassword, List.of(noPermRoleId)));
        createdUsernames.add(noPermName);
        String noPermToken = loginAndGetToken(restTemplate, noPermName, noPermPassword);
        assertThat(get(restTemplate, "/api/v1/governance/assets", noPermToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get(restTemplate, "/api/v1/governance/assets/" + ordersId, noPermToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private long createSyncedSource() {
        String code = unique("gov-src");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        payload.put("name", "演示数据源");
        payload.put("sourceType", "POSTGRESQL");
        payload.put("jdbcUrl", testJdbcUrl);
        payload.put("username", testDbUsername);
        payload.put("password", testDbPassword);
        payload.put("description", "Phase 4A catalog test");
        payload.put("enabled", true);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/data-sources", payload, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = idOf(created);
        createdSourceIds.add(id);
        ResponseEntity<Map<String, Object>> synced = post(
                restTemplate,
                "/api/v1/governance/data-sources/" + id + "/sync",
                Map.of("schemas", List.of(SampleMetadataSchema.SCHEMA)),
                adminToken);
        assertThat(synced.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(synced.getBody()).containsEntry("status", "SUCCEEDED");
        return id;
    }

    private Map<String, Map<String, Object>> assetsByPhysicalName() {
        ResponseEntity<Map<String, Object>> response = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&size=50",
                adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Map<String, Object> item : items(response)) {
            result.put((String) item.get("physicalName"), item);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return (List<Map<String, Object>>) response.getBody().get("items");
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> castList(Object value) {
        return (List<T>) value;
    }
}
