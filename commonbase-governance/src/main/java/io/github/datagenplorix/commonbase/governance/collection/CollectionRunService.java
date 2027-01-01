package io.github.datagenplorix.commonbase.governance.collection;

import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.scheduler.api.ManualTaskRequest;
import io.github.datagenplorix.commonbase.scheduler.api.ManualTaskService;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Collection run trigger and history. The trigger goes through
 * {@link ManualTaskService} with a stable manual-only task code
 * ({@code gov.collection.<collectionId>}) and handler
 * {@code governance.collection-run}; the handler writes the same
 * {@code gov_collection_run} row identified by the scheduler run id.
 *
 * <p>The trigger method is intentionally not transactional: scheduler run
 * creation must commit before the async handler picks the run up, then the
 * QUEUED row is ensured in a separate statement.</p>
 *
 * <p>Every manual collection run is created with a finite task timeout
 * ({@value #DEFAULT_TASK_TIMEOUT_SECONDS}s by default), so the scheduler
 * interrupts a stuck run and the collection copy also derives its query/login
 * timeouts from it.</p>
 */
@Service
public class CollectionRunService {

    static final String TASK_CODE_PREFIX = "gov.collection.";
    static final int DEFAULT_TASK_TIMEOUT_SECONDS = 3600;
    private static final Logger log = LoggerFactory.getLogger(CollectionRunService.class);
    private static final int MAX_NAME_LENGTH = 128;
    private static final int MAX_ACTOR_LENGTH = 64;
    private static final int MAX_DETAIL_LENGTH = 1024;

    private final CollectionRepository repository;
    private final CollectionRunRepository runRepository;
    private final ManualTaskService manualTaskService;
    private final AuditService auditService;

    public CollectionRunService(
            CollectionRepository repository,
            CollectionRunRepository runRepository,
            ManualTaskService manualTaskService,
            AuditService auditService) {
        this.repository = repository;
        this.runRepository = runRepository;
        this.manualTaskService = manualTaskService;
        this.auditService = auditService;
    }

    public CollectionRunView trigger(UUID collectionId, AuditContext context) {
        String actor = actor(context);
        try {
            CollectionRepository.CollectionRow collection = repository.findById(collectionId)
                    .orElseThrow(() -> new NotFoundException("collection not found: " + collectionId));
            if (!collection.enabled()) {
                throw new ConflictException("collection is disabled: " + collectionId);
            }
            String taskCode = taskCode(collectionId);
            TaskRun run = manualTaskService.trigger(
                    new ManualTaskRequest(
                            taskCode,
                            truncate("collection " + collection.code(), MAX_NAME_LENGTH),
                            CollectionTaskHandler.TYPE,
                            Map.of("collectionId", collectionId.toString()),
                            DEFAULT_TASK_TIMEOUT_SECONDS),
                    actor);
            runRepository.ensureQueued(
                    run.runId(),
                    collectionId,
                    taskCode,
                    toOperationStatus(run.status()),
                    run.startedAt(),
                    run.finishedAt(),
                    actor);
            auditService.record(context.success(
                    "GOV_COLLECTION_RUN",
                    "collection",
                    collectionId.toString(),
                    truncate("runId=" + run.runId() + "; taskCode=" + taskCode + "; trigger=MANUAL",
                            MAX_DETAIL_LENGTH)));
            return runRepository.find(run.runId())
                    .orElseThrow(() -> new NotFoundException("collection run not found: " + run.runId()));
        } catch (ConflictException exception) {
            // Refused triggers (disabled collection, active run conflict) are
            // audited with a stable reason code only; raw messages are never
            // copied into the audit detail and audit failure cannot mask the 409.
            recordTriggerFailureAudit(context, actor, collectionId, exception);
            throw exception;
        }
    }

    private void recordTriggerFailureAudit(
            AuditContext context, String actor, UUID collectionId, ConflictException exception) {
        String message = exception.getMessage() == null ? "" : exception.getMessage();
        String reason;
        if (message.contains("disabled")) {
            reason = "collection_disabled";
        } else if (message.contains("active") || message.contains("running")
                || message.contains("QUEUED") || message.contains("RUNNING")) {
            reason = "active_run";
        } else {
            reason = "trigger_conflict";
        }
        try {
            auditService.record(new AuditEvent(
                    actor,
                    "GOV_COLLECTION_RUN",
                    "collection",
                    collectionId.toString(),
                    AuditResult.FAILED,
                    context == null ? null : context.requestId(),
                    context == null ? null : context.ip(),
                    "stage=trigger; status=FAILED; reason=" + reason
                            + "; collectionId=" + collectionId));
        } catch (RuntimeException auditError) {
            log.warn("Failed to record refused collection trigger audit for {}: {}",
                    collectionId, auditError.getClass().getSimpleName());
        }
    }

    public PageResult<CollectionRunView> listRuns(UUID collectionId, int page, int size) {
        PageResult.requireValidPage(page, size);
        if (repository.findById(collectionId).isEmpty()) {
            throw new NotFoundException("collection not found: " + collectionId);
        }
        long total = runRepository.countByCollection(collectionId);
        long offset = (long) (page - 1) * size;
        return new PageResult<>(
                runRepository.findPageByCollection(collectionId, size, offset), total, page, size);
    }

    public static String taskCode(UUID collectionId) {
        return TASK_CODE_PREFIX + collectionId;
    }

    static String toOperationStatus(TaskStatus status) {
        if (status == null) {
            return "QUEUED";
        }
        return switch (status) {
            case QUEUED -> "QUEUED";
            case RUNNING -> "RUNNING";
            case SUCCEEDED -> "SUCCEEDED";
            case FAILED -> "FAILED";
            case CANCELED -> "CANCELLED";
        };
    }

    private static String actor(AuditContext context) {
        String actor = context == null || context.actor() == null || context.actor().isBlank()
                ? "system"
                : context.actor().trim();
        return actor.length() <= MAX_ACTOR_LENGTH ? actor : actor.substring(0, MAX_ACTOR_LENGTH);
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
