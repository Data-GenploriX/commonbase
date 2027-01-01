package io.github.datagenplorix.commonbase.governance.metadata;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

/**
 * One metadata synchronization attempt mapped to {@code gov_metadata_sync_run}.
 * A RUNNING row is inserted before the source is read, so failed syncs are
 * always recorded and visible through the sync-runs API.
 */
@Entity
@Table(name = "gov_metadata_sync_run")
public class GovMetadataSyncRun {

    public static final String RUNNING = "RUNNING";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "source_id", nullable = false)
    private Long sourceId;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "requested_schemas", columnDefinition = "text")
    private String requestedSchemas;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "table_count", nullable = false)
    private int tableCount;

    @Column(name = "column_count", nullable = false)
    private int columnCount;

    @Column(name = "error_message", length = 2048)
    private String errorMessage;

    @Column(name = "requested_by", length = 64)
    private String requestedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected GovMetadataSyncRun() {
    }

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public void markSucceeded(Instant finishedAt, int tableCount, int columnCount) {
        this.status = SUCCEEDED;
        this.finishedAt = finishedAt;
        this.tableCount = tableCount;
        this.columnCount = columnCount;
        this.errorMessage = null;
    }

    public void markFailed(Instant finishedAt, String errorMessage) {
        this.status = FAILED;
        this.finishedAt = finishedAt;
        this.errorMessage = errorMessage;
    }

    public Long getId() {
        return id;
    }

    public Long getSourceId() {
        return sourceId;
    }

    public void setSourceId(Long sourceId) {
        this.sourceId = sourceId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getRequestedSchemas() {
        return requestedSchemas;
    }

    public void setRequestedSchemas(String requestedSchemas) {
        this.requestedSchemas = requestedSchemas;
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

    public int getTableCount() {
        return tableCount;
    }

    public int getColumnCount() {
        return columnCount;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public String getRequestedBy() {
        return requestedBy;
    }

    public void setRequestedBy(String requestedBy) {
        this.requestedBy = requestedBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
