package io.github.datagenplorix.commonbase.system.policy;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Evaluates column-level data permission policies for a user.
 *
 * <p>Evaluation takes the resource path from top to bottom (for example
 * {@code [DATASET, TABLE, COLUMN]}) and returns the decision for the leaf
 * resource. Enabled policies attached to the user's subjects and to any
 * resource on the path apply; for two {@code MASK} policies {@code NULL} is
 * stronger than {@code PARTIAL}, and at equal strength the deepest resource
 * wins. Any matching {@code DENY} wins over masking, and no match means
 * {@code ALLOW}.</p>
 *
 * <p>Subject types are intentionally not hard-coded: every
 * {@link PermissionSubjectResolver} bean contributes subjects and any subject
 * type (for example {@code ORG_NODE}) participates in matching.</p>
 */
@Service
public class PermissionEvaluator {

    private final List<PermissionSubjectResolver> subjectResolvers;
    private final DataPermissionPolicyRepository policyRepository;

    public PermissionEvaluator(
            List<PermissionSubjectResolver> subjectResolvers,
            DataPermissionPolicyRepository policyRepository) {
        this.subjectResolvers = List.copyOf(subjectResolvers);
        this.policyRepository = policyRepository;
    }

    @Transactional(readOnly = true)
    public PermissionDecision evaluate(String username, String action, List<ResourceRef> path) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("action must not be blank");
        }
        if (path == null) {
            throw new IllegalArgumentException("path must not be null");
        }
        String normalizedAction = action.trim().toUpperCase(Locale.ROOT);
        long policyVersion = currentPolicyVersion();

        List<ResourceRef> resourcePath = path.stream().filter(java.util.Objects::nonNull).toList();
        if (resourcePath.isEmpty()) {
            return PermissionDecision.allow(policyVersion);
        }
        Set<PolicySubject> subjects = resolveSubjects(username);
        if (subjects.isEmpty()) {
            return PermissionDecision.allow(policyVersion);
        }

        Set<String> resourceTypes = new LinkedHashSet<>();
        Set<String> resourceIds = new LinkedHashSet<>();
        for (ResourceRef ref : resourcePath) {
            resourceTypes.add(ref.resourceType());
            resourceIds.add(ref.resourceId());
        }
        List<DataPermissionPolicy> candidates = policyRepository.findEnabledCandidates(
                normalizedAction, resourceTypes, resourceIds);

        MaskType strongestMask = null;
        int strongestMaskDepth = -1;
        for (DataPermissionPolicy policy : candidates) {
            if (policy == null || !policy.isEnabled() || policy.getEffect() == null) {
                continue;
            }
            if (!normalizedAction.equals(policy.getAction())) {
                continue;
            }
            if (!subjects.contains(new PolicySubject(policy.getSubjectType(), policy.getSubjectId()))) {
                continue;
            }
            int depth = deepestMatchingDepth(policy, resourcePath);
            if (depth < 0) {
                continue;
            }
            if (policy.getEffect() == PolicyEffect.DENY) {
                return PermissionDecision.deny(policyVersion);
            }
            if (policy.getEffect() == PolicyEffect.MASK && policy.getMaskType() != null) {
                MaskType maskType = policy.getMaskType();
                if (strongestMask == null
                        || maskType.strength() > strongestMask.strength()
                        || (maskType.strength() == strongestMask.strength() && depth > strongestMaskDepth)) {
                    strongestMask = maskType;
                    strongestMaskDepth = depth;
                }
            }
        }
        if (strongestMask == null) {
            return PermissionDecision.allow(policyVersion);
        }
        return PermissionDecision.mask(strongestMask, policyVersion);
    }

    private Set<PolicySubject> resolveSubjects(String username) {
        Set<PolicySubject> subjects = new LinkedHashSet<>();
        for (PermissionSubjectResolver resolver : subjectResolvers) {
            Set<PolicySubject> resolved = resolver.resolve(username);
            if (resolved == null) {
                continue;
            }
            for (PolicySubject subject : resolved) {
                if (subject != null) {
                    subjects.add(subject);
                }
            }
        }
        return subjects;
    }

    private long currentPolicyVersion() {
        return PolicyVersion.fromContentDigest(policyRepository.contentDigest());
    }

    private static int deepestMatchingDepth(DataPermissionPolicy policy, List<ResourceRef> path) {
        int depth = -1;
        for (int i = 0; i < path.size(); i++) {
            ResourceRef ref = path.get(i);
            if (ref.resourceType().equals(policy.getResourceType())
                    && ref.resourceId().equals(policy.getResourceId())) {
                depth = i;
            }
        }
        return depth;
    }
}
