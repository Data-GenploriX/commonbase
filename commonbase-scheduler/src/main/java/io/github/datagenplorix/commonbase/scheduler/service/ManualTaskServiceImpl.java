package io.github.datagenplorix.commonbase.scheduler.service;

import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.ManualTaskRequest;
import io.github.datagenplorix.commonbase.scheduler.api.ManualTaskService;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunCoordinator;
import io.github.datagenplorix.commonbase.scheduler.handler.TaskHandlerRegistry;
import io.github.datagenplorix.commonbase.scheduler.mapper.TaskModelMapper;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;

/**
 * Default {@link ManualTaskService} implementation used by business modules
 * (governance) to run immediately without depending on Quartz or scheduler
 * internals.
 *
 * <p>One manual-only definition (null cron, enabled) is created and reused per
 * {@code taskCode}. Reuse validates that the handler type matches, the task is
 * enabled and the definition is manual-only, then creates a normal MANUAL run
 * through the scheduler run coordinator (the same idempotency/concurrency/run
 * record path as the REST trigger). Only manual-only definitions are reusable:
 * a task code that already belongs to a cron-scheduled task is rejected with a
 * conflict instead of silently running it with parameters the caller did not
 * configure.</p>
 *
 * <p>A manual-only definition is considered owned by the calling module: when
 * the request carries a different name, params or timeout the definition is
 * updated so the run reflects the latest request. The update, the active-run
 * conflict checks and the run insertion all happen in <strong>one</strong>
 * transaction under the task row lock (and the coordinator's per-task lock):
 * if the trigger conflicts (for example DISALLOW with an active run) or fails
 * for any reason, the transaction rolls back and the definition is left
 * exactly as it was, with no update audit. On success the run's frozen
 * definition snapshot is built from the updated definition. A definition that
 * already has a cron expression is managed by the scheduler task page and is
 * never modified or triggered here.</p>
 */
@Service
public class ManualTaskServiceImpl implements ManualTaskService {

    private static final Logger log = LoggerFactory.getLogger(ManualTaskServiceImpl.class);

    static final String AUDIT_TRIGGER = "SCHEDULER_TASK_TRIGGER";
    private static final int DEFAULT_RETRY_MAX_ATTEMPTS = 1;
    private static final int DEFAULT_RETRY_BACKOFF_SECONDS = 60;
    private static final EnumSet<TaskStatus> ACTIVE_STATUSES =
            EnumSet.of(TaskStatus.QUEUED, TaskStatus.RUNNING);

    private final TaskDefinitionRepository repository;
    private final TaskRunRepository runRepository;
    private final TaskHandlerRegistry handlerRegistry;
    private final TaskRunCoordinator runCoordinator;
    private final TaskModelMapper mapper;
    private final AuditService auditService;
    private final TransactionTemplate transactionTemplate;

    public ManualTaskServiceImpl(
            TaskDefinitionRepository repository,
            TaskRunRepository runRepository,
            TaskHandlerRegistry handlerRegistry,
            TaskRunCoordinator runCoordinator,
            TaskModelMapper mapper,
            AuditService auditService,
            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.runRepository = runRepository;
        this.handlerRegistry = handlerRegistry;
        this.runCoordinator = runCoordinator;
        this.mapper = mapper;
        this.auditService = auditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public TaskRun trigger(ManualTaskRequest request, String actor) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String cleanActor = normalizeActor(actor);
        String taskCode = request.taskCode().trim();
        String name = request.name().trim();
        String handlerType = request.handlerType().trim();
        if (handlerRegistry.find(handlerType).isEmpty()) {
            throw new BadRequestException("unknown handlerType: " + handlerType);
        }
        String paramsJson = writeParams(request);
        TaskRun run = createAndTrigger(taskCode, name, handlerType, paramsJson,
                request.timeoutSeconds(), cleanActor);
        auditService.record(new AuditEvent(
                cleanActor,
                AUDIT_TRIGGER,
                TaskDefinitionService.AUDIT_RESOURCE_TYPE,
                taskCode,
                AuditResult.SUCCESS,
                null,
                null,
                "runId=" + run.runId() + "; triggerType=MANUAL; handlerType=" + handlerType));
        return run;
    }

    private TaskRun createAndTrigger(
            String taskCode,
            String name,
            String handlerType,
            String paramsJson,
            Integer timeoutSeconds,
            String actor) {
        try {
            return runCoordinator.triggerManual(taskCode, null, idempotencyKey ->
                    transactionTemplate.execute(status -> createOrUpdateDefinitionAndRun(
                            taskCode, name, handlerType, paramsJson, timeoutSeconds, actor, idempotencyKey)));
        } catch (DataIntegrityViolationException exception) {
            // Another process may have created the same task code between our
            // row-lock lookup and insert (the in-JVM coordinator lock already
            // serializes this node). The failed transaction rolled back
            // completely, so retry once as the existing-definition path.
            log.debug("Manual task {} was created concurrently; retrying trigger as existing definition", taskCode);
            try {
                return runCoordinator.triggerManual(taskCode, null, idempotencyKey ->
                        transactionTemplate.execute(status -> createOrUpdateDefinitionAndRun(
                                taskCode, name, handlerType, paramsJson, timeoutSeconds, actor, idempotencyKey)));
            } catch (DataIntegrityViolationException retryException) {
                throw new ConflictException("manual task definition could not be created: " + taskCode);
            }
        }
    }

    /**
     * Locks the task row and atomically validates, updates/creates the
     * manual-only definition, records the matching create/update audit and
     * inserts the QUEUED run with a snapshot of the resulting definition.
     *
     * <p>All validity/conflict checks run before the definition is mutated, so
     * a rejected trigger cannot leave modified name/params/timeout behind. The
     * run row is inserted in the same transaction; if anything fails, the
     * definition change, the audit row and the run all roll back together.</p>
     */
    private TaskRun createOrUpdateDefinitionAndRun(
            String taskCode,
            String name,
            String handlerType,
            String paramsJson,
            Integer timeoutSeconds,
            String actor,
            String idempotencyKey) {
        TaskDefinitionEntity task = repository.findByCodeForUpdate(taskCode).orElse(null);
        if (task != null) {
            requireCompatible(task, taskCode, handlerType);
            if (!isManualOnly(task)) {
                throw cronScheduledConflict(taskCode);
            }
        }
        if (runRepository.existsByIdempotencyKey(idempotencyKey)) {
            throw new ConflictException("idempotencyKey already exists");
        }
        if (task == null) {
            if (runRepository.existsByTaskCodeAndStatusIn(taskCode, ACTIVE_STATUSES)) {
                throw new ConflictException("task already has an active run: " + taskCode);
            }
            TaskDefinitionEntity created = new TaskDefinitionEntity(
                    taskCode,
                    name,
                    handlerType,
                    null,
                    TaskDefinitionService.DEFAULT_TIMEZONE,
                    paramsJson,
                    true,
                    timeoutSeconds,
                    DEFAULT_RETRY_MAX_ATTEMPTS,
                    DEFAULT_RETRY_BACKOFF_SECONDS,
                    ConcurrencyPolicy.DISALLOW,
                    MisfirePolicy.DO_NOTHING);
            created.setCreatedBy(actor);
            created.setUpdatedBy(actor);
            task = repository.saveAndFlush(created);
            auditService.record(new AuditEvent(
                    actor,
                    TaskDefinitionService.AUDIT_CREATE,
                    TaskDefinitionService.AUDIT_RESOURCE_TYPE,
                    taskCode,
                    AuditResult.SUCCESS,
                    null,
                    null,
                    "id=" + task.getId() + "; handlerType=" + handlerType
                            + "; enabled=true; cronExpression=manual-only; source=manual-task"));
        } else {
            if (!concurrencyAllowsNewRun(task)) {
                throw new ConflictException("task already has an active run: " + taskCode);
            }
            Map<String, Object> requestedParams = mapper.parseParams(paramsJson);
            boolean changed = !task.getName().equals(name)
                    || !Objects.equals(task.getTimeoutSeconds(), timeoutSeconds)
                    || !mapper.parseParams(task.getParams()).equals(requestedParams);
            if (changed) {
                task.setName(name);
                task.setParams(paramsJson);
                task.setTimeoutSeconds(timeoutSeconds);
                task.setUpdatedBy(actor);
                task = repository.saveAndFlush(task);
                auditService.record(new AuditEvent(
                        actor,
                        TaskDefinitionService.AUDIT_UPDATE,
                        TaskDefinitionService.AUDIT_RESOURCE_TYPE,
                        taskCode,
                        AuditResult.SUCCESS,
                        null,
                        null,
                        "id=" + task.getId() + "; handlerType=" + handlerType
                                + "; enabled=" + task.isEnabled()
                                + "; cronExpression=manual-only; source=manual-task"));
            }
        }
        TaskRunEntity run = new TaskRunEntity(
                UUID.randomUUID(),
                task.getId(),
                taskCode,
                TriggerType.MANUAL,
                TaskStatus.QUEUED,
                1,
                idempotencyKey,
                null);
        run.setDefinitionSnapshot(mapper.writeRunSnapshot(task));
        runRepository.saveAndFlush(run);
        return mapper.toRun(run);
    }

    private boolean concurrencyAllowsNewRun(TaskDefinitionEntity task) {
        if (task.getConcurrencyPolicy() == ConcurrencyPolicy.ALLOW) {
            return true;
        }
        return !runRepository.existsByTaskCodeAndStatusIn(task.getCode(), ACTIVE_STATUSES);
    }

    private String writeParams(ManualTaskRequest request) {
        try {
            return mapper.writeParams(request.params());
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("params must be a JSON object");
        }
    }

    private static void requireCompatible(TaskDefinitionEntity entity, String taskCode, String handlerType) {
        if (!handlerType.equals(entity.getHandlerType())) {
            throw new ConflictException("task code " + taskCode + " is already used by handlerType "
                    + entity.getHandlerType() + " (requested " + handlerType + ")");
        }
        if (!entity.isEnabled()) {
            throw new ConflictException("task is disabled: " + taskCode);
        }
    }

    private static ConflictException cronScheduledConflict(String taskCode) {
        return new ConflictException("task is cron-scheduled: " + taskCode
                + "; use its own manual trigger or a manual-only task code");
    }

    private static boolean isManualOnly(TaskDefinitionEntity entity) {
        return entity.getCronExpression() == null || entity.getCronExpression().isBlank();
    }

    private static String normalizeActor(String actor) {
        return actor == null || actor.isBlank() ? "system" : actor.trim();
    }
}
