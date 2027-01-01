package io.github.datagenplorix.commonbase.analytics.cube;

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
 * One cube measure ({@code ana_cube_measure}): a named dataset field with a
 * whitelisted aggregation ({@code SUM}/{@code COUNT}/{@code AVG}/{@code MIN}/
 * {@code MAX}). The UUID is stable across cube updates.
 */
@Entity
@Table(name = "ana_cube_measure")
public class CubeMeasure implements Persistable<UUID> {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "cube_id", nullable = false, updatable = false)
    private UUID cubeId;

    @Column(name = "field_id", nullable = false)
    private UUID fieldId;

    @Column(name = "name", nullable = false, length = 256)
    private String name;

    @Column(name = "aggregation", nullable = false, length = 16)
    private String aggregation;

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

    protected CubeMeasure() {
    }

    public CubeMeasure(
            UUID id,
            UUID cubeId,
            UUID fieldId,
            String name,
            String aggregation,
            String description,
            int ordinalPosition) {
        this.id = id;
        this.cubeId = cubeId;
        this.fieldId = fieldId;
        this.name = name;
        this.aggregation = aggregation;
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

    public UUID getCubeId() {
        return cubeId;
    }

    public UUID getFieldId() {
        return fieldId;
    }

    public void setFieldId(UUID fieldId) {
        this.fieldId = fieldId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getAggregation() {
        return aggregation;
    }

    public void setAggregation(String aggregation) {
        this.aggregation = aggregation;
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
