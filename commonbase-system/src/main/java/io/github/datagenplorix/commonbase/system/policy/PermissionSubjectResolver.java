package io.github.datagenplorix.commonbase.system.policy;

import java.util.Set;

/**
 * SPI that resolves every policy subject a user belongs to.
 *
 * <p>Implementations are discovered as Spring beans and their results are
 * unioned by {@link PermissionEvaluator}. The built-in implementation resolves
 * {@code USER} and {@code ROLE} subjects from the system tables; future
 * organization tree integrations can add {@code ORG_NODE} subjects (one subject
 * per tree node, allowing a user to belong to multiple trees).</p>
 */
public interface PermissionSubjectResolver {

    /**
     * Returns all subjects for the username. The result must not be null;
     * an unknown user resolves to an empty set.
     */
    Set<PolicySubject> resolve(String username);
}
