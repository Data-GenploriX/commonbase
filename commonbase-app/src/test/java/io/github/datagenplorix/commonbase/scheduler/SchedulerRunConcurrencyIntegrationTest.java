package io.github.datagenplorix.commonbase.scheduler;

import static io.github.datagenplorix.commonbase.scheduler.SchedulerTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunStore;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;

/**
 * M8: attempt start and failure/retry decisions lock the task row, the same
 * row used by disable/delete. The tests hold that row lock in a transaction
 * while a worker thread calls {@link TaskRunStore}, wait until PostgreSQL
 * reports the worker waiting on the lock (no timing-based race), then commit
 * the disable and assert the serialized outcome.
 */
@SchedulerIntegrationTest
class SchedulerRunConcurrencyIntegrationTest {

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TaskDefinitionRepository taskRepository;

    @Autowired
    private TaskRunRepository runRepository;

    @Autowired
    private TaskRunStore runStore;

    private final List<String> createdCodes = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (String code : createdCodes) {
            runRepository.deleteAll(runRepository.findByTaskCode(code));
            taskRepository.findByCode(code).ifPresent(taskRepository::delete);
        }
        createdCodes.clear();
    }

    @Test
    void beginAttemptWaitsForDisableCommitAndThenCancelsQueuedRetry() throws Exception {
        String code = unique("lock-begin");
        TaskDefinitionEntity task = saveTask(code);
        TaskRunEntity queuedRetry = saveQueuedRetry(task, code);

        TaskRunStore.AttemptStart start = runWhileTaskRowLockedAndDisabled(
                task.getId(), () -> runStore.beginAttempt(queuedRetry.getRunId(), true));

        assertThat(start).isNull();
        TaskRunEntity canceled = runRepository.findByRunId(queuedRetry.getRunId()).orElseThrow();
        assertThat(canceled.getStatus()).isEqualTo(TaskStatus.CANCELED);
        assertThat(canceled.getAttempt()).isEqualTo(1);
        assertThat(canceled.getFinishedAt()).isNotNull();
        assertThat(canceled.getErrorMessage()).contains("retry canceled");
    }

    @Test
    void finishFailureWaitsForDisableCommitAndDoesNotScheduleRetry() throws Exception {
        String code = unique("lock-finish");
        TaskDefinitionEntity task = saveTask(code);
        TaskRun run = runStore.createManualRun(code, "lock-finish-" + UUID.randomUUID());
        TaskRunStore.AttemptStart started = runStore.beginAttempt(run.runId(), false);
        assertThat(started).isNotNull();
        assertThat(started.run().attempt()).isEqualTo(1);

        TaskRunStore.FailureResult result = runWhileTaskRowLockedAndDisabled(
                task.getId(), () -> runStore.finishFailure(run.runId(), 1, "boom", true));

        assertThat(result.retryPending()).isFalse();
        TaskRunEntity failed = runRepository.findByRunId(run.runId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(failed.getAttempt()).isEqualTo(1);
        assertThat(failed.getFinishedAt()).isNotNull();
        assertThat(failed.getErrorMessage()).isEqualTo("boom");
    }

    /**
     * Locks and disables the task row inside one transaction, starts the worker
     * action while the lock is held, waits until PostgreSQL reports a session
     * blocked on a lock while querying sched_task_definition, then returns so
     * the transaction commits and the worker can proceed.
     */
    private <T> T runWhileTaskRowLockedAndDisabled(long taskId, Callable<T> action) throws Exception {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "scheduler-lock-test-waiter");
            thread.setDaemon(true);
            return thread;
        });
        try {
            @SuppressWarnings("unchecked")
            Future<T>[] holder = new Future[1];
            transaction.executeWithoutResult(status -> {
                TaskDefinitionEntity locked = taskRepository.findByIdForUpdate(taskId).orElseThrow();
                locked.setEnabled(false);
                taskRepository.saveAndFlush(locked);
                holder[0] = worker.submit(() -> {
                    try {
                        return action.call();
                    } catch (Exception exception) {
                        throw new IllegalStateException(exception);
                    }
                });
                awaitTaskRowLockWait();
            });
            return holder[0].get(15, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }
    }

    private void awaitTaskRowLockWait() {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (System.nanoTime() < deadline) {
            // Any other session in this dedicated test database blocked on a
            // lock is our worker waiting for the task row held by this
            // transaction. (The query text is not filtered: Hibernate's
            // generated FOR UPDATE text may use quoted aliases.)
            Long waiting = jdbcTemplate.queryForObject(
                    "select count(*) from pg_stat_activity where datname = current_database() "
                            + "and wait_event_type = 'Lock' and pid <> pg_backend_pid()",
                    Long.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            try {
                Thread.sleep(20L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for task row lock waiter", exception);
            }
        }
        throw new AssertionError("timed out waiting for a session blocked on the sched_task_definition row lock");
    }

    private TaskDefinitionEntity saveTask(String code) {
        TaskDefinitionEntity task = new TaskDefinitionEntity(
                code,
                "Lock " + code,
                "demo.echo",
                "0 15 10 1 1 ? 2099",
                "Asia/Shanghai",
                "{}",
                true,
                null,
                3,
                0,
                ConcurrencyPolicy.DISALLOW,
                MisfirePolicy.DO_NOTHING);
        taskRepository.saveAndFlush(task);
        createdCodes.add(code);
        return task;
    }

    private TaskRunEntity saveQueuedRetry(TaskDefinitionEntity task, String taskCode) {
        TaskRunEntity run = new TaskRunEntity(
                UUID.randomUUID(),
                task.getId(),
                taskCode,
                TriggerType.MANUAL,
                TaskStatus.QUEUED,
                1,
                "lock-retry-" + UUID.randomUUID(),
                null);
        run.setStartedAt(Instant.now().minusSeconds(5));
        return runRepository.saveAndFlush(run);
    }
}
