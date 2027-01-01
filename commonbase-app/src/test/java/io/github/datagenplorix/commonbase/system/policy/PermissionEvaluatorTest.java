package io.github.datagenplorix.commonbase.system.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PermissionEvaluatorTest {

    private static final String USERNAME = "alice";
    private static final String ACTION = "QUERY";
    private static final ResourceRef DATASET = new ResourceRef("DATASET", "ds:orders");
    private static final ResourceRef TABLE = new ResourceRef("TABLE", "table:orders");
    private static final ResourceRef COLUMN = new ResourceRef("COLUMN", "col:orders.customer_phone");
    private static final List<ResourceRef> PATH = List.of(DATASET, TABLE, COLUMN);
    private static final String TABLE_DIGEST =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private DataPermissionPolicyRepository repository;

    @BeforeEach
    void setUp() {
        repository = mock(DataPermissionPolicyRepository.class);
        when(repository.contentDigest()).thenReturn(TABLE_DIGEST);
    }

    @Test
    void defaultDecisionIsAllowWhenNoPolicyMatches() {
        stubCandidates();

        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, " query ", PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.ALLOW);
        assertThat(decision.maskType()).isNull();
        assertThat(decision.policyVersion()).isEqualTo(expectedVersion());
        verify(repository).findEnabledCandidates(
                eq("QUERY"),
                eq(Set.of("DATASET", "TABLE", "COLUMN")),
                eq(Set.of("ds:orders", "table:orders", "col:orders.customer_phone")));
        verify(repository).contentDigest();
    }

    @Test
    void denyOnLeafResourceIsReturned() {
        stubCandidates(policy("USER", "7", PolicyEffect.DENY, null, "COLUMN", COLUMN.resourceId()));

        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.DENY);
        assertThat(decision.maskType()).isNull();
    }

    @Test
    void denyOnParentResourceAppliesToLeaf() {
        stubCandidates(policy("ROLE", "2", PolicyEffect.DENY, null, "TABLE", TABLE.resourceId()));

        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.DENY);
    }

    @Test
    void denyWinsOverMaskEvenWhenTheMaskIsDeeper() {
        stubCandidates(
                policy("USER", "7", PolicyEffect.DENY, null, "DATASET", DATASET.resourceId()),
                policy("ROLE", "2", PolicyEffect.MASK, MaskType.NULL, "COLUMN", COLUMN.resourceId()));

        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.DENY);
        assertThat(decision.maskType()).isNull();
    }

    @Test
    void maskOnLeafColumnReturnsMaskType() {
        stubCandidates(policy("ROLE", "2", PolicyEffect.MASK, MaskType.PARTIAL, "COLUMN", COLUMN.resourceId()));

        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.MASK);
        assertThat(decision.maskType()).isEqualTo(MaskType.PARTIAL);
    }

    @Test
    void maskOnParentResourceAppliesToLeaf() {
        stubCandidates(policy("USER", "7", PolicyEffect.MASK, MaskType.PARTIAL, "TABLE", TABLE.resourceId()));

        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.MASK);
        assertThat(decision.maskType()).isEqualTo(MaskType.PARTIAL);
    }

    @Test
    void nullMaskIsStrongerThanPartialMaskEvenOnAParentResource() {
        stubCandidates(
                policy("USER", "7", PolicyEffect.MASK, MaskType.NULL, "TABLE", TABLE.resourceId()),
                policy("ROLE", "2", PolicyEffect.MASK, MaskType.PARTIAL, "COLUMN", COLUMN.resourceId()));

        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.MASK);
        assertThat(decision.maskType()).isEqualTo(MaskType.NULL);
    }

    @Test
    void rolePoliciesAreUnionedAcrossRoles() {
        PermissionSubjectResolver resolver = username -> Set.of(
                new PolicySubject("USER", "7"),
                new PolicySubject("ROLE", "2"),
                new PolicySubject("ROLE", "3"));
        stubCandidates(
                policy("ROLE", "2", PolicyEffect.MASK, MaskType.PARTIAL, "COLUMN", COLUMN.resourceId()),
                policy("ROLE", "3", PolicyEffect.MASK, MaskType.NULL, "COLUMN", COLUMN.resourceId()));

        PermissionDecision decision = evaluator(resolver).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.MASK);
        assertThat(decision.maskType()).isEqualTo(MaskType.NULL);
    }

    @Test
    void subjectResolversAreUnioned() {
        PermissionSubjectResolver userResolver = username -> Set.of(new PolicySubject("USER", "7"));
        PermissionSubjectResolver roleResolver = username -> Set.of(new PolicySubject("ROLE", "2"));
        stubCandidates(policy("ROLE", "2", PolicyEffect.DENY, null, "TABLE", TABLE.resourceId()));

        PermissionDecision decision = evaluator(userResolver, roleResolver).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.DENY);
    }

    @Test
    void organizationNodeSubjectsFromMultipleTreesAreSupported() {
        PermissionSubjectResolver orgResolver = username -> "org-user".equals(username)
                ? Set.of(
                        new PolicySubject("ORG_NODE", "org-tree-a:node-1"),
                        new PolicySubject("ORG_NODE", "org-tree-b:node-9"))
                : Set.of();
        stubCandidates(
                policy("ORG_NODE", "org-tree-a:node-1", PolicyEffect.MASK, MaskType.PARTIAL,
                        "COLUMN", COLUMN.resourceId()),
                policy("ORG_NODE", "org-tree-b:node-9", PolicyEffect.MASK, MaskType.NULL,
                        "COLUMN", COLUMN.resourceId()));
        PermissionEvaluator evaluator = evaluator(orgResolver);

        PermissionDecision member = evaluator.evaluate("org-user", ACTION, PATH);
        PermissionDecision stranger = evaluator.evaluate("other-user", ACTION, PATH);

        assertThat(member.effect()).isEqualTo(PolicyEffect.MASK);
        assertThat(member.maskType()).isEqualTo(MaskType.NULL);
        assertThat(stranger.effect()).isEqualTo(PolicyEffect.ALLOW);
    }

    @Test
    void denyFromOneOrganizationTreeWinsOverMaskFromAnother() {
        PermissionSubjectResolver orgResolver = username -> Set.of(
                new PolicySubject("ORG_NODE", "org-tree-a:node-1"),
                new PolicySubject("ORG_NODE", "org-tree-a:node-2"),
                new PolicySubject("ORG_NODE", "org-tree-b:node-9"));
        stubCandidates(
                policy("ORG_NODE", "org-tree-b:node-9", PolicyEffect.MASK, MaskType.PARTIAL,
                        "COLUMN", COLUMN.resourceId()),
                policy("ORG_NODE", "org-tree-a:node-2", PolicyEffect.DENY, null,
                        "TABLE", TABLE.resourceId()));

        PermissionDecision decision = evaluator(orgResolver).evaluate("org-user", ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.DENY);
        assertThat(decision.maskType()).isNull();
    }

    @Test
    void disabledPoliciesAreIgnored() {
        stubCandidates(policy("USER", "7", PolicyEffect.DENY, null,
                "COLUMN", COLUMN.resourceId(), ACTION, false));

        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.ALLOW);
    }

    @Test
    void policiesForOtherActionsAreIgnored() {
        stubCandidates(policy("USER", "7", PolicyEffect.DENY, null,
                "COLUMN", COLUMN.resourceId(), "EXPORT", true));

        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.ALLOW);
    }

    @Test
    void policiesForOtherSubjectsAreIgnored() {
        stubCandidates(
                policy("USER", "99", PolicyEffect.DENY, null, "COLUMN", COLUMN.resourceId()),
                policy("ROLE", "98", PolicyEffect.DENY, null, "TABLE", TABLE.resourceId()));

        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.ALLOW);
    }

    @Test
    void emptyPathReturnsAllowWithoutLoadingCandidates() {
        PermissionDecision decision = evaluator(aliceSubjects()).evaluate(USERNAME, ACTION, List.of());

        assertThat(decision.effect()).isEqualTo(PolicyEffect.ALLOW);
        assertThat(decision.policyVersion()).isEqualTo(expectedVersion());
        verify(repository, never()).findEnabledCandidates(anyString(), anyCollection(), anyCollection());
    }

    @Test
    void unknownUserWithoutSubjectsIsAllowed() {
        stubCandidates(policy("USER", "7", PolicyEffect.DENY, null, "COLUMN", COLUMN.resourceId()));

        PermissionDecision decision = evaluator(username -> Set.of()).evaluate("unknown", ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.ALLOW);
    }

    @Test
    void nullResolverResultIsTreatedAsNoSubjects() {
        stubCandidates(policy("USER", "7", PolicyEffect.DENY, null, "COLUMN", COLUMN.resourceId()));

        PermissionDecision decision = evaluator(username -> null).evaluate(USERNAME, ACTION, PATH);

        assertThat(decision.effect()).isEqualTo(PolicyEffect.ALLOW);
    }

    private PermissionEvaluator evaluator(PermissionSubjectResolver... resolvers) {
        return new PermissionEvaluator(List.of(resolvers), repository);
    }

    private void stubCandidates(DataPermissionPolicy... policies) {
        when(repository.findEnabledCandidates(anyString(), anyCollection(), anyCollection()))
                .thenReturn(List.of(policies));
    }

    private static long expectedVersion() {
        return PolicyVersion.fromContentDigest(TABLE_DIGEST);
    }

    private static PermissionSubjectResolver aliceSubjects() {
        return username -> USERNAME.equals(username)
                ? Set.of(new PolicySubject("USER", "7"), new PolicySubject("ROLE", "2"))
                : Set.of();
    }

    private static DataPermissionPolicy policy(
            String subjectType,
            String subjectId,
            PolicyEffect effect,
            MaskType maskType,
            String resourceType,
            String resourceId) {
        return policy(subjectType, subjectId, effect, maskType, resourceType, resourceId, ACTION, true);
    }

    private static DataPermissionPolicy policy(
            String subjectType,
            String subjectId,
            PolicyEffect effect,
            MaskType maskType,
            String resourceType,
            String resourceId,
            String action,
            boolean enabled) {
        DataPermissionPolicy policy = new DataPermissionPolicy();
        policy.setSubjectType(subjectType);
        policy.setSubjectId(subjectId);
        policy.setResourceType(resourceType);
        policy.setResourceId(resourceId);
        policy.setAction(action);
        policy.setEffect(effect);
        policy.setMaskType(maskType);
        policy.setEnabled(enabled);
        return policy;
    }
}
