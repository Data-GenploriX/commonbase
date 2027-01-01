package io.github.datagenplorix.commonbase.scheduler.service;

import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.scheduler.api.SchedulerBackend;
import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.mapper.TaskModelMapper;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionRepository;
import io.github.datagenplorix.commonbase.scheduler.web.TaskRunView;
import io.github.datagenplorix.commonbase.scheduler.web.TriggerTaskRequest;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * Manual trigger endpoint logic. Intentionally not transactional: the
 * coordinator commits the run row before the asynchronous attempt starts and
 * the audit entry is written through the audit service afterwards.
 */
@Service
public class TaskTriggerService {

    static final String AUDIT_TRIGGER = "SCHEDULER_TASK_TRIGGER";

    private final TaskDefinitionRepository repository;
    private final SchedulerBackend schedulerBackend;
    private final TaskModelMapper mapper;
    private final AuditService auditService;

    public TaskTriggerService(
            TaskDefinitionRepository repository,
            SchedulerBackend schedulerBackend,
            TaskModelMapper mapper,
            AuditService auditService) {
        this.repository = repository;
        this.schedulerBackend = schedulerBackend;
        this.mapper = mapper;
        this.auditService = auditService;
    }

    public TaskRunView trigger(long id, TriggerTaskRequest request, AuditContext context) {
        TaskDefinitionEntity entity = repository.findById(id)
                .orElseThrow(() -> new NotFoundException("task not found: " + id));
        TaskDefinition definition = mapper.toDefinition(entity);
        if (!definition.enabled()) {
            throw new ConflictException("task is disabled: " + definition.code());
        }
        String idempotencyKey = request == null ? null : request.idempotencyKey();
        TaskRun run = schedulerBackend.triggerNow(definition, idempotencyKey);
        String actor = context == null || context.actor() == null || context.actor().isBlank()
                ? "system"
                : context.actor();
        auditService.record(new AuditEvent(
                actor,
                AUDIT_TRIGGER,
                TaskDefinitionService.AUDIT_RESOURCE_TYPE,
                definition.code(),
                AuditResult.SUCCESS,
                context == null ? null : context.requestId(),
                context == null ? null : context.ip(),
                "runId=" + run.runId() + "; triggerType=MANUAL"));
        return TaskRunView.from(run);
    }
}
