package io.github.datagenplorix.commonbase.governance.wide;

/**
 * Raised by the wide-table materializer when the scheduler cancelled or timed
 * out the run. The service records the build row as CANCELLED (cancel) or
 * FAILED (timeout) and lets the scheduler mark its own run failed.
 */
public class WideTableCancelledException extends RuntimeException {

    private final boolean timedOut;

    public WideTableCancelledException(String message, boolean timedOut) {
        super(message);
        this.timedOut = timedOut;
    }

    public boolean timedOut() {
        return timedOut;
    }
}
