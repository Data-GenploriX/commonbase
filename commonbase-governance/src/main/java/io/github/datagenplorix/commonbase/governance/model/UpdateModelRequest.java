package io.github.datagenplorix.commonbase.governance.model;

import com.fasterxml.jackson.annotation.JsonSetter;

/**
 * Request body for {@code PUT /api/v1/governance/models/{id}}.
 *
 * <p>{@code code} and {@code assetType} are immutable and therefore not part
 * of this request; unknown JSON properties are ignored.</p>
 *
 * <p>For {@code name}, {@code description}, {@code enabled} and
 * {@code definitionSql}, an omitted or {@code null} value keeps the stored
 * value, while a blank {@code description}/{@code definitionSql} clears it.
 * For the wide-table target fields the property presence is tracked: omitting
 * {@code targetSourceId}/{@code targetTableName} keeps the stored value, while
 * an explicit JSON {@code null} (or a blank {@code targetTableName}) clears
 * it. A wide table can therefore drop its future target with
 * {@code {"targetSourceId": null, "targetTableName": null}}.</p>
 *
 * <p>Phase 7 adds two more presence-tracked fields:
 * {@code executionSourceId} (LOGICAL_MODEL execution binding) and
 * {@code targetSchemaName} (WIDE_TABLE target schema). Omitting them keeps
 * the stored value; an explicit JSON {@code null} clears it. Non-null
 * {@code executionSourceId} is rejected for WIDE_TABLE and non-null target
 * fields are rejected for LOGICAL_MODEL (explicit nulls stay no-ops for
 * backwards compatibility with Phase 6 clients). The materialized-asset
 * fields are read-only and never accepted from a request.</p>
 */
public class UpdateModelRequest {

    private String name;
    private String description;
    private Boolean enabled;
    private String definitionSql;
    private Long targetSourceId;
    private String targetTableName;
    private Long executionSourceId;
    private String targetSchemaName;
    private boolean targetSourceIdPresent;
    private boolean targetTableNamePresent;
    private boolean executionSourceIdPresent;
    private boolean targetSchemaNamePresent;

    public String name() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String description() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public Boolean enabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
    }

    public String definitionSql() {
        return definitionSql;
    }

    public void setDefinitionSql(String definitionSql) {
        this.definitionSql = definitionSql;
    }

    public Long targetSourceId() {
        return targetSourceId;
    }

    public boolean targetSourceIdPresent() {
        return targetSourceIdPresent;
    }

    @JsonSetter("targetSourceId")
    public void setTargetSourceId(Long targetSourceId) {
        this.targetSourceId = targetSourceId;
        this.targetSourceIdPresent = true;
    }

    public String targetTableName() {
        return targetTableName;
    }

    public boolean targetTableNamePresent() {
        return targetTableNamePresent;
    }

    @JsonSetter("targetTableName")
    public void setTargetTableName(String targetTableName) {
        this.targetTableName = targetTableName;
        this.targetTableNamePresent = true;
    }

    public Long executionSourceId() {
        return executionSourceId;
    }

    public boolean executionSourceIdPresent() {
        return executionSourceIdPresent;
    }

    @JsonSetter("executionSourceId")
    public void setExecutionSourceId(Long executionSourceId) {
        this.executionSourceId = executionSourceId;
        this.executionSourceIdPresent = true;
    }

    public String targetSchemaName() {
        return targetSchemaName;
    }

    public boolean targetSchemaNamePresent() {
        return targetSchemaNamePresent;
    }

    @JsonSetter("targetSchemaName")
    public void setTargetSchemaName(String targetSchemaName) {
        this.targetSchemaName = targetSchemaName;
        this.targetSchemaNamePresent = true;
    }
}
