package io.github.datagenplorix.commonbase.scheduler.persistence;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

/**
 * Persistent run log entry mapped to {@code sched_task_run_log}.
 */
@Entity
@Table(name = "sched_task_run_log")
public class TaskRunLogEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "attempt", nullable = false)
    private int attempt;

    @Column(name = "level", nullable = false, length = 8)
    private String level;

    @Column(name = "message", nullable = false, columnDefinition = "text")
    private String message;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TaskRunLogEntity() {
    }

    public TaskRunLogEntity(UUID runId, int attempt, String level, String message) {
        this.runId = runId;
        this.attempt = attempt;
        this.level = level;
        this.message = message;
    }

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public Long getId() {
        return id;
    }

    public UUID getRunId() {
        return runId;
    }

    public int getAttempt() {
        return attempt;
    }

    public String getLevel() {
        return level;
    }

    public String getMessage() {
        return message;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
