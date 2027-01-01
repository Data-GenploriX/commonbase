package io.github.datagenplorix.commonbase.governance.collection;

import java.util.UUID;

/**
 * Create/update body of a collection definition. {@code code} is only
 * accepted on create (on update it must be omitted or unchanged);
 * {@code createTarget} and {@code enabled} keep their stored value on update
 * when omitted.
 */
public record CollectionRequest(
        String code,
        String name,
        String description,
        UUID sourceAssetId,
        Long targetSourceId,
        String targetSchemaName,
        String targetTableName,
        String writeMode,
        Boolean createTarget,
        Boolean enabled) {
}
