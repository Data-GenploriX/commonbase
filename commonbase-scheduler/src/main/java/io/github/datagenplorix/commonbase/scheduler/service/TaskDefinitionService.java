package io.github.datagenplorix.commonbase.scheduler.service;

import java.text.ParseException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.quartz.CronExpression;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.datagenplorix.commonbase.scheduler.api.ConcurrencyPolicy;
import io.github.datagenplorix.commonbase.scheduler.api.MisfirePolicy;
import io.github.datagenplorix.commonbase.scheduler.api.ScheduleState;
import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunExecutor;
import io.github.datagenplorix.commonbase.scheduler.handler.TaskHandlerRegistry;
import io.github.datagenplorix.commonbase.scheduler.mapper.TaskModelMapper;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunRepository;
import io.github.datagenplorix.commonbase.scheduler.web.CreateTaskRequest;
import io.github.datagenplorix.commonbase.scheduler.web.HandlerListResponse;
import io.github.datagenplorix.commonbase.scheduler.web.HandlerView;
import io.github.datagenplorix.commonbase.scheduler.web.TaskDefinitionView;
import io.github.datagenplorix.commonbase.scheduler.web.UpdateTaskRequest;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Task definition management: validation, persistence, scheduling through the
 * {@link SchedulerBackend}, and audit recording.
 */
@Service
public class TaskDefinitionService {

    private static final Logger log = LoggerFactory.getLogger(TaskDefinitionService.class);

    static final String DEFAULT_TIMEZONE = "Asia/Shanghai";
    /**
     * Quartz stores the cron expression in {@code QRTZ_CRON_TRIGGERS.CRON_EXPRESSION
     * VARCHAR(120)} (V4). Reject longer expressions before the definition is
     * committed or an old trigger is replaced, so a valid-to-Quartz but
     * too-long expression can never leave the task and its trigger out of sync.
     */
    static final int MAX_CRON_LENGTH = 120;
    static final String AUDIT_RESOURCE_TYPE = "scheduler_task";
    static final String AUDIT_CREATE = "SCHEDULER_TASK_CREATE";
    static final String AUDIT_UPDATE = "SCHEDULER_TASK_UPDATE";
    static final String AUDIT_DELETE = "SCHEDULER_TASK_DELETE";
    static final String AUDIT_PAUSE = "SCHEDULER_TASK_PAUSE";
    static final String AUDIT_RESUME = "SCHEDULER_TASK_RESUME";

    private static final java.util.Set<TaskStatus> ACTIVE_STATUSES =
            java.util.EnumSet.of(TaskStatus.QUEUED, TaskStatus.RUNNING);

    private final TaskDefinitionRepository repository;
    private final TaskRunRepository runRepository;
    private final SchedulerBackend schedulerBackend;
    private final TaskHandlerRegistry handlerRegistry;
    private final TaskRunExecutor runExecutor;
    private final TaskModelMapper mapper;
    private final AuditService auditService;
    private final ScheduleMutationLock scheduleMutationLock;
    private final TransactionTemplate transactionTemplate;

    public TaskDefinitionService(
            TaskDefinitionRepository repository,
            TaskRunRepository runRepository,
            SchedulerBackend schedulerBackend,
            TaskHandlerRegistry handlerRegistry,
            TaskRunExecutor runExecutor,
            TaskModelMapper mapper,
            AuditService auditService,
            ScheduleMutationLock scheduleMutationLock,
            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.runRepository = runRepository;
        this.schedulerBackend = schedulerBackend;
        this.handlerRegistry = handlerRegistry;
        this.runExecutor = runExecutor;
        this.mapper = mapper;
        this.auditService = auditService;
        this.scheduleMutationLock = scheduleMutationLock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Transactional(readOnly = true)
    public PageResult<TaskDefinitionView> list(String keyword, int page, int size) {
        PageResult.requireValidPage(page, size);
        String filter = keyword == null ? null : keyword.trim();
        Pageable pageable = PageRequest.of(page - 1, size, Sort.by(Sort.Direction.DESC, "id"));
        Page<TaskDefinitionEntity> result = filter == null || filter.isEmpty()
                ? repository.findAll(pageable)
                : repository.search(filter, pageable);
        List<TaskDefinitionView> items = result.getContent().stream().map(this::toView).toList();
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    @Transactional(readOnly = true)
    public TaskDefinitionView get(long id) {
        return toView(find(id));
    }

    public HandlerListResponse listHandlers() {
        List<HandlerView> items = handlerRegistry.all().stream()
                .map(handler -> new HandlerView(handler.type(), handler.description()))
                .toList();
        return new HandlerListResponse(items);
    }

    public TaskDefinitionView create(CreateTaskRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        String code = requireText(request.code(), "code", 128);
        NormalizedTask normalized = normalize(
                request.name(),
                request.handlerType(),
                request.cronExpression(),
                request.timezone(),
                request.params(),
                request.enabled(),
                request.timeoutSeconds(),
                request.retryMaxAttempts(),
                request.retryBackoffSeconds(),
                request.concurrencyPolicy(),
                request.misfirePolicy());
        TaskDefinition definition = toDefinition(code, normalized);
        TaskDefinitionEntity saved = transactionTemplate.execute(status -> {
            if (repository.existsByCode(code)) {
                throw new ConflictException("task code already exists: " + code);
            }
            TaskDefinitionEntity entity = new TaskDefinitionEntity(
                    code,
                    definition.name(),
                    definition.handlerType(),
                    definition.cronExpression(),
                    definition.timezone(),
                    normalized.paramsJson(),
                    definition.enabled(),
                    definition.timeoutSeconds(),
                    definition.retryMaxAttempts(),
                    definition.retryBackoffSeconds(),
                    definition.concurrencyPolicy(),
                    definition.misfirePolicy());
            entity.setCreatedBy(actor(context));
            entity.setUpdatedBy(actor(context));
            TaskDefinitionEntity persisted = repository.saveAndFlush(entity);
            recordAudit(context, AUDIT_CREATE, code,
                    "id=" + persisted.getId() + "; handlerType=" + definition.handlerType()
                            + "; enabled=" + definition.enabled());
            return persisted;
        });
        applyCurrentScheduleAfterCommit(code);
        return toView(saved);
    }

    public TaskDefinitionView update(long id, UpdateTaskRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        NormalizedTask normalized = normalize(
                request.name(),
                request.handlerType(),
                request.cronExpression(),
                request.timezone(),
                request.params(),
                request.enabled(),
                request.timeoutSeconds(),
                request.retryMaxAttempts(),
                request.retryBackoffSeconds(),
                request.concurrencyPolicy(),
                request.misfirePolicy());
        TaskDefinitionEntity saved = transactionTemplate.execute(status -> {
            TaskDefinitionEntity entity = find(id);
            TaskDefinition definition = toDefinition(entity.getCode(), normalized);
            entity.setName(definition.name());
            entity.setHandlerType(definition.handlerType());
            entity.setCronExpression(definition.cronExpression());
            entity.setTimezone(definition.timezone());
            entity.setParams(normalized.paramsJson());
            entity.setEnabled(definition.enabled());
            // Keep a persisted pause across ordinary edits (cron, params,
            // handler, retry) while the task stays enabled with a cron
            // schedule. Disabling the task or switching it to manual-only
            // removes the schedule, so there is nothing left to keep paused;
            // re-enabling starts active, matching the pre-M7 behaviour.
            entity.setPaused(entity.isPaused() && definition.enabled() && !definition.isManualOnly());
            entity.setTimeoutSeconds(definition.timeoutSeconds());
            entity.setRetryMaxAttempts(definition.retryMaxAttempts());
            entity.setRetryBackoffSeconds(definition.retryBackoffSeconds());
            entity.setConcurrencyPolicy(definition.concurrencyPolicy());
            entity.setMisfirePolicy(definition.misfirePolicy());
            entity.setUpdatedBy(actor(context));
            TaskDefinitionEntity persisted = repository.saveAndFlush(entity);
            recordAudit(context, AUDIT_UPDATE, definition.code(),
                    "id=" + id + "; handlerType=" + definition.handlerType()
                            + "; enabled=" + definition.enabled()
                            + "; cronExpression=" + describeCron(definition.cronExpression()));
            return persisted;
        });
        applyCurrentScheduleAfterCommit(saved.getCode());
        return toView(saved);
    }

    public void delete(long id, AuditContext context) {
        String code = transactionTemplate.execute(status -> {
            // Lock the task row first, in the same order as manual/cron trigger
            // creation, so a run cannot be created between the active-run check
            // and the delete.
            TaskDefinitionEntity entity = findForUpdate(id);
            String currentCode = entity.getCode();
            if (runRepository.existsByTaskCodeAndStatusIn(currentCode, ACTIVE_STATUSES)) {
                throw new ConflictException("task has active runs: " + currentCode);
            }
            String handlerType = entity.getHandlerType();
            repository.delete(entity);
            repository.flush();
            recordAudit(context, AUDIT_DELETE, currentCode, "id=" + id + "; handlerType=" + handlerType);
            return currentCode;
        });
        // The task row is gone after commit; cancel is best-effort and any
        // orphan trigger is harmless (the run coordinator skips missing tasks)
        // and is removed by periodic reconciliation.
        scheduleMutationLock.run(() -> {
            cancelQuietly(code);
            runExecutor.cancelPendingRetries(code);
        });
    }

    /**
     * Pauses the cron trigger and persists the desired pause state.
     *
     * <p>Only cron firings are suppressed: manual triggers, already queued
     * runs and in-flight retries are intentionally left alone (the same
     * semantics as before M7). The scheduler is updated before the database
     * state; if the database transaction then fails, reconciliation sees the
     * old persisted state and re-aligns the trigger, so the two cannot stay
     * divergent. Scheduling failures keep the previous 409 behaviour and do
     * not persist the pause.</p>
     */
    public TaskDefinitionView pause(long id, AuditContext context) {
        return scheduleMutationLock.call(() -> {
            TaskDefinitionEntity entity = find(id);
            String code = entity.getCode();
            requirePausable(entity, code);
            applyPauseState(entity, true);
            TaskDefinitionEntity saved = persistPausedState(id, code, true, context);
            return toView(saved);
        });
    }

    /**
     * Resumes the cron trigger and persists the desired pause state. See
     * {@link #pause(long, AuditContext)} for the failure ordering.
     */
    public TaskDefinitionView resume(long id, AuditContext context) {
        return scheduleMutationLock.call(() -> {
            TaskDefinitionEntity entity = find(id);
            String code = entity.getCode();
            requirePausable(entity, code);
            applyPauseState(entity, false);
            TaskDefinitionEntity saved = persistPausedState(id, code, false, context);
            return toView(saved);
        });
    }

    /**
     * Applies the desired pause state through the backend in one
     * {@code schedule} call: an existing trigger is paused/resumed in place,
     * and a missing trigger is created in the desired state (paused
     * definitions are paused before the call returns) rather than being
     * created active and paused in a separate step. A task that cannot be
     * scheduled keeps the previous 409 behaviour and the database state is
     * left untouched.
     */
    private void applyPauseState(TaskDefinitionEntity entity, boolean paused) {
        String code = entity.getCode();
        TaskDefinition desired = withPaused(mapper.toDefinition(entity), paused);
        try {
            schedulerBackend.schedule(desired);
        } catch (RuntimeException exception) {
            log.warn("Task {} has no schedule and could not be scheduled for pause/resume", code, exception);
            throw new ConflictException("task is not scheduled: " + code);
        }
        if (schedulerBackend.state(code).isEmpty()) {
            throw new ConflictException("task is not scheduled: " + code);
        }
    }

    private static TaskDefinition withPaused(TaskDefinition definition, boolean paused) {
        return new TaskDefinition(
                definition.code(),
                definition.name(),
                definition.handlerType(),
                definition.cronExpression(),
                definition.timezone(),
                definition.params(),
                definition.enabled(),
                paused,
                definition.timeoutSeconds(),
                definition.retryMaxAttempts(),
                definition.retryBackoffSeconds(),
                definition.concurrencyPolicy(),
                definition.misfirePolicy());
    }

    private static void requirePausable(TaskDefinitionEntity entity, String code) {
        if (!entity.isEnabled()) {
            throw new ConflictException("task is disabled: " + code);
        }
        if (isManualOnly(entity)) {
            throw new ConflictException("task is manual-only and has no schedule: " + code);
        }
    }

    /**
     * Persists the desired pause state and the audit event in one transaction,
     * re-validating the row under a row lock so a concurrent edit cannot leave
     * a stale pause flag behind.
     */
    private TaskDefinitionEntity persistPausedState(
            long id, String code, boolean paused, AuditContext context) {
        return transactionTemplate.execute(status -> {
            TaskDefinitionEntity locked = findForUpdate(id);
            requirePausable(locked, code);
            TaskDefinitionEntity saved = locked;
            if (locked.isPaused() != paused) {
                locked.setPaused(paused);
                locked.setUpdatedBy(actor(context));
                saved = repository.saveAndFlush(locked);
            }
            recordAudit(context, paused ? AUDIT_PAUSE : AUDIT_RESUME, code,
                    "id=" + id + "; paused=" + paused);
            return saved;
        });
    }

    /**
     * Applies the committed task state to the scheduler. Quartz must not be
     * called inside the JPA transaction: Quartz's Spring transaction-aware
     * JobStore would bind its connection to the business transaction and
     * signal the scheduler thread before the trigger rows are visible, which
     * both risks closed-connection failures and makes the scheduler sleep
     * through the fresh trigger. Scheduling after commit ensures the trigger is
     * visible when Quartz wakes the scheduler thread.
     */
    private void applyCurrentScheduleAfterCommit(String taskCode) {
        scheduleMutationLock.run(() -> {
            TaskDefinitionEntity current = repository.findByCode(taskCode).orElse(null);
            if (current == null || !current.isEnabled()) {
                cancelQuietly(taskCode);
                runExecutor.cancelPendingRetries(taskCode);
                return;
            }
            TaskDefinition definition = mapper.toDefinition(current);
            RuntimeException lastFailure = null;
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    schedulerBackend.schedule(definition);
                    return;
                } catch (RuntimeException exception) {
                    lastFailure = exception;
                    log.warn("Failed to apply schedule for task {} after commit (attempt {}/3): {}",
                            taskCode, attempt, exception.getMessage());
                    if (attempt < 3) {
                        sleepBriefly();
                    }
                }
            }
            // The definition is already committed. Never turn a scheduler
            // problem into a 500 for the caller; periodic reconciliation will
            // bring the schedule in line with the committed state.
            log.error("Task {} was committed but its schedule could not be applied; "
                    + "periodic reconciliation will retry", taskCode, lastFailure);
        });
    }

    private void cancelQuietly(String taskCode) {
        RuntimeException lastFailure = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                schedulerBackend.cancel(taskCode);
                return;
            } catch (RuntimeException exception) {
                lastFailure = exception;
                log.warn("Failed to cancel schedule for task {} after commit (attempt {}/3): {}",
                        taskCode, attempt, exception.getMessage());
                if (attempt < 3) {
                    sleepBriefly();
                }
            }
        }
        log.error("Task {} schedule could not be cancelled after commit; "
                + "periodic reconciliation will remove the orphan trigger", taskCode, lastFailure);
    }

    private static void sleepBriefly() {
        try {
            Thread.sleep(100L);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private NormalizedTask normalize(
            String name,
            String handlerType,
            String cronExpression,
            String timezone,
            Map<String, Object> params,
            Boolean enabled,
            Integer timeoutSeconds,
            Integer retryMaxAttempts,
            Integer retryBackoffSeconds,
            ConcurrencyPolicy concurrencyPolicy,
            MisfirePolicy misfirePolicy) {
        String cleanName = requireText(name, "name", 128);
        String cleanHandler = requireText(handlerType, "handlerType", 128);
        if (handlerRegistry.find(cleanHandler).isEmpty()) {
            throw new BadRequestException("unknown handlerType: " + cleanHandler);
        }
        // An absent/blank cron marks a manual-only task: it is persisted with a
        // null cron and never registered as a timer. Only non-blank values are
        // validated as Quartz cron expressions.
        String cleanCron = normalizeCron(cronExpression);
        String cleanTimezone = timezone == null || timezone.isBlank()
                ? DEFAULT_TIMEZONE
                : timezone.trim();
        if (cleanTimezone.length() > 64) {
            throw new BadRequestException("timezone must be at most 64 characters");
        }
        if (!ZoneId.getAvailableZoneIds().contains(cleanTimezone)) {
            throw new BadRequestException("timezone must be a valid IANA time zone id: " + cleanTimezone);
        }
        Map<String, Object> cleanParams = params == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(params);
        String paramsJson;
        try {
            paramsJson = mapper.writeParams(cleanParams);
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("params must be a JSON object");
        }
        if (timeoutSeconds != null && timeoutSeconds <= 0) {
            throw new BadRequestException("timeoutSeconds must be greater than 0");
        }
        int maxAttempts = retryMaxAttempts == null ? 1 : retryMaxAttempts;
        if (maxAttempts < 1) {
            throw new BadRequestException("retryMaxAttempts must be greater than or equal to 1");
        }
        int backoffSeconds = retryBackoffSeconds == null ? 60 : retryBackoffSeconds;
        if (backoffSeconds < 0) {
            throw new BadRequestException("retryBackoffSeconds must be greater than or equal to 0");
        }
        return new NormalizedTask(
                cleanName,
                cleanHandler,
                cleanCron,
                cleanTimezone,
                cleanParams,
                paramsJson,
                enabled == null || enabled,
                timeoutSeconds,
                maxAttempts,
                backoffSeconds,
                concurrencyPolicy == null ? ConcurrencyPolicy.DISALLOW : concurrencyPolicy,
                misfirePolicy == null ? MisfirePolicy.DO_NOTHING : misfirePolicy);
    }

    private static TaskDefinition toDefinition(String code, NormalizedTask normalized) {
        return new TaskDefinition(
                code,
                normalized.name(),
                normalized.handlerType(),
                normalized.cronExpression(),
                normalized.timezone(),
                normalized.params(),
                normalized.enabled(),
                false,
                normalized.timeoutSeconds(),
                normalized.retryMaxAttempts(),
                normalized.retryBackoffSeconds(),
                normalized.concurrencyPolicy(),
                normalized.misfirePolicy());
    }

    private TaskDefinitionEntity find(long id) {
        return repository.findById(id)
                .orElseThrow(() -> new NotFoundException("task not found: " + id));
    }

    private TaskDefinitionEntity findForUpdate(long id) {
        return repository.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("task not found: " + id));
    }

    private TaskDefinitionView toView(TaskDefinitionEntity entity) {
        boolean enabled = entity.isEnabled();
        boolean manualOnly = isManualOnly(entity);
        // The persisted paused column is the desired state; the scheduler state
        // only provides nextFireTime. This keeps GET/list truthful even while a
        // trigger is missing and reconciliation has not rebuilt it yet.
        ScheduleState state = enabled && !manualOnly
                ? schedulerBackend.state(entity.getCode())
                        .orElseGet(() -> ScheduleState.unscheduled(entity.getCode()))
                : ScheduleState.unscheduled(entity.getCode());
        boolean paused = enabled && !manualOnly && entity.isPaused();
        Instant nextFireTime = enabled && !manualOnly && !paused && state.scheduled()
                ? state.nextFireTime()
                : null;
        return new TaskDefinitionView(
                entity.getId(),
                entity.getCode(),
                entity.getName(),
                entity.getHandlerType(),
                entity.getCronExpression(),
                entity.getTimezone(),
                mapper.parseParams(entity.getParams()),
                enabled,
                paused,
                nextFireTime,
                entity.getTimeoutSeconds(),
                entity.getRetryMaxAttempts(),
                entity.getRetryBackoffSeconds(),
                entity.getConcurrencyPolicy(),
                entity.getMisfirePolicy(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    private void recordAudit(AuditContext context, String action, String code, String detail) {
        String actor = context == null || context.actor() == null || context.actor().isBlank()
                ? "system"
                : context.actor();
        auditService.record(new AuditEvent(
                actor,
                action,
                AUDIT_RESOURCE_TYPE,
                code,
                AuditResult.SUCCESS,
                context == null ? null : context.requestId(),
                context == null ? null : context.ip(),
                detail));
    }

    private static String actor(AuditContext context) {
        if (context == null || context.actor() == null || context.actor().isBlank()) {
            return "system";
        }
        return context.actor();
    }

    private static void validateCron(String cronExpression) {
        try {
            new CronExpression(cronExpression);
        } catch (ParseException exception) {
            throw new BadRequestException("invalid cronExpression: " + exception.getMessage());
        }
    }

    private static String normalizeCron(String cronExpression) {
        if (cronExpression == null || cronExpression.isBlank()) {
            return null;
        }
        String trimmed = cronExpression.trim();
        if (trimmed.length() > MAX_CRON_LENGTH) {
            throw new BadRequestException(
                    "cronExpression must be at most " + MAX_CRON_LENGTH + " characters");
        }
        validateCron(trimmed);
        return trimmed;
    }

    private static boolean isManualOnly(TaskDefinitionEntity entity) {
        return entity.getCronExpression() == null || entity.getCronExpression().isBlank();
    }

    private static String describeCron(String cronExpression) {
        return cronExpression == null || cronExpression.isBlank() ? "manual-only" : cronExpression;
    }

    private static String requireText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException(field + " is required");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return trimmed;
    }

    private record NormalizedTask(
            String name,
            String handlerType,
            String cronExpression,
            String timezone,
            Map<String, Object> params,
            String paramsJson,
            boolean enabled,
            Integer timeoutSeconds,
            int retryMaxAttempts,
            int retryBackoffSeconds,
            ConcurrencyPolicy concurrencyPolicy,
            MisfirePolicy misfirePolicy) {
    }

}
