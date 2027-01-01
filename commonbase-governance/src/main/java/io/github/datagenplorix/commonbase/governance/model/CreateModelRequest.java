package io.github.datagenplorix.commonbase.governance.model;

import java.util.List;

/**
 * Request body for {@code POST /api/v1/governance/models}.
 */
public record CreateModelRequest(
        String code,
        String name,
        String assetType,
        String description,
        Boolean enabled,
        String definitionSql,
        Long targetSourceId,
        String targetTableName,
        Long executionSourceId,
        String targetSchemaName,
        List<ModelFieldRequest> fields) {
}
