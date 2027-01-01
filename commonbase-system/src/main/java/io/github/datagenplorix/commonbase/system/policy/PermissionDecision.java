package io.github.datagenplorix.commonbase.system.policy;

/**
 * Decision for the leaf resource of an evaluation path.
 *
 * @param effect        {@code ALLOW}, {@code DENY} or {@code MASK}
 * @param maskType      masking strategy, only present when {@code effect == MASK}
 * @param policyVersion numeric version of the policy table; changes after any
 *                      policy create/update/delete and can be used in cache keys
 */
public record PermissionDecision(PolicyEffect effect, MaskType maskType, long policyVersion) {

    public PermissionDecision {
        if (effect == null) {
            throw new IllegalArgumentException("effect must not be null");
        }
        if (effect == PolicyEffect.MASK && maskType == null) {
            throw new IllegalArgumentException("maskType is required when effect is MASK");
        }
        if (effect != PolicyEffect.MASK && maskType != null) {
            throw new IllegalArgumentException("maskType is only allowed when effect is MASK");
        }
    }

    public static PermissionDecision allow(long policyVersion) {
        return new PermissionDecision(PolicyEffect.ALLOW, null, policyVersion);
    }

    public static PermissionDecision deny(long policyVersion) {
        return new PermissionDecision(PolicyEffect.DENY, null, policyVersion);
    }

    public static PermissionDecision mask(MaskType maskType, long policyVersion) {
        return new PermissionDecision(PolicyEffect.MASK, maskType, policyVersion);
    }
}
