package io.github.datagenplorix.commonbase.governance.classification;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupClassification;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupUsersAndRoles;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.createRole;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.createUser;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.delete;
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
 * Classification catalog and assignment coverage: CRUD/validation, seed
 * levels, asset/column assignment replacement, catalog integration,
 * delete protection, audit and permissions.
 */
@GovernanceIntegrationTest
class ClassificationApiIntegrationTest extends GovernanceApiTestBase {

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private final List<Long> createdSourceIds = new ArrayList<>();
    private final List<Long> createdClassificationIds = new ArrayList<>();
    private final List<Long> createdRoleIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<String> createdUsernames = new ArrayList<>();
    private String adminToken;
    private long sourceId;
    private String ordersId;
    private String firstColumnId;

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        SampleMetadataSchema.create(jdbcTemplate);
        sourceId = createSyncedSource();
        Map<String, Map<String, Object>> assets = assetsByPhysicalName();
        ordersId = (String) assets.get("orders").get("id");
        Map<String, Object> detail = get(
                restTemplate, "/api/v1/governance/assets/" + ordersId, adminToken).getBody();
        firstColumnId = (String) ((Map<?, ?>) castList(detail.get("columns")).get(0)).get("id");
    }

    @AfterEach
    void tearDown() {
        for (Long id : createdSourceIds) {
            cleanupSource(jdbcTemplate, id);
        }
        for (Long id : createdClassificationIds) {
            cleanupClassification(jdbcTemplate, id);
        }
        createdSourceIds.clear();
        createdClassificationIds.clear();
        SampleMetadataSchema.drop(jdbcTemplate);
        cleanupUsersAndRoles(jdbcTemplate, createdUserIds, createdUsernames, createdRoleIds);
        createdSourceIds.clear();
        createdClassificationIds.clear();
        createdRoleIds.clear();
        createdUserIds.clear();
        createdUsernames.clear();
    }

    @Test
    void classificationCrudAndValidation() {
        ResponseEntity<Map<String, Object>> levels =
                get(restTemplate, "/api/v1/governance/classifications?kind=LEVEL", adminToken);
        assertThat(levels.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> levelItems = items(levels);
        assertThat(levelItems).extracting(item -> item.get("code"))
                .contains("L1", "L2", "L3", "L4");
        for (Map<String, Object> level : levelItems) {
            assertThat(level).containsEntry("kind", "LEVEL").containsEntry("enabled", true);
            if ("L1".equals(level.get("code"))) {
                assertThat(level).containsEntry("rank", 1).containsEntry("name", "公开");
            }
            if ("L4".equals(level.get("code"))) {
                assertThat(level).containsEntry("rank", 4).containsEntry("name", "机密");
            }
        }

        String code = unique("cat");
        Map<String, Object> createPayload = new LinkedHashMap<>();
        createPayload.put("code", code);
        createPayload.put("name", "客户数据");
        createPayload.put("kind", "CATEGORY");
        createPayload.put("rank", 10);
        createPayload.put("description", "客户相关业务分类");
        createPayload.put("enabled", true);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/classifications", createPayload, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = idOf(created);
        createdClassificationIds.add(id);
        assertThat(created.getBody()).containsEntry("code", code)
                .containsEntry("name", "客户数据")
                .containsEntry("kind", "CATEGORY")
                .containsEntry("rank", 10)
                .containsEntry("description", "客户相关业务分类")
                .containsEntry("enabled", true);

        assertThat(post(restTemplate, "/api/v1/governance/classifications", createPayload, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        Map<String, Object> badKind = new LinkedHashMap<>(createPayload);
        badKind.put("code", unique("cat"));
        badKind.put("kind", "FOO");
        assertThat(post(restTemplate, "/api/v1/governance/classifications", badKind, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> badCode = new LinkedHashMap<>(createPayload);
        badCode.put("code", "bad code");
        assertThat(post(restTemplate, "/api/v1/governance/classifications", badCode, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> blankName = new LinkedHashMap<>(createPayload);
        blankName.put("code", unique("cat"));
        blankName.put("name", " ");
        assertThat(post(restTemplate, "/api/v1/governance/classifications", blankName, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/governance/classifications?kind=FOO", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<Map<String, Object>> categoryList = get(
                restTemplate,
                "/api/v1/governance/classifications?kind=CATEGORY&enabled=true",
                adminToken);
        assertThat(items(categoryList)).anySatisfy(item -> assertThat(item).containsEntry("id", (int) id));

        Map<String, Object> updatePayload = new LinkedHashMap<>();
        updatePayload.put("code", code);
        updatePayload.put("name", "客户信息分类");
        updatePayload.put("kind", "CATEGORY");
        updatePayload.put("rank", 20);
        updatePayload.put("description", "更新后的说明");
        updatePayload.put("enabled", false);
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate, "/api/v1/governance/classifications/" + id, updatePayload, adminToken);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("name", "客户信息分类")
                .containsEntry("rank", 20)
                .containsEntry("enabled", false);
        assertThat(items(get(restTemplate,
                "/api/v1/governance/classifications?kind=CATEGORY&enabled=true", adminToken)))
                .noneSatisfy(item -> assertThat(item).containsEntry("id", (int) id));
        assertThat(items(get(restTemplate,
                "/api/v1/governance/classifications?kind=CATEGORY&enabled=false", adminToken)))
                .anySatisfy(item -> assertThat(item).containsEntry("id", (int) id));

        assertThat(delete(restTemplate, "/api/v1/governance/classifications/" + id, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(get(restTemplate, "/api/v1/governance/classifications?kind=CATEGORY", adminToken)
                .getBody().get("items").toString()).doesNotContain("\"id\":" + id + ",");
        Long createAudits = jdbcTemplate.queryForObject(
                "select count(*) from audit_log where resource_type = 'classification' and resource_id = ? "
                        + "and action in ('GOV_CLASSIFICATION_CREATE', 'GOV_CLASSIFICATION_UPDATE', "
                        + "'GOV_CLASSIFICATION_DELETE')",
                Long.class,
                String.valueOf(id));
        assertThat(createAudits).isEqualTo(3L);
    }

    @Test
    void assignmentsReplaceAndDeleteIsProtected() {
        long categoryId = createCategory();
        Map<String, Long> levelIds = levelIds();
        long l3Id = levelIds.get("L3");
        long l4Id = levelIds.get("L4");

        ResponseEntity<Map<String, Object>> assigned = put(
                restTemplate,
                "/api/v1/governance/classification-assignments",
                assignment("ASSET", ordersId, List.of(categoryId, l3Id)),
                adminToken);
        assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(codes(assigned)).containsExactlyInAnyOrder("L3", categoryCode(categoryId));

        ResponseEntity<Map<String, Object>> fetched = get(
                restTemplate,
                "/api/v1/governance/classification-assignments?targetType=ASSET&targetId=" + ordersId,
                adminToken);
        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(codes(fetched)).containsExactlyInAnyOrder("L3", categoryCode(categoryId));

        Map<String, Object> detail = get(
                restTemplate, "/api/v1/governance/assets/" + ordersId, adminToken).getBody();
        assertThat(castList(detail.get("classifications"))).hasSize(2);

        ResponseEntity<Map<String, Object>> filtered = get(
                restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId
                        + "&classificationId=" + categoryId + "&size=50",
                adminToken);
        assertThat(items(filtered)).anySatisfy(item -> assertThat(item).containsEntry("id", ordersId));

        ResponseEntity<Map<String, Object>> columnAssigned = put(
                restTemplate,
                "/api/v1/governance/classification-assignments",
                assignment("COLUMN", firstColumnId, List.of(l4Id)),
                adminToken);
        assertThat(columnAssigned.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(codes(columnAssigned)).containsExactly("L4");
        Map<String, Object> detailAfterColumn = get(
                restTemplate, "/api/v1/governance/assets/" + ordersId, adminToken).getBody();
        Map<String, Map<String, Object>> columnsByName = new LinkedHashMap<>();
        for (Object raw : castList(detailAfterColumn.get("columns"))) {
            Map<String, Object> column = (Map<String, Object>) raw;
            columnsByName.put((String) column.get("name"), column);
        }
        assertThat(castList(columnsByName.get("id").get("classifications"))).hasSize(1);
        assertThat(castList(columnsByName.get("order_no").get("classifications"))).isEmpty();

        ResponseEntity<Map<String, Object>> replaced = put(
                restTemplate,
                "/api/v1/governance/classification-assignments",
                assignment("ASSET", ordersId, List.of(categoryId)),
                adminToken);
        assertThat(replaced.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(codes(replaced)).containsExactly(categoryCode(categoryId));
        Map<String, Object> detailAfterReplace = get(
                restTemplate, "/api/v1/governance/assets/" + ordersId, adminToken).getBody();
        assertThat(castList(detailAfterReplace.get("classifications"))).hasSize(1);

        ResponseEntity<Map<String, Object>> cleared = put(
                restTemplate,
                "/api/v1/governance/classification-assignments",
                assignment("ASSET", ordersId, List.of()),
                adminToken);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(codes(cleared)).isEmpty();
        assertThat(get(restTemplate,
                "/api/v1/governance/classification-assignments?targetType=ASSET&targetId=" + ordersId,
                adminToken).getBody().get("items")).isEqualTo(List.of());
        assertThat(items(get(restTemplate,
                "/api/v1/governance/assets?sourceId=" + sourceId + "&classificationId=" + categoryId,
                adminToken))).isEmpty();

        assertThat(put(restTemplate,
                "/api/v1/governance/classification-assignments",
                assignment("COLUMN", firstColumnId, List.of(categoryId)),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<String> blockedDelete =
                delete(restTemplate, "/api/v1/governance/classifications/" + categoryId, adminToken);
        assertThat(blockedDelete.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        assertThat(put(restTemplate,
                "/api/v1/governance/classification-assignments",
                assignment("COLUMN", firstColumnId, List.of()),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(delete(restTemplate, "/api/v1/governance/classifications/" + categoryId, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(put(restTemplate,
                "/api/v1/governance/classification-assignments",
                assignment("ASSET", ordersId, List.of(999999999L)),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(put(restTemplate,
                "/api/v1/governance/classification-assignments",
                assignment("TABLE", ordersId, List.of(l3Id)),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> badTarget = assignment("ASSET", "not-a-uuid", List.of(l3Id));
        assertThat(put(restTemplate, "/api/v1/governance/classification-assignments", badTarget, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(put(restTemplate,
                "/api/v1/governance/classification-assignments",
                assignment("ASSET", "00000000-0000-0000-0000-000000000000", List.of(l3Id)),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(put(restTemplate,
                "/api/v1/governance/classification-assignments",
                assignment("COLUMN", "00000000-0000-0000-0000-000000000000", List.of(l3Id)),
                adminToken).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get(restTemplate,
                "/api/v1/governance/classification-assignments?targetType=ASSET&targetId=" + ordersId,
                adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate,
                "/api/v1/governance/classification-assignments?targetType=TABLE&targetId=" + ordersId,
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate,
                "/api/v1/governance/classification-assignments?targetType=ASSET",
                adminToken).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Long assignAudits = jdbcTemplate.queryForObject(
                "select count(*) from audit_log where resource_type = 'classification' and actor = ? "
                        + "and action = 'GOV_CLASSIFICATION_ASSIGN'",
                Long.class,
                GovernanceTestSupport.ADMIN_USERNAME);
        assertThat(assignAudits).isGreaterThanOrEqualTo(4L);
    }

    @Test
    void permissionsAreEnforcedForClassificationReadAndManage() {
        assertThat(get(restTemplate, "/api/v1/governance/classifications", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(put(restTemplate, "/api/v1/governance/classification-assignments",
                assignment("ASSET", ordersId, List.of()), null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        long readResourceId = resourceId(restTemplate, adminToken, "governance:classification:read");
        long readRoleId = createRole(
                restTemplate, adminToken, "GOV_CLASS_READ", List.of(readResourceId));
        createdRoleIds.add(readRoleId);
        String readerName = unique("gov-class-reader");
        String readerPassword = "reader-pass-123";
        createdUserIds.add(createUser(
                restTemplate, adminToken, readerName, readerPassword, List.of(readRoleId)));
        createdUsernames.add(readerName);
        String readerToken = loginAndGetToken(restTemplate, readerName, readerPassword);

        assertThat(get(restTemplate, "/api/v1/governance/classifications", readerToken).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get(restTemplate,
                "/api/v1/governance/classification-assignments?targetType=ASSET&targetId=" + ordersId,
                readerToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(post(restTemplate, "/api/v1/governance/classifications",
                Map.of("code", unique("cat"), "name", "无权限", "kind", "CATEGORY"), readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(put(restTemplate, "/api/v1/governance/classifications/1",
                Map.of("code", "L1", "name", "无权限", "kind", "LEVEL"), readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(delete(restTemplate, "/api/v1/governance/classifications/1", readerToken)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(put(restTemplate, "/api/v1/governance/classification-assignments",
                assignment("ASSET", ordersId, List.of()), readerToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        long noPermRoleId = createRole(restTemplate, adminToken, "GOV_CLASS_NONE", List.of());
        createdRoleIds.add(noPermRoleId);
        String noPermName = unique("gov-class-noperm");
        String noPermPassword = "noperm-pass-123";
        createdUserIds.add(createUser(
                restTemplate, adminToken, noPermName, noPermPassword, List.of(noPermRoleId)));
        createdUsernames.add(noPermName);
        String noPermToken = loginAndGetToken(restTemplate, noPermName, noPermPassword);
        assertThat(get(restTemplate, "/api/v1/governance/classifications", noPermToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(put(restTemplate, "/api/v1/governance/classification-assignments",
                assignment("ASSET", ordersId, List.of()), noPermToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    private long createCategory() {
        String code = unique("cat");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        payload.put("name", "测试业务分类");
        payload.put("kind", "CATEGORY");
        payload.put("rank", 10);
        payload.put("description", "测试分类");
        payload.put("enabled", true);
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate, "/api/v1/governance/classifications", payload, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = idOf(created);
        createdClassificationIds.add(id);
        return id;
    }

    private String categoryCode(long id) {
        return jdbcTemplate.queryForObject(
                "select code from gov_classification where id = ?", String.class, id);
    }

    private Map<String, Long> levelIds() {
        ResponseEntity<Map<String, Object>> response =
                get(restTemplate, "/api/v1/governance/classifications?kind=LEVEL", adminToken);
        Map<String, Long> ids = new LinkedHashMap<>();
        for (Map<String, Object> item : items(response)) {
            String code = (String) item.get("code");
            if (code != null && code.startsWith("L")) {
                ids.putIfAbsent(code, ((Number) item.get("id")).longValue());
            }
        }
        assertThat(ids).containsKeys("L1", "L2", "L3", "L4");
        return ids;
    }

    private static Map<String, Object> assignment(String targetType, String targetId, List<Long> ids) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetType", targetType);
        payload.put("targetId", targetId);
        payload.put("classificationIds", ids);
        return payload;
    }

    private long createSyncedSource() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", unique("gov-src"));
        payload.put("name", "演示数据源");
        payload.put("sourceType", "POSTGRESQL");
        payload.put("jdbcUrl", testJdbcUrl);
        payload.put("username", testDbUsername);
        payload.put("password", testDbPassword);
        payload.put("description", "Phase 4A classification test");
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

    private static List<String> codes(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return items(response).stream().map(item -> (String) item.get("code")).toList();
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
