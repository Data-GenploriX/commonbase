package io.github.datagenplorix.commonbase.system.policy;

/**
 * Raised when a data permission policy violates a business validation rule.
 */
public class PolicyValidationException extends RuntimeException {

    public PolicyValidationException(String message) {
        super(message);
    }
}
