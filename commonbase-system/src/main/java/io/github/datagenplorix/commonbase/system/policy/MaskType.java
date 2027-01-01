package io.github.datagenplorix.commonbase.system.policy;

/**
 * Masking strategy. {@code NULL} (clear the value) is stronger than
 * {@code PARTIAL} (partially hide the value).
 */
public enum MaskType {

    PARTIAL(1),
    NULL(2);

    private final int strength;

    MaskType(int strength) {
        this.strength = strength;
    }

    public int strength() {
        return strength;
    }
}
