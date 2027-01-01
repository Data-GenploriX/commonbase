package io.github.datagenplorix.commonbase.system.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Proves the evaluator accepts arbitrary subject types contributed by extra
 * {@link PermissionSubjectResolver} beans (here a fake multi-tree ORG_NODE
 * resolver), while the default USER/ROLE resolver keeps working alongside it.
 *
 * <p>Every run uses its own random ORG_NODE username and only removes the rows
 * this test created, so it is safe on a shared test database.</p>
 */
@PolicyIntegrationTest
@Import(PolicyEvaluationOrgNodeIntegrationTest.FakeOrgResolverConfig.class)
class PolicyEvaluationOrgNodeIntegrationTest {

    private static final String RUN_ID = UUID.randomUUID().toString().substring(0, 8);
    private static final String ORG_USER = "org-user-" + RUN_ID;
    private static final String ORG_TREE_A_NODE_1 = "org-tree-a-" + RUN_ID + ":node-1";
    private static final String ORG_TREE_A_NODE_2 = "org-tree-a-" + RUN_ID + ":node-2";
    private static final String ORG_TREE_B_NODE_9 = "org-tree-b-" + RUN_ID + ":node-9";
    private static final String ORG_TREE_C_NODE_1 = "org-tree-c-" + RUN_ID + ":node-1";
    private static final List<ResourceRef> PATH = List.of(
            new ResourceRef("DATASET", "ds:orders"),
            new ResourceRef("TABLE", "table:orders"),
            new ResourceRef("COLUMN", "col:orders.customer_phone"));

    @TestConfiguration(proxyBeanMethods = false)
    static class FakeOrgResolverConfig {

        @Bean
        PermissionSubjectResolver fakeOrganizationNodeResolver() {
            return username -> ORG_USER.equals(username)
                    ? Set.of(
                            new PolicySubject("ORG_NODE", ORG_TREE_A_NODE_1),
                            new PolicySubject("ORG_NODE", ORG_TREE_A_NODE_2),
                            new PolicySubject("ORG_NODE", ORG_TREE_B_NODE_9))
                    : Set.of();
        }
    }

    @Autowired
    private PermissionEvaluator evaluator;

    @Autowired
    private DataPermissionPolicyRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<Long> createdPolicyIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();

    @AfterEach
    void cleanUpOnlyDataCreatedByThisTest() {
        for (Long policyId : createdPolicyIds) {
            jdbcTemplate.update("DELETE FROM data_permission_policy WHERE id = ?", policyId);
        }
        for (Long userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
    }

    @Test
    void masksFromOrganizationNodesAcrossTreesUseStrongestMask() {
        savePolicy("ORG_NODE", ORG_TREE_A_NODE_1, PolicyEffect.MASK, MaskType.PARTIAL,
                "COLUMN", "col:orders.customer_phone", "QUERY", true);
        savePolicy("ORG_NODE", ORG_TREE_B_NODE_9, PolicyEffect.MASK, MaskType.NULL,
                "COLUMN", "col:orders.customer_phone", "QUERY", true);

        PermissionDecision member = evaluator.evaluate(ORG_USER, "QUERY", PATH);
        PermissionDecision stranger = evaluator.evaluate(ORG_USER + "-stranger", "QUERY", PATH);

        assertThat(member.effect()).isEqualTo(PolicyEffect.MASK);
        assertThat(member.maskType()).isEqualTo(MaskType.NULL);
        assertThat(stranger.effect()).isEqualTo(PolicyEffect.ALLOW);
    }

    @Test
    void denyFromOneOrganizationNodeWinsOverMaskFromAnother() {
        savePolicy("ORG_NODE", ORG_TREE_A_NODE_1, PolicyEffect.MASK, MaskType.PARTIAL,
                "COLUMN", "col:orders.customer_phone", "QUERY", true);
        savePolicy("ORG_NODE", ORG_TREE_A_NODE_2, PolicyEffect.DENY, null,
                "TABLE", "table:orders", "QUERY", true);

        PermissionDecision decision = evaluator.evaluate(ORG_USER, "QUERY", PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.DENY);
        assertThat(decision.maskType()).isNull();
    }

    @Test
    void policiesForUnrelatedOrganizationNodesAreIgnored() {
        savePolicy("ORG_NODE", ORG_TREE_C_NODE_1, PolicyEffect.DENY, null,
                "TABLE", "table:orders", "QUERY", true);

        PermissionDecision decision = evaluator.evaluate(ORG_USER, "QUERY", PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.ALLOW);
    }

    @Test
    void defaultAndOrganizationNodeResolversAreUnioned() {
        long userId = jdbcTemplate.queryForObject(
                "INSERT INTO sys_user (username, password_hash, display_name, enabled) "
                        + "VALUES (?, ?, ?, TRUE) RETURNING id",
                Long.class,
                ORG_USER,
                "not-used-by-policy-tests",
                "Organization User");
        createdUserIds.add(userId);
        savePolicy("USER", String.valueOf(userId), PolicyEffect.DENY, null,
                "DATASET", "ds:orders", "QUERY", true);
        savePolicy("ORG_NODE", ORG_TREE_A_NODE_1, PolicyEffect.MASK, MaskType.PARTIAL,
                "COLUMN", "col:orders.customer_phone", "QUERY", true);

        PermissionDecision decision = evaluator.evaluate(ORG_USER, "QUERY", PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.DENY);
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
        Instant now = Instant.now();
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
        policy.setCreatedAt(now);
        policy.setUpdatedBy("policy-test");
        policy.setUpdatedAt(now);
        DataPermissionPolicy saved = repository.save(policy);
        createdPolicyIds.add(saved.getId());
        return saved;
    }
}
