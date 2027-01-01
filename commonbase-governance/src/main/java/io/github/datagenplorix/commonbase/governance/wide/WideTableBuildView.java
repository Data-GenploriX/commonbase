package io.github.datagenplorix.commonbase.governance.wide;

import java.time.Instant;
import java.util.UUID;

/**
 * REST representation of one wide-table materialization build
 * ({@code WideTableBuildView} in docs/architecture/phase-7.md).
 *
 * @param runId           scheduler run UUID; primary key of
 *                        {@code gov_wide_table_build}
 * @param status          QUEUED, RUNNING, SUCCEEDED, FAILED or CANCELLED
 * @param rowsWritten     rows materialized into the target table
 * @param errorMessage    sanitized failure/cancel summary (no credentials,
 *                        no data values)
 * @param createdBy       actor that triggered the build
 */
public record WideTableBuildView(
        UUID runId,
        UUID assetId,
        String taskCode,
        String status,
        Long targetSourceId,
        String targetSchemaName,
        String targetTableName,
        long rowsWritten,
        String errorMessage,
        Instant startedAt,
        Instant finishedAt,
        Instant createdAt,
        String createdBy) {
}
