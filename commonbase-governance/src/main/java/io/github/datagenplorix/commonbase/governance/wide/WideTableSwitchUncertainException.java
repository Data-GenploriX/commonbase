package io.github.datagenplorix.commonbase.governance.wide;

/**
 * Raised when a MySQL target switch cannot be classified as applied or not
 * applied (for example the connection dropped while the {@code RENAME TABLE}
 * outcome was being inspected). The build row keeps {@code switch_state =
 * PENDING} so startup recovery can inspect the physical target table later;
 * the build must not be reported as CANCELLED/FAILED-with-cleanup as if the
 * switch had definitely not happened.
 */
public class WideTableSwitchUncertainException extends RuntimeException {

    public WideTableSwitchUncertainException(String message) {
        super(message);
    }
}
