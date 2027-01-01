package io.github.datagenplorix.commonbase.engine.mask;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.system.policy.MaskType;

/**
 * Registry of masking strategies. The built-in {@link MaskType#NULL} and
 * {@link MaskType#PARTIAL} strategies are always present; additional Spring
 * beans of type {@link MaskingStrategy} replace or extend them by
 * {@link MaskingStrategy#maskType()}.
 *
 * <p>An unknown or missing mask type is an explicit failure
 * ({@link QueryError#MASKING_FAILED}); it is never treated as "allow".</p>
 */
@Component
public class MaskingStrategies {

    private final Map<MaskType, MaskingStrategy> strategies;

    public MaskingStrategies(List<MaskingStrategy> customStrategies) {
        Map<MaskType, MaskingStrategy> registered = new EnumMap<>(MaskType.class);
        registered.put(MaskType.NULL, new NullMaskingStrategy());
        registered.put(MaskType.PARTIAL, new PartialMaskingStrategy());
        if (customStrategies != null) {
            for (MaskingStrategy strategy : customStrategies) {
                if (strategy == null) {
                    throw new IllegalStateException("MaskingStrategy beans must not be null");
                }
                MaskType type = strategy.maskType();
                if (type == null) {
                    throw new IllegalStateException(
                            "MaskingStrategy " + strategy.getClass().getName() + " must declare maskType()");
                }
                registered.put(type, strategy);
            }
        }
        this.strategies = Collections.unmodifiableMap(registered);
    }

    /**
     * @throws QueryException with {@link QueryError#MASKING_FAILED} when no
     *                        strategy is registered for the mask type
     */
    public MaskingStrategy require(MaskType maskType) {
        if (maskType == null) {
            throw new QueryException(QueryError.MASKING_FAILED, "mask type must not be null");
        }
        MaskingStrategy strategy = strategies.get(maskType);
        if (strategy == null) {
            throw new QueryException(
                    QueryError.MASKING_FAILED, "unsupported mask type: " + maskType);
        }
        return strategy;
    }

    public boolean supports(MaskType maskType) {
        return maskType != null && strategies.containsKey(maskType);
    }

    /**
     * @return the stronger of two mask types ({@code NULL} wins over
     *         {@code PARTIAL}); {@code null} means "no mask"
     */
    public static MaskType stronger(MaskType left, MaskType right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left.strength() >= right.strength() ? left : right;
    }
}
