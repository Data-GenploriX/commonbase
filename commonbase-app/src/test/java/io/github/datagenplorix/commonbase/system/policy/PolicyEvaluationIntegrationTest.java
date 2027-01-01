package io.github.datagenplorix.commonbase.system.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@PolicyIntegrationTest
class PolicyEvaluationIntegrationTest {

    private static final List<ResourceRef> PATH = List.of(
            new ResourceRef("DATASET", "ds:orders"),
            new ResourceRef("TABLE", "table:orders"),
            new ResourceRef("COLUMN", "col:orders.customer_phone"));

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);
    private final String username = "policy-it-user-" + suffix;
    private final String maskRoleCode = "POLICY_IT_MASK_" + suffix.toUpperCase(Locale.ROOT);
    private final String denyRoleCode = "POLICY_IT_DENY_" + suffix.toUpperCase(Locale.ROOT);
    private final List<Long> createdPolicyIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdRoleIds = new ArrayList<>();

    @Autowired
    private PermissionEvaluator evaluator;

    @Autowired
    private DataPermissionPolicyRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @AfterEach
    void cleanUpOnlyDataCreatedByThisTest() {
        for (Long policyId : createdPolicyIds) {
            jdbcTemplate.update("DELETE FROM data_permission_policy WHERE id = ?", policyId);
        }
        for (Long userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        for (Long roleId : createdRoleIds) {
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE role_id = ?", roleId);
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", roleId);
        }
    }

    @Test
    void userPolicyAppliesThroughUserSubjectFromSystemTables() {
        long userId = insertUser();
        savePolicy("USER", String.valueOf(userId), PolicyEffect.MASK, MaskType.PARTIAL,
                "COLUMN", "col:orders.customer_phone", "QUERY", true);

        PermissionDecision decision = evaluator.evaluate(username, "QUERY", PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.MASK);
        assertThat(decision.maskType()).isEqualTo(MaskType.PARTIAL);
        assertThat(decision.policyVersion()).isNotZero();
        assertThat(evaluator.evaluate(username, "EXPORT", PATH).effect()).isEqualTo(PolicyEffect.ALLOW);
        assertThat(evaluator.evaluate(username + "-stranger", "QUERY", PATH).effect())
                .isEqualTo(PolicyEffect.ALLOW);
    }

    @Test
    void rolePolicyAppliesThroughUserRoleMappingAndSkipsDisabledRoles() {
        long roleId = insertRole(maskRoleCode);
        long userId = insertUser();
        assignRole(userId, roleId);
        savePolicy("ROLE", String.valueOf(roleId), PolicyEffect.MASK, MaskType.PARTIAL,
                "COLUMN", "col:orders.customer_phone", "QUERY", true);

        assertThat(evaluator.evaluate(username, "QUERY", PATH).maskType()).isEqualTo(MaskType.PARTIAL);

        jdbcTemplate.update("UPDATE sys_role SET enabled = FALSE WHERE id = ?", roleId);

        assertThat(evaluator.evaluate(username, "QUERY", PATH).effect()).isEqualTo(PolicyEffect.ALLOW);
    }

    @Test
    void rolePoliciesAreUnionedAcrossAssignedRolesAndDenyWins() {
        long maskRoleId = insertRole(maskRoleCode);
        long denyRoleId = insertRole(denyRoleCode);
        long userId = insertUser();
        assignRole(userId, maskRoleId);
        assignRole(userId, denyRoleId);
        savePolicy("ROLE", String.valueOf(maskRoleId), PolicyEffect.MASK, MaskType.PARTIAL,
                "COLUMN", "col:orders.customer_phone", "QUERY", true);
        savePolicy("ROLE", String.valueOf(denyRoleId), PolicyEffect.DENY, null,
                "TABLE", "table:orders", "QUERY", true);

        PermissionDecision decision = evaluator.evaluate(username, "QUERY", PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.DENY);
        assertThat(decision.maskType()).isNull();
    }

    @Test
    void disabledPolicyIsIgnored() {
        long userId = insertUser();
        DataPermissionPolicy policy = savePolicy("USER", String.valueOf(userId), PolicyEffect.DENY, null,
                "TABLE", "table:orders", "QUERY", true);
        assertThat(evaluator.evaluate(username, "QUERY", PATH).effect()).isEqualTo(PolicyEffect.DENY);
        long beforeDisable = evaluator.evaluate(username, "QUERY", PATH).policyVersion();

        policy.setEnabled(false);
        policy.setUpdatedAt(Instant.now().plusSeconds(1));
        repository.save(policy);

        assertThat(evaluator.evaluate(username, "QUERY", PATH).effect()).isEqualTo(PolicyEffect.ALLOW);
        assertThat(evaluator.evaluate(username, "QUERY", PATH).policyVersion())
                .isNotEqualTo(beforeDisable);
    }

    @Test
    void policyVersionChangesWhenOnlyANonTimestampFieldChanges() {
        long userId = insertUser();
        DataPermissionPolicy policy = savePolicy("USER", String.valueOf(userId), PolicyEffect.MASK, MaskType.PARTIAL,
                "COLUMN", "col:orders.customer_phone", "QUERY", true);
        long before = evaluator.evaluate(username, "QUERY", PATH).policyVersion();

        policy.setResourceId("col:orders.customer_address");
        repository.save(policy);
        long after = evaluator.evaluate(username, "QUERY", PATH).policyVersion();

        assertThat(after).isNotEqualTo(before);
    }

    @Test
    void legacyPolicyRowWithNonUuidResourceIdStillApplies() {
        long userId = insertUser();
        Long legacyId = jdbcTemplate.queryForObject(
                "INSERT INTO data_permission_policy (subject_type, subject_id, resource_type, resource_id, "
                        + "action, effect, mask_type, enabled, created_by, updated_by) "
                        + "VALUES ('USER', ?, 'COLUMN', 'col:orders.legacy_phone', 'QUERY', 'DENY', NULL, "
                        + "true, 'legacy', 'legacy') RETURNING id",
                Long.class,
                String.valueOf(userId));
        createdPolicyIds.add(legacyId);

        PermissionDecision decision = evaluator.evaluate(username, "QUERY", List.of(
                new ResourceRef("TABLE", "table:orders"),
                new ResourceRef("COLUMN", "col:orders.legacy_phone")));

        assertThat(decision.effect()).isEqualTo(PolicyEffect.DENY);
    }

    @Test
    void policyVersionChangesOnCreateUpdateAndDelete() {
        long userId = insertUser();
        savePolicy("USER", String.valueOf(userId), PolicyEffect.MASK, MaskType.PARTIAL,
                "COLUMN", "col:orders.customer_phone", "QUERY", true);
        long afterCreate = evaluator.evaluate(username, "QUERY", PATH).policyVersion();

        DataPermissionPolicy second = savePolicy("USER", String.valueOf(userId), PolicyEffect.DENY, null,
                "TABLE", "table:orders", "QUERY", true);
        long afterSecondCreate = evaluator.evaluate(username, "QUERY", PATH).policyVersion();
        assertThat(afterSecondCreate).isNotEqualTo(afterCreate);

        second.setUpdatedAt(Instant.now().plusSeconds(5));
        repository.save(second);
        long afterUpdate = evaluator.evaluate(username, "QUERY", PATH).policyVersion();
        assertThat(afterUpdate).isNotEqualTo(afterSecondCreate);

        repository.delete(second);
        long afterDelete = evaluator.evaluate(username, "QUERY", PATH).policyVersion();
        assertThat(afterDelete).isNotEqualTo(afterUpdate);
        assertThat(afterDelete).isEqualTo(afterCreate);
    }

    @Test
    void policyVersionChangesWhenNonLatestPolicyIsUpdatedOrDeleted() {
        long userId = insertUser();
        DataPermissionPolicy older = savePolicy("USER", String.valueOf(userId), PolicyEffect.MASK, MaskType.PARTIAL,
                "COLUMN", "col:orders.customer_phone", "QUERY", true);
        Instant newerUpdatedAt = Instant.now().plusSeconds(3600);
        savePolicy("USER", String.valueOf(userId), PolicyEffect.DENY, null,
                "TABLE", "table:orders", "QUERY", true, newerUpdatedAt);
        long before = evaluator.evaluate(username, "QUERY", PATH).policyVersion();

        older.setResourceId("col:orders.customer_address");
        older.setUpdatedAt(Instant.now());
        repository.save(older);
        long afterUpdate = evaluator.evaluate(username, "QUERY", PATH).policyVersion();

        assertThat(older.getUpdatedAt()).isBefore(newerUpdatedAt);
        assertThat(afterUpdate).isNotEqualTo(before);

        repository.delete(older);
        long afterDelete = evaluator.evaluate(username, "QUERY", PATH).policyVersion();
        assertThat(afterDelete).isNotEqualTo(afterUpdate);
    }

    private long insertUser() {
        long id = jdbcTemplate.queryForObject(
                "INSERT INTO sys_user (username, password_hash, display_name, enabled) "
                        + "VALUES (?, ?, ?, TRUE) RETURNING id",
                Long.class,
                username,
                "not-used-by-policy-tests",
                "Policy Test User");
        createdUserIds.add(id);
        return id;
    }

    private long insertRole(String code) {
        long id = jdbcTemplate.queryForObject(
                "INSERT INTO sys_role (code, name, enabled) VALUES (?, ?, TRUE) RETURNING id",
                Long.class,
                code,
                "Policy Test " + code);
        createdRoleIds.add(id);
        return id;
    }

    private void assignRole(long userId, long roleId) {
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (?, ?)", userId, roleId);
    }

    private DataPermissionPolicy savePolicy(
            String subjectType,
            String subjectId,
            PolicyEffect effect,
            MaskType maskType,
            String resourceType,
            String resourceId,
            String action,
            boolean enabled) {
        return savePolicy(subjectType, subjectId, effect, maskType, resourceType, resourceId, action,
                enabled, Instant.now());
    }

    private DataPermissionPolicy savePolicy(
            String subjectType,
            String subjectId,
            PolicyEffect effect,
            MaskType maskType,
            String resourceType,
            String resourceId,
            String action,
            boolean enabled,
            Instant timestamp) {
        DataPermissionPolicy policy = new DataPermissionPolicy();
        policy.setSubjectType(subjectType);
        policy.setSubjectId(subjectId);
        policy.setResourceType(resourceType);
        policy.setResourceId(resourceId);
        policy.setAction(action);
        policy.setEffect(effect);
        policy.setMaskType(maskType);
        policy.setEnabled(enabled);
        policy.setCreatedBy("policy-test");
        policy.setCreatedAt(timestamp);
        policy.setUpdatedBy("policy-test");
        policy.setUpdatedAt(timestamp);
        DataPermissionPolicy saved = repository.save(policy);
        createdPolicyIds.add(saved.getId());
        return saved;
    }
}
