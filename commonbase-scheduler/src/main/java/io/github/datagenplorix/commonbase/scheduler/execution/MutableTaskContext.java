package io.github.datagenplorix.commonbase.scheduler.execution;

import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;

/**
 * Internal extension used by the local runtime to expose timeout/cancellation
 * state back to handlers.
 */
interface MutableTaskContext extends TaskContext {

    void markTimedOut();

    void markCancelled();
}
