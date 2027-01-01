package io.github.datagenplorix.commonbase.system.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * HTTP-level coverage for the data policy API.
 *
 * <p>Every test creates its own user, role, data source, asset, column and
 * dataset fixtures with a unique suffix and removes only the exact rows it
 * created, so it can run repeatedly on a shared test database without touching
 * data owned by other tests or the bootstrap administrator.</p>
 */
@PolicyIntegrationTest
class DataPolicyApiIntegrationTest {

    private static final String BASE = "/api/v1/system/data-policies";
    private static final JsonMapper JSON = JsonMapper.builderWithJackson2Defaults().build();
    private static final UUID MISSING_RESOURCE = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);
    private final String actor = "policy-admin-" + suffix;
    private final String reader = "policy-reader-" + suffix;
    private final String outsider = "policy-outsider-" + suffix;
    private final List<Long> createdPolicyIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdRoleIds = new ArrayList<>();
    private final List<UUID> createdDatasetIds = new ArrayList<>();
    private final List<UUID> createdAssetIds = new ArrayList<>();
    private final List<UUID> createdColumnIds = new ArrayList<>();
    private final List<Long> createdSourceIds = new ArrayList<>();

    private long userId;
    private long roleId;
    private UUID columnId;
    private UUID assetId;
    private UUID datasetId;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void seedReferenceFixtures() {
        userId = insertUser();
        roleId = insertRole();
        long sourceId = insertSource();
        assetId = insertAsset(sourceId);
        columnId = insertColumn(assetId);
        datasetId = insertDataset(assetId, sourceId);
    }

    @AfterEach
    void cleanUpOnlyDataCreatedByThisTest() {
        for (Long id : createdPolicyIds) {
            jdbcTemplate.update("DELETE FROM data_permission_policy WHERE id = ?", id);
        }
        jdbcTemplate.update("DELETE FROM audit_log WHERE actor IN (?, ?, ?)", actor, reader, outsider);
        for (UUID id : createdDatasetIds) {
            jdbcTemplate.update("DELETE FROM ana_dataset WHERE id = ?", id);
        }
        for (UUID id : createdColumnIds) {
            jdbcTemplate.update("DELETE FROM gov_column WHERE id = ?", id);
        }
        for (UUID id : createdAssetIds) {
            jdbcTemplate.update("DELETE FROM gov_asset WHERE id = ?", id);
        }
        for (Long id : createdSourceIds) {
            jdbcTemplate.update("DELETE FROM gov_data_source WHERE id = ?", id);
        }
        for (Long id : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", id);
        }
        for (Long id : createdRoleIds) {
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE role_id = ?", id);
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", id);
        }
    }

    @Test
    void createsListsUpdatesAndDeletesPolicy() throws Exception {
        String rawColumnId = "{" + columnId.toString().toUpperCase(Locale.ROOT) + "}";

        MvcResult created = mockMvc.perform(post(BASE)
                        .with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(policyJson(
                                "role", " 00" + roleId + " ", " column ", rawColumnId,
                                "query", "mask", "partial", true)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(notNullValue()))
                .andExpect(jsonPath("$.subjectType").value("ROLE"))
                .andExpect(jsonPath("$.subjectId").value(String.valueOf(roleId)))
                .andExpect(jsonPath("$.resourceType").value("COLUMN"))
                .andExpect(jsonPath("$.resourceId").value(columnId.toString()))
                .andExpect(jsonPath("$.action").value("QUERY"))
                .andExpect(jsonPath("$.effect").value("MASK"))
                .andExpect(jsonPath("$.maskType").value("PARTIAL"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.createdBy").value(actor))
                .andExpect(jsonPath("$.updatedBy").value(actor))
                .andExpect(jsonPath("$.createdAt").value(notNullValue()))
                .andExpect(jsonPath("$.updatedAt").value(notNullValue()))
                .andReturn();
        long id = readId(created);
        createdPolicyIds.add(id);

        mockMvc.perform(get(BASE)
                        .with(admin())
                        .param("subjectType", "ROLE")
                        .param("subjectId", String.valueOf(roleId))
                        .param("page", "1")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value((int) id));

        mockMvc.perform(put(BASE + "/" + id)
                        .with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(policyJson(
                                "ROLE", String.valueOf(roleId), "TABLE", assetId.toString(),
                                "EXPORT", "DENY", null, false)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value((int) id))
                .andExpect(jsonPath("$.resourceType").value("TABLE"))
                .andExpect(jsonPath("$.resourceId").value(assetId.toString()))
                .andExpect(jsonPath("$.action").value("EXPORT"))
                .andExpect(jsonPath("$.effect").value("DENY"))
                .andExpect(jsonPath("$.maskType").value(nullValue()))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.createdBy").value(actor))
                .andExpect(jsonPath("$.updatedBy").value(actor));

        mockMvc.perform(get(BASE).with(admin()).param("resourceId", assetId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        mockMvc.perform(get(BASE)
                        .with(admin())
                        .param("resourceType", "COLUMN")
                        .param("resourceId", columnId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));

        mockMvc.perform(delete(BASE + "/" + id).with(admin()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(BASE).with(admin()).param("resourceId", assetId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mockMvc.perform(delete(BASE + "/" + id).with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not_found"));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE actor = ? AND action = ? AND resource_id = ?",
                Integer.class, actor, "DATA_POLICY_CREATE", String.valueOf(id))).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE actor = ? AND action = ? AND resource_id = ?",
                Integer.class, actor, "DATA_POLICY_UPDATE", String.valueOf(id))).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE actor = ? AND action = ? AND resource_id = ?",
                Integer.class, actor, "DATA_POLICY_DELETE", String.valueOf(id))).isEqualTo(1);
    }

    @Test
    void acceptsDatasetAndTablePoliciesWithExistingResources() throws Exception {
        long datasetPolicyId = createPolicy(policyJson(
                "USER", String.valueOf(userId), "DATASET", datasetId.toString(),
                "QUERY", "DENY", null, true));
        long tablePolicyId = createPolicy(policyJson(
                "ROLE", String.valueOf(roleId), "TABLE", assetId.toString(),
                "EXPORT", "DENY", null, true));

        mockMvc.perform(get(BASE).with(admin()).param("resourceId", datasetId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value((int) datasetPolicyId))
                .andExpect(jsonPath("$.items[0].resourceType").value("DATASET"));
        mockMvc.perform(get(BASE).with(admin()).param("resourceId", assetId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value((int) tablePolicyId))
                .andExpect(jsonPath("$.items[0].resourceType").value("TABLE"));
    }

    @Test
    void acceptsOrganizationNodeSubjectWithoutBoundAccount() throws Exception {
        String orgNodeId = "org-tree-a-" + suffix + ":node-1";

        MvcResult created = mockMvc.perform(post(BASE)
                        .with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(policyJson(
                                "ORG_NODE", orgNodeId, "COLUMN", columnId.toString(),
                                "QUERY", "MASK", "PARTIAL", true)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.subjectType").value("ORG_NODE"))
                .andExpect(jsonPath("$.subjectId").value(orgNodeId))
                .andExpect(jsonPath("$.resourceId").value(columnId.toString()))
                .andReturn();
        createdPolicyIds.add(readId(created));
    }

    @Test
    void paginatesAndFiltersPolicies() throws Exception {
        long secondRoleId = insertRole();
        long thirdRoleId = insertRole();
        for (long role : new long[] {roleId, secondRoleId, thirdRoleId}) {
            createPolicy(policyJson(
                    "ROLE", String.valueOf(role), "COLUMN", columnId.toString(),
                    "QUERY", "MASK", "PARTIAL", true));
        }

        mockMvc.perform(get(BASE)
                        .with(readOnly())
                        .param("resourceId", columnId.toString())
                        .param("page", "1")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.items", hasSize(2)));
        mockMvc.perform(get(BASE)
                        .with(readOnly())
                        .param("resourceId", columnId.toString())
                        .param("page", "2")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.items", hasSize(1)));
        mockMvc.perform(get(BASE)
                        .with(readOnly())
                        .param("resourceId", columnId.toString())
                        .param("subjectId", String.valueOf(secondRoleId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].subjectId").value(String.valueOf(secondRoleId)));
    }

    @Test
    void rejectsNonexistentSubjectAndResourcesForExistingReferences() throws Exception {
        postInvalid(
                policyJson("ROLE", String.valueOf(Long.MAX_VALUE), "COLUMN", columnId.toString(),
                        "QUERY", "MASK", "PARTIAL", true),
                "subject ROLE " + Long.MAX_VALUE + " does not exist");
        postInvalid(
                policyJson("USER", String.valueOf(Long.MAX_VALUE), "COLUMN", columnId.toString(),
                        "QUERY", "MASK", "PARTIAL", true),
                "subject USER " + Long.MAX_VALUE + " does not exist");
        postInvalid(
                policyJson("ROLE", String.valueOf(roleId), "COLUMN", MISSING_RESOURCE.toString(),
                        "QUERY", "MASK", "PARTIAL", true),
                "resource COLUMN " + MISSING_RESOURCE + " does not exist");
        postInvalid(
                policyJson("ROLE", String.valueOf(roleId), "TABLE", MISSING_RESOURCE.toString(),
                        "QUERY", "DENY", null, true),
                "resource TABLE " + MISSING_RESOURCE + " does not exist");
        postInvalid(
                policyJson("USER", String.valueOf(userId), "DATASET", MISSING_RESOURCE.toString(),
                        "QUERY", "DENY", null, true),
                "resource DATASET " + MISSING_RESOURCE + " does not exist");
    }

    @ParameterizedTest
    @MethodSource("invalidPolicyBodies")
    void rejectsInvalidPolicyBodies(String body, String expectedMessage) throws Exception {
        postInvalid(body, expectedMessage);
    }

    static Stream<Arguments> invalidPolicyBodies() {
        return Stream.of(
                Arguments.of(
                        policyJson("ROLE", "2", "COLUMN", "col:orders.phone", "QUERY", "ALLOW", "PARTIAL", true),
                        "effect must be DENY or MASK"),
                Arguments.of(
                        policyJson("ROLE", "2", "TABLE", "table:orders", "QUERY", "MASK", "PARTIAL", true),
                        "only allowed when resourceType is COLUMN"),
                Arguments.of(
                        policyJson("ROLE", "2", "COLUMN", "col:orders.phone", "QUERY", "MASK", null, true),
                        "maskType is required when effect is MASK"),
                Arguments.of(
                        policyJson("ROLE", "2", "COLUMN", "col:orders.phone", "QUERY", "MASK", "HASH", true),
                        "maskType must be NULL or PARTIAL"),
                Arguments.of(
                        policyJson("ROLE", "2", "TABLE", "table:orders", "QUERY", "DENY", "PARTIAL", true),
                        "maskType must be empty when effect is DENY"),
                Arguments.of(
                        policyJson("ROLE", null, "TABLE", "table:orders", "QUERY", "DENY", null, true),
                        "subjectId is required"),
                Arguments.of("{\"effect\":\"DENY\"}", "subjectType is required"),
                Arguments.of(
                        policyJson("GROUP", "1", "COLUMN", MISSING_RESOURCE.toString(),
                                "QUERY", "MASK", "PARTIAL", true),
                        "subjectType must be one of USER, ROLE, ORG_NODE"),
                Arguments.of(
                        policyJson("ROLE", "1", "SCHEMA", MISSING_RESOURCE.toString(),
                                "QUERY", "DENY", null, true),
                        "resourceType must be one of DATASET, TABLE, COLUMN"),
                Arguments.of(
                        policyJson("ROLE", "1", "COLUMN", MISSING_RESOURCE.toString(),
                                "PREVIEW", "MASK", "PARTIAL", true),
                        "action must be one of QUERY, EXPORT"),
                Arguments.of(
                        policyJson("USER", "alice", "COLUMN", MISSING_RESOURCE.toString(),
                                "QUERY", "MASK", "PARTIAL", true),
                        "subjectId must be a positive numeric id for subjectType USER"),
                Arguments.of(
                        policyJson("ORG_NODE", "org-tree:node-1", "COLUMN", "col:orders.phone",
                                "QUERY", "MASK", "PARTIAL", true),
                        "resourceId must be a UUID for resourceType COLUMN"));
    }

    @Test
    void rejectsMalformedJsonAndInvalidPaging() throws Exception {
        mockMvc.perform(post(BASE)
                        .with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));
        mockMvc.perform(get(BASE).with(readOnly()).param("page", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"))
                .andExpect(jsonPath("$.message").value(containsString("page must be at least 1")));
        mockMvc.perform(get(BASE).with(readOnly()).param("size", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("size must be between 1 and 100")));
    }

    @Test
    void readsLegacyRowsButRejectsRewritingThemWithInvalidReferences() throws Exception {
        String legacyResourceId = "legacy:resource:" + suffix;
        Long legacyId = jdbcTemplate.queryForObject(
                "INSERT INTO data_permission_policy (subject_type, subject_id, resource_type, resource_id, "
                        + "action, effect, mask_type, enabled, created_by, updated_by) "
                        + "VALUES ('LEGACY_KIND', 'legacy-subject', 'LEGACY_RESOURCE', ?, 'PREVIEW', 'DENY', NULL, "
                        + "true, 'legacy', 'legacy') RETURNING id",
                Long.class,
                legacyResourceId);
        assertThat(legacyId).isNotNull();
        createdPolicyIds.add(legacyId);

        mockMvc.perform(get(BASE).with(readOnly()).param("resourceId", legacyResourceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value((int) legacyId.longValue()))
                .andExpect(jsonPath("$.items[0].subjectType").value("LEGACY_KIND"))
                .andExpect(jsonPath("$.items[0].subjectId").value("legacy-subject"))
                .andExpect(jsonPath("$.items[0].resourceType").value("LEGACY_RESOURCE"))
                .andExpect(jsonPath("$.items[0].action").value("PREVIEW"))
                .andExpect(jsonPath("$.items[0].effect").value("DENY"));

        mockMvc.perform(put(BASE + "/" + legacyId)
                        .with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(policyJson(
                                "LEGACY_KIND", "legacy-subject", "LEGACY_RESOURCE", legacyResourceId,
                                "PREVIEW", "DENY", null, true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"))
                .andExpect(jsonPath("$.message")
                        .value(containsString("subjectType must be one of USER, ROLE, ORG_NODE")));

        mockMvc.perform(delete(BASE + "/" + legacyId).with(admin()))
                .andExpect(status().isNoContent());
    }

    @Test
    void unknownPolicyReturns404() throws Exception {
        long id = createPolicy(policyJson(
                "ROLE", String.valueOf(roleId), "COLUMN", columnId.toString(),
                "QUERY", "MASK", "PARTIAL", true));
        mockMvc.perform(delete(BASE + "/" + id).with(admin()))
                .andExpect(status().isNoContent());
        mockMvc.perform(put(BASE + "/" + id)
                        .with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(policyJson(
                                "ROLE", String.valueOf(roleId), "COLUMN", columnId.toString(),
                                "QUERY", "MASK", "PARTIAL", true)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not_found"));
        mockMvc.perform(delete(BASE + "/" + id).with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not_found"));
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get(BASE))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void requiresPolicyAuthorities() throws Exception {
        String validBody = policyJson(
                "ROLE", String.valueOf(roleId), "COLUMN", columnId.toString(),
                "QUERY", "MASK", "PARTIAL", true);
        RequestPostProcessor otherAuthority = user(outsider)
                .authorities(new SimpleGrantedAuthority("system:user:read"));
        mockMvc.perform(get(BASE).with(otherAuthority))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(BASE).with(readOnly()))
                .andExpect(status().isOk());
        mockMvc.perform(post(BASE)
                        .with(readOnly())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(BASE + "/1")
                        .with(readOnly())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(BASE + "/1").with(readOnly()))
                .andExpect(status().isForbidden());
    }

    private void postInvalid(String body, String expectedMessage) throws Exception {
        mockMvc.perform(post(BASE)
                        .with(user(actor).authorities(new SimpleGrantedAuthority("system:policy:create")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"))
                .andExpect(jsonPath("$.message").value(containsString(expectedMessage)));
    }

    private long createPolicy(String body) throws Exception {
        MvcResult result = mockMvc.perform(post(BASE)
                        .with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        long id = readId(result);
        createdPolicyIds.add(id);
        return id;
    }

    private RequestPostProcessor admin() {
        return user(actor).authorities(
                new SimpleGrantedAuthority("system:policy:read"),
                new SimpleGrantedAuthority("system:policy:create"),
                new SimpleGrantedAuthority("system:policy:update"),
                new SimpleGrantedAuthority("system:policy:delete"));
    }

    private RequestPostProcessor readOnly() {
        return user(reader).authorities(new SimpleGrantedAuthority("system:policy:read"));
    }

    private static long readId(MvcResult result) throws Exception {
        JsonNode body = JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return body.get("id").asLong();
    }

    private long insertUser() {
        long id = jdbcTemplate.queryForObject(
                "INSERT INTO sys_user (username, password_hash, display_name, enabled) "
                        + "VALUES (?, ?, ?, TRUE) RETURNING id",
                Long.class,
                "policy-it-user-" + suffix,
                "not-used-by-policy-tests",
                "Policy Test User");
        createdUserIds.add(id);
        return id;
    }

    private long insertRole() {
        long id = jdbcTemplate.queryForObject(
                "INSERT INTO sys_role (code, name, enabled) VALUES (?, ?, TRUE) RETURNING id",
                Long.class,
                "POLICY_IT_ROLE_" + suffix.toUpperCase(Locale.ROOT) + "_"
                        + UUID.randomUUID().toString().substring(0, 4).toUpperCase(Locale.ROOT),
                "Policy Test Role");
        createdRoleIds.add(id);
        return id;
    }

    private long insertSource() {
        long id = jdbcTemplate.queryForObject(
                "INSERT INTO gov_data_source (code, name, source_type, jdbc_url, username, password_cipher, "
                        + "description, enabled, created_by, updated_by) "
                        + "VALUES (?, ?, 'POSTGRESQL', ?, ?, ?, ?, true, 'policy-test', 'policy-test') RETURNING id",
                Long.class,
                "policy-it-source-" + suffix,
                "Policy test source " + suffix,
                "jdbc:postgresql://localhost:5432/policy_test_placeholder",
                "policy_test",
                "not-used-by-policy-tests",
                "Data policy reference fixture");
        createdSourceIds.add(id);
        return id;
    }

    private UUID insertAsset(long sourceId) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO gov_asset (id, asset_type, code, name, description, source_id, schema_name, "
                        + "physical_name, enabled, active, version, created_by, created_at, updated_by, updated_at) "
                        + "VALUES (?, 'PHYSICAL_TABLE', ?, ?, ?, ?, 'policy_test', ?, true, true, 0, 'policy-test', "
                        + "current_timestamp, 'policy-test', current_timestamp)",
                id,
                "policy-it-asset-" + suffix,
                "policy_it_table_" + suffix,
                "Data policy reference fixture",
                sourceId,
                "policy_it_table_" + suffix);
        createdAssetIds.add(id);
        return id;
    }

    private UUID insertColumn(UUID asset) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO gov_column (id, asset_id, name, physical_name, ordinal_position, data_type, "
                        + "nullable, active, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 1, 'text', true, true, current_timestamp, current_timestamp)",
                id,
                asset,
                "policy_col_" + suffix,
                "policy_col_" + suffix);
        createdColumnIds.add(id);
        return id;
    }

    private UUID insertDataset(UUID asset, long sourceId) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO ana_dataset (id, code, name, description, asset_id, source_id, enabled, "
                        + "created_by, updated_by) VALUES (?, ?, ?, ?, ?, ?, true, 'policy-test', 'policy-test')",
                id,
                "policy_it_dataset_" + suffix,
                "Policy Test Dataset " + suffix,
                "Data policy reference fixture",
                asset,
                sourceId);
        createdDatasetIds.add(id);
        return id;
    }

    private static String policyJson(
            String subjectType,
            String subjectId,
            String resourceType,
            String resourceId,
            String action,
            String effect,
            String maskType,
            Boolean enabled) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("subjectType", subjectType);
        body.put("subjectId", subjectId);
        body.put("resourceType", resourceType);
        body.put("resourceId", resourceId);
        body.put("action", action);
        body.put("effect", effect);
        body.put("maskType", maskType);
        body.put("enabled", enabled);
        try {
            return JSON.writeValueAsString(body);
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot serialize test policy", exception);
        }
    }
}
