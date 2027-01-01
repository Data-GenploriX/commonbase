package io.github.datagenplorix.commonbase.system.policy;

import java.util.Locale;

/**
 * A subject a policy can be attached to, for example {@code USER}/{@code 7} or
 * {@code ROLE}/{@code 2}. Subject types are open-ended so future organization
 * trees can contribute {@code ORG_NODE} subjects without changing the evaluator.
 */
public record PolicySubject(String subjectType, String subjectId) {

    public PolicySubject {
        if (subjectType == null || subjectType.isBlank()) {
            throw new IllegalArgumentException("subjectType must not be blank");
        }
        if (subjectId == null || subjectId.isBlank()) {
            throw new IllegalArgumentException("subjectId must not be blank");
        }
        subjectType = subjectType.trim().toUpperCase(Locale.ROOT);
        subjectId = subjectId.trim();
    }
}
