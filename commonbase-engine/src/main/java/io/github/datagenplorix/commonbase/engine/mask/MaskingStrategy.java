package io.github.datagenplorix.commonbase.engine.mask;

import io.github.datagenplorix.commonbase.system.policy.MaskType;

/**
 * Replaces a value for a masked column. Implementations must be stateless and
 * thread-safe.
 */
public interface MaskingStrategy {

    MaskType maskType();

    /**
     * @param value raw value read from the result set, possibly {@code null}
     * @return masked value
     */
    Object mask(Object value);
}
