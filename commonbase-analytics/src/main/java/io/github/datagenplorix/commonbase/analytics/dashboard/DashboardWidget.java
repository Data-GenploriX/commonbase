package io.github.datagenplorix.commonbase.analytics.dashboard;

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
 * One dashboard widget ({@code ana_widget}): chart type, cube and selected
 * dimension/measure ids (stored as JSON array text) plus its grid position.
 * The UUID is stable across dashboard updates.
 */
@Entity
@Table(name = "ana_widget")
public class DashboardWidget implements Persistable<UUID> {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "dashboard_id", nullable = false, updatable = false)
    private UUID dashboardId;

    @Column(name = "title", nullable = false, length = 256)
    private String title;

    @Column(name = "chart_type", nullable = false, length = 16)
    private String chartType;

    @Column(name = "cube_id", nullable = false)
    private UUID cubeId;

    @Column(name = "dimension_ids", nullable = false, columnDefinition = "text")
    private String dimensionIds;

    @Column(name = "measure_ids", nullable = false, columnDefinition = "text")
    private String measureIds;

    @Column(name = "position_x", nullable = false)
    private int positionX;

    @Column(name = "position_y", nullable = false)
    private int positionY;

    @Column(name = "width", nullable = false)
    private int width;

    @Column(name = "height", nullable = false)
    private int height;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Transient
    private boolean newEntity = true;

    protected DashboardWidget() {
    }

    public DashboardWidget(
            UUID id,
            UUID dashboardId,
            String title,
            String chartType,
            UUID cubeId,
            String dimensionIds,
            String measureIds,
            int positionX,
            int positionY,
            int width,
            int height) {
        this.id = id;
        this.dashboardId = dashboardId;
        this.title = title;
        this.chartType = chartType;
        this.cubeId = cubeId;
        this.dimensionIds = dimensionIds;
        this.measureIds = measureIds;
        this.positionX = positionX;
        this.positionY = positionY;
        this.width = width;
        this.height = height;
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

    public UUID getDashboardId() {
        return dashboardId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getChartType() {
        return chartType;
    }

    public void setChartType(String chartType) {
        this.chartType = chartType;
    }

    public UUID getCubeId() {
        return cubeId;
    }

    public void setCubeId(UUID cubeId) {
        this.cubeId = cubeId;
    }

    public String getDimensionIds() {
        return dimensionIds;
    }

    public void setDimensionIds(String dimensionIds) {
        this.dimensionIds = dimensionIds;
    }

    public String getMeasureIds() {
        return measureIds;
    }

    public void setMeasureIds(String measureIds) {
        this.measureIds = measureIds;
    }

    public int getPositionX() {
        return positionX;
    }

    public void setPositionX(int positionX) {
        this.positionX = positionX;
    }

    public int getPositionY() {
        return positionY;
    }

    public void setPositionY(int positionY) {
        this.positionY = positionY;
    }

    public int getWidth() {
        return width;
    }

    public void setWidth(int width) {
        this.width = width;
    }

    public int getHeight() {
        return height;
    }

    public void setHeight(int height) {
        this.height = height;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
