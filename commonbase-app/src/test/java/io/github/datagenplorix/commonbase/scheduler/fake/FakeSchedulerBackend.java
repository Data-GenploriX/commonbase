package io.github.datagenplorix.commonbase.scheduler.fake;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.CronExpression;

import io.github.datagenplorix.commonbase.scheduler.api.ScheduleState;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerCapabilities;
import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.backend.AbstractSchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunCoordinator;

/**
 * In-memory {@code SchedulerBackend} used by the contract tests. It does not
 * start Quartz: cron evaluation uses Spring's simple 6-field cron parser and
 * one in-process timer thread. Trigger semantics (idempotency, concurrency,
 * execution) are delegated to the same {@link TaskRunCoordinator} as the
 * Quartz backend.
 *
 * <p>This is a test double only; it lives in test sources on purpose.</p>
 */
public class FakeSchedulerBackend extends AbstractSchedulerBackend {

    private static final Logger log = LoggerFactory.getLogger(FakeSchedulerBackend.class);

    private final TaskRunCoordinator coordinator;
    private final ScheduledExecutorService timer;
    private final Map<String, Entry> entries = new HashMap<>();
    private final Set<String> failingScheduleCodes = new HashSet<>();

    public FakeSchedulerBackend(TaskRunCoordinator coordinator) {
        super("fake", SchedulerCapabilities.singleNodeFull(), coordinator);
        this.coordinator = coordinator;
        this.timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "fake-scheduler-timer");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public synchronized ScheduleState schedule(TaskDefinition definition) {
        String code = definition.code();
        if (failingScheduleCodes.contains(code)) {
            throw new IllegalStateException("simulated schedule failure for task " + code);
        }
        if (!definition.enabled()) {
            remove(code);
            return ScheduleState.unscheduled(code);
        }
        CronExpression cron = parseCron(definition.cronExpression());
        if (cron == null) {
            remove(code);
            return ScheduleState.unscheduled(code);
        }
        Entry existing = entries.get(code);
        // The definition's paused flag is the desired state; compare the actual
        // entry pause flag too so a divergent direct pause()/resume() is aligned
        // by schedule()/reconcile() just like Quartz trigger state is.
        if (existing != null && existing.definition.equals(definition)
                && existing.paused == definition.paused()) {
            return stateOf(existing);
        }
        boolean paused = definition.paused();
        cancelFuture(existing);
        Entry entry = new Entry(definition, cron);
        entry.paused = paused;
        entries.put(code, entry);
        if (!paused) {
            entry.nextFireTime = nextFireTime(cron, definition.timezone(), Instant.now());
            arm(entry);
        }
        return stateOf(entry);
    }

    @Override
    public synchronized void cancel(String taskCode) {
        remove(taskCode);
    }

    @Override
    public synchronized ScheduleState pause(String taskCode) {
        Entry entry = entries.get(taskCode);
        if (entry == null) {
            return ScheduleState.unscheduled(taskCode);
        }
        entry.paused = true;
        entry.nextFireTime = null;
        cancelFuture(entry);
        return stateOf(entry);
    }

    @Override
    public synchronized ScheduleState resume(String taskCode) {
        Entry entry = entries.get(taskCode);
        if (entry == null) {
            return ScheduleState.unscheduled(taskCode);
        }
        if (!entry.paused) {
            return stateOf(entry);
        }
        entry.paused = false;
        entry.nextFireTime = nextFireTime(entry.cron, entry.definition.timezone(), Instant.now());
        arm(entry);
        return stateOf(entry);
    }

    @Override
    public synchronized Optional<ScheduleState> state(String taskCode) {
        Entry entry = entries.get(taskCode);
        return entry == null ? Optional.empty() : Optional.of(stateOf(entry));
    }

    @Override
    public synchronized void reconcile(java.util.Collection<TaskDefinition> definitions) {
        Set<String> enabledCodes = new HashSet<>();
        for (TaskDefinition definition : definitions) {
            if (definition.enabled()) {
                enabledCodes.add(definition.code());
                try {
                    schedule(definition);
                } catch (RuntimeException exception) {
                    log.error("Fake scheduler failed to reconcile task {}; continuing", definition.code(), exception);
                }
            } else {
                try {
                    cancel(definition.code());
                } catch (RuntimeException exception) {
                    log.error("Fake scheduler failed to cancel task {}; continuing", definition.code(), exception);
                }
            }
        }
        for (String code : new ArrayList<>(entries.keySet())) {
            if (!enabledCodes.contains(code)) {
                remove(code);
            }
        }
    }

    private synchronized void remove(String code) {
        Entry entry = entries.remove(code);
        if (entry != null) {
            cancelFuture(entry);
        }
    }

    /**
     * Test-only fault injection: every schedule call for the task fails until
     * {@link #clearFailures()} is called.
     */
    public synchronized void failSchedulesFor(String taskCode) {
        failingScheduleCodes.add(taskCode);
    }

    public synchronized void clearFailures() {
        failingScheduleCodes.clear();
    }

    private ScheduleState stateOf(Entry entry) {
        return new ScheduleState(
                entry.definition.code(),
                true,
                entry.paused,
                entry.paused ? null : entry.nextFireTime);
    }

    private void arm(Entry entry) {
        cancelFuture(entry);
        if (entry.paused || entry.nextFireTime == null) {
            return;
        }
        long delayMillis = Math.max(0L, Duration.between(Instant.now(), entry.nextFireTime).toMillis());
        Instant planned = entry.nextFireTime;
        String code = entry.definition.code();
        entry.future = timer.schedule(() -> fire(code, planned), delayMillis, TimeUnit.MILLISECONDS);
    }

    private void fire(String code, Instant planned) {
        TaskDefinition definition;
        synchronized (this) {
            Entry entry = entries.get(code);
            if (entry == null || entry.paused || !entry.definition.enabled()
                    || !planned.equals(entry.nextFireTime)) {
                return;
            }
            entry.future = null;
            definition = entry.definition;
        }
        try {
            coordinator.fireScheduled(code, planned);
        } catch (RuntimeException exception) {
            log.warn("Fake scheduler firing failed for task {}: {}", code, exception.toString());
        }
        synchronized (this) {
            Entry entry = entries.get(code);
            if (entry == null || entry.paused || !entry.definition.enabled()
                    || entry.definition != definition) {
                return;
            }
            Instant next = nextFireTime(entry.cron, entry.definition.timezone(), planned);
            Instant now = Instant.now();
            if (next != null && !next.isAfter(now)) {
                next = nextFireTime(entry.cron, entry.definition.timezone(), now);
            }
            entry.nextFireTime = next;
            arm(entry);
        }
    }

    private static void cancelFuture(Entry entry) {
        if (entry != null && entry.future != null) {
            entry.future.cancel(false);
            entry.future = null;
        }
    }

    private static Instant nextFireTime(CronExpression cron, String timezone, Instant after) {
        ZoneId zone = ZoneId.of(timezone);
        LocalDateTime base = LocalDateTime.ofInstant(after, zone);
        LocalDateTime next = cron.next(base);
        return next == null ? null : next.atZone(zone).toInstant();
    }

    /**
     * Parses a Quartz-style cron using Spring's 6-field parser. The optional
     * year field is accepted only when it is a wildcard (the fake backend does
     * not evaluate years), and Quartz's {@code ?} placeholder maps to {@code *}.
     */
    private static CronExpression parseCron(String expression) {
        try {
            String normalized = expression == null ? "" : expression.trim();
            String[] fields = normalized.split("\\s+");
            if (fields.length == 7) {
                String year = fields[6];
                if (!"*".equals(year) && !"?".equals(year)) {
                    log.warn("Fake scheduler does not support a cron year field; skipping {}", expression);
                    return null;
                }
                normalized = String.join(" ", Arrays.copyOf(fields, 6));
            }
            normalized = normalized.replace('?', '*');
            return CronExpression.parse(normalized);
        } catch (IllegalArgumentException exception) {
            log.warn("Fake scheduler cannot parse cron '{}': {}", expression, exception.getMessage());
            return null;
        }
    }

    @PreDestroy
    public synchronized void shutdown() {
        for (Entry entry : entries.values()) {
            cancelFuture(entry);
        }
        entries.clear();
        timer.shutdownNow();
    }

    private static final class Entry {

        private final TaskDefinition definition;
        private final CronExpression cron;
        private boolean paused;
        private Instant nextFireTime;
        private ScheduledFuture<?> future;

        private Entry(TaskDefinition definition, CronExpression cron) {
            this.definition = definition;
            this.cron = cron;
        }
    }
}
