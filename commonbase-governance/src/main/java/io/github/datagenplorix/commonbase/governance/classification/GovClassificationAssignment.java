package io.github.datagenplorix.commonbase.governance.classification;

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
 * Assignment of a classification to an asset or column mapped to
 * {@code gov_classification_assignment}.
 */
@Entity
@Table(name = "gov_classification_assignment")
public class GovClassificationAssignment {

    public static final String TARGET_ASSET = "ASSET";
    public static final String TARGET_COLUMN = "COLUMN";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "target_type", nullable = false, length = 16)
    private String targetType;

    @Column(name = "target_id", nullable = false)
    private UUID targetId;

    @Column(name = "classification_id", nullable = false)
    private Long classificationId;

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected GovClassificationAssignment() {
    }

    public GovClassificationAssignment(
            String targetType, UUID targetId, Long classificationId, String createdBy, Instant createdAt) {
        this.targetType = targetType;
        this.targetId = targetId;
        this.classificationId = classificationId;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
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

    public String getTargetType() {
        return targetType;
    }

    public UUID getTargetId() {
        return targetId;
    }

    public Long getClassificationId() {
        return classificationId;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
