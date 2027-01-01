package io.github.datagenplorix.commonbase.scheduler.persistence;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.scheduler.api.TriggerType;

/**
 * Persistent run record mapped to {@code sched_task_run}.
 */
@Entity
@Table(name = "sched_task_run")
public class TaskRunEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    // Set once at creation; ON DELETE SET NULL (V4) clears it when the task is
    // deleted. Never written back by entity updates so a stale entity cannot
    // resurrect a deleted foreign key.
    @Column(name = "task_id", updatable = false)
    private Long taskId;

    @Column(name = "task_code", nullable = false, length = 128)
    private String taskCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 16)
    private TriggerType triggerType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private TaskStatus status;

    @Column(name = "attempt", nullable = false)
    private int attempt;

    @Column(name = "idempotency_key", nullable = false, length = 512)
    private String idempotencyKey;

    @Column(name = "scheduled_fire_time")
    private Instant scheduledFireTime;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "error_message", length = 2048)
    private String errorMessage;

    /**
     * Frozen execution definition captured when the run was created (V12).
     * {@code null} for runs created before this column existed; those fall
     * back to the current task definition.
     */
    @Column(name = "definition_snapshot", columnDefinition = "text")
    private String definitionSnapshot;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected TaskRunEntity() {
    }

    public TaskRunEntity(
            UUID runId,
            Long taskId,
            String taskCode,
            TriggerType triggerType,
            TaskStatus status,
            int attempt,
            String idempotencyKey,
            Instant scheduledFireTime) {
        this.runId = runId;
        this.taskId = taskId;
        this.taskCode = taskCode;
        this.triggerType = triggerType;
        this.status = status;
        this.attempt = attempt;
        this.idempotencyKey = idempotencyKey;
        this.scheduledFireTime = scheduledFireTime;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public UUID getRunId() {
        return runId;
    }

    public Long getTaskId() {
        return taskId;
    }

    public void setTaskId(Long taskId) {
        this.taskId = taskId;
    }

    public String getTaskCode() {
        return taskCode;
    }

    public TriggerType getTriggerType() {
        return triggerType;
    }

    public TaskStatus getStatus() {
        return status;
    }

    public void setStatus(TaskStatus status) {
        this.status = status;
    }

    public int getAttempt() {
        return attempt;
    }

    public void setAttempt(int attempt) {
        this.attempt = attempt;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public Instant getScheduledFireTime() {
        return scheduledFireTime;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(Instant startedAt) {
        this.startedAt = startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public void setFinishedAt(Instant finishedAt) {
        this.finishedAt = finishedAt;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public String getDefinitionSnapshot() {
        return definitionSnapshot;
    }

    public void setDefinitionSnapshot(String definitionSnapshot) {
        this.definitionSnapshot = definitionSnapshot;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
