package io.github.datagenplorix.commonbase.system.policy;

/**
 * Outcome of a matching data permission policy.
 *
 * <p>{@code ALLOW} is the implicit default when no policy matches and is never
 * persisted. Declared priority matches evaluation order: {@code DENY > MASK > ALLOW}.</p>
 */
public enum PolicyEffect {

    ALLOW(0),
    MASK(1),
    DENY(2);

    private final int priority;

    PolicyEffect(int priority) {
        this.priority = priority;
    }

    public int priority() {
        return priority;
    }
}
