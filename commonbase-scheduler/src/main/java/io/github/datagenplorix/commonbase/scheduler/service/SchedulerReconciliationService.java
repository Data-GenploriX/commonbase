package io.github.datagenplorix.commonbase.scheduler.service;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.mapper.TaskModelMapper;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;

/**
 * Periodically reconciles persisted task definitions with the scheduler
 * backend. This repairs drift such as an enabled definition that is not
 * scheduled (for example because a post-commit schedule call failed) and
 * removes orphan triggers of disabled/deleted tasks.
 *
 * <p>The interval is configurable through
 * {@code commonbase.scheduler.reconcile-interval-ms} (default 30s). Single
 * task failures are logged by the backend and never abort the remaining
 * tasks.</p>
 */
@Service
public class SchedulerReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(SchedulerReconciliationService.class);

    private final TaskDefinitionRepository repository;
    private final SchedulerBackend schedulerBackend;
    private final TaskModelMapper mapper;
    private final ScheduleMutationLock scheduleMutationLock;

    public SchedulerReconciliationService(
            TaskDefinitionRepository repository,
            SchedulerBackend schedulerBackend,
            TaskModelMapper mapper,
            ScheduleMutationLock scheduleMutationLock) {
        this.repository = repository;
        this.schedulerBackend = schedulerBackend;
        this.mapper = mapper;
        this.scheduleMutationLock = scheduleMutationLock;
    }

    @Scheduled(
            fixedDelayString = "${commonbase.scheduler.reconcile-interval-ms:30000}",
            initialDelayString = "${commonbase.scheduler.reconcile-initial-delay-ms:30000}")
    public void scheduledReconcile() {
        reconcile();
    }

    /**
     * Runs one reconciliation pass. Failures are logged and swallowed so a
     * scheduler outage never breaks the application or the next periodic pass.
     */
    public void reconcile() {
        scheduleMutationLock.run(() -> {
            try {
                List<TaskDefinition> definitions = repository.findAll(Sort.by(Sort.Direction.ASC, "id"))
                        .stream()
                        .map(mapper::toDefinition)
                        .toList();
                schedulerBackend.reconcile(definitions);
                log.debug("Scheduler reconciliation finished: {} task definitions, backend={}",
                        definitions.size(), schedulerBackend.name());
            } catch (RuntimeException exception) {
                log.error("Scheduler reconciliation failed; the next periodic pass will retry", exception);
            }
        });
    }
}
