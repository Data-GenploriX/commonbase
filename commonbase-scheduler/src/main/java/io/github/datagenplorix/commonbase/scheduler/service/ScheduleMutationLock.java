package io.github.datagenplorix.commonbase.scheduler.service;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

/**
 * Serializes schedule mutations (create/update/delete/pause/resume and the
 * periodic reconciliation). Every mutation re-reads the committed task
 * definition while holding this lock, so a stale reconciliation snapshot can
 * never overwrite a newer update and vice versa.
 */
@Component
public class ScheduleMutationLock {

    private final ReentrantLock lock = new ReentrantLock();

    public void run(Runnable action) {
        lock.lock();
        try {
            action.run();
        } finally {
            lock.unlock();
        }
    }

    public <T> T call(Supplier<T> action) {
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }
}
