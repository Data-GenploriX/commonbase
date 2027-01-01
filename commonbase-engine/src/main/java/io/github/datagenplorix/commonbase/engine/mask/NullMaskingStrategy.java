package io.github.datagenplorix.commonbase.engine.mask;

import io.github.datagenplorix.commonbase.system.policy.MaskType;

/**
 * {@link MaskType#NULL} strategy: always returns {@code null}.
 */
public final class NullMaskingStrategy implements MaskingStrategy {

    @Override
    public MaskType maskType() {
        return MaskType.NULL;
    }

    @Override
    public Object mask(Object value) {
        return null;
    }
}
