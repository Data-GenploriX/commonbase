package io.github.datagenplorix.commonbase.system.policy;

/**
 * Raised when a data permission policy id does not exist.
 */
public class PolicyNotFoundException extends RuntimeException {

    public PolicyNotFoundException(long id) {
        super("Data policy " + id + " was not found");
    }
}
