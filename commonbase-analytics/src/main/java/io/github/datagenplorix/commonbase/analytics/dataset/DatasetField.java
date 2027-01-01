package io.github.datagenplorix.commonbase.analytics.dataset;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import org.springframework.data.domain.Persistable;

/**
 * One dataset field ({@code ana_dataset_field}): a direct governance column
 * mapping plus a display alias. Phase 6 deliberately does not support computed
 * expressions; the UUID is stable across field updates.
 */
@Entity
@Table(name = "ana_dataset_field")
public class DatasetField implements Persistable<UUID> {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "dataset_id", nullable = false, updatable = false)
    private UUID datasetId;

    @Column(name = "source_column_id", nullable = false)
    private UUID sourceColumnId;

    @Column(name = "name", nullable = false, length = 256)
    private String name;

    @Column(name = "data_type", length = 128)
    private String dataType;

    @Column(name = "description", length = 1024)
    private String description;

    @Column(name = "ordinal_position", nullable = false)
    private int ordinalPosition;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Transient
    private boolean newEntity = true;

    protected DatasetField() {
    }

    public DatasetField(
            UUID id,
            UUID datasetId,
            UUID sourceColumnId,
            String name,
            String dataType,
            String description,
            int ordinalPosition) {
        this.id = id;
        this.datasetId = datasetId;
        this.sourceColumnId = sourceColumnId;
        this.name = name;
        this.dataType = dataType;
        this.description = description;
        this.ordinalPosition = ordinalPosition;
        this.newEntity = true;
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

    @PostLoad
    @PostPersist
    void markPersisted() {
        newEntity = false;
    }

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return newEntity;
    }

    public UUID getDatasetId() {
        return datasetId;
    }

    public UUID getSourceColumnId() {
        return sourceColumnId;
    }

    public void setSourceColumnId(UUID sourceColumnId) {
        this.sourceColumnId = sourceColumnId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDataType() {
        return dataType;
    }

    public void setDataType(String dataType) {
        this.dataType = dataType;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public int getOrdinalPosition() {
        return ordinalPosition;
    }

    public void setOrdinalPosition(int ordinalPosition) {
        this.ordinalPosition = ordinalPosition;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
