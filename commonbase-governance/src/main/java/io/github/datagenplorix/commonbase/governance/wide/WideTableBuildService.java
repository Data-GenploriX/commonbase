package io.github.datagenplorix.commonbase.governance.wide;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.governance.lineage.LineageService;
import io.github.datagenplorix.commonbase.governance.metadata.GovMetadataSyncRun;
import io.github.datagenplorix.commonbase.governance.metadata.MetadataSyncRunView;
import io.github.datagenplorix.commonbase.governance.metadata.MetadataSyncService;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnectionResolver;
import io.github.datagenplorix.commonbase.governance.source.DataSourceService;
import io.github.datagenplorix.commonbase.governance.source.DataSourceUnavailableException;
import io.github.datagenplorix.commonbase.governance.source.DataSourceView;
import io.github.datagenplorix.commonbase.governance.wide.WideTableBuildRepository.ModelRow;
import io.github.datagenplorix.commonbase.scheduler.api.ManualTaskRequest;
import io.github.datagenplorix.commonbase.scheduler.api.ManualTaskService;
import io.github.datagenplorix.commonbase.scheduler.api.TaskLogger;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Phase 7 wide-table materialization orchestration.
 *
 * <p>Trigger path ({@code POST /models/{id}/build}): validate the wide table
 * and target, fail fast with 409 when the target table exists but is not
 * associated with this wide table, then trigger the stable manual task
 * {@code gov.wide-table.<assetId>} through {@link ManualTaskService} and record
 * the QUEUED {@code gov_wide_table_build} row. The rest of the work runs in
 * {@link WideTableBuildTaskHandler} via {@link #executeBuild}.</p>
 *
 * <p>Execution path: build the temporary table + switch in
 * {@link WideTableMaterializer}, <strong>persist the SUCCEEDED build row
 * immediately</strong> (the row doubles as the switched-target ownership
 * marker), then refresh the target data source metadata (scoped to the target
 * schema), resolve the physical asset of the target table and write
 * {@code materialized_asset_id}/{@code materialized_at}. Failures and
 * cancellations before the switch finalize the build row and rethrow so the
 * scheduler marks its own run failed; after the switch the build row is already
 * SUCCEEDED, so a crash or a hanging metadata sync can never leave a switched
 * target without an ownership marker (a retry is never rejected with 409).</p>
 *
 * <p>Once the target table has been switched the data build is committed: a
 * failing metadata refresh or materialized-asset lookup finalizes the build row
 * as SUCCEEDED with a retry warning instead of FAILED, and target ownership
 * accepts a table switched by a SUCCEEDED build of the same wide table, so a
 * retry is never rejected as an occupied unknown table. Target database
 * failures are recorded only as a self-generated summary + SQLState code; the
 * driver message is never stored in the build row, audit, log or scheduler
 * error.</p>
 *
 * <p>The manual task is triggered with a finite default timeout
 * ({@link #DEFAULT_BUILD_TIMEOUT_SECONDS} seconds) and the materializer applies
 * that timeout (or the same default when absent) as the JDBC query timeout of
 * every target DDL/DML statement. On application startup, stale QUEUED/RUNNING
 * build rows created before this process are recovered as CANCELLED/FAILED with
 * an explicit interruption message; rows of runs started after startup are left
 * untouched.</p>
 *
 * <p><strong>Durable switch state, recovery and audit (M9).</strong> Before the
 * target switch starts {@code gov_wide_table_build.switch_state} is persisted
 * as {@code PENDING}; the SUCCEEDED marker write also records
 * {@code COMMITTED}/{@code switched_at}. Entry into {@code PENDING} requires
 * the build row to still be RUNNING. On MySQL a successful {@code RENAME TABLE}
 * is final even when a cancellation/timeout arrives during or after it; when
 * the driver reports an error the physical tables decide whether the switch
 * was applied, and an uninspectable outcome keeps {@code PENDING} for startup
 * recovery. Startup recovery inspects the physical target table for PENDING
 * rows and never claims an unknown table; it finalizes a proven switch as
 * SUCCEEDED and marks the rest ABORTED. A SUCCEEDED row whose
 * {@code materialized_asset_id} is still empty is reconciled on startup by
 * looking up (or syncing) the physical asset without rebuilding the data.
 * Successful builds write the wide-table field → materialized physical column
 * lineage edges after the association, and the completion audit is preceded
 * by an immediate {@code stage=switched} audit right after the build row is
 * marked SUCCEEDED. Rejected triggers and startup recovery transitions are
 * audited with stable reason codes only (no driver messages or data values).</p>
 *
 * <p><strong>Deletion/retargeting safety.</strong> Deleting a model or wide
 * table is refused with 409 while it has a QUEUED/RUNNING build row. As a
 * defense in depth for a deletion (or retarget) that bypasses the API, every
 * target ownership check made by the materializer — before the temporary table
 * is built and again immediately before the switch — re-reads the model row
 * and refuses when the wide table no longer exists, is no longer a WIDE_TABLE,
 * or points at another target. The pre-switch refusal is recorded as a failed
 * build/scheduler run and the old target table is left untouched (the
 * PostgreSQL switch transaction rolls the temporary table back).</p>
 */
@Service
public class WideTableBuildService {

    public static final String HANDLER_TYPE = "governance.wide-table-build";
    public static final String TASK_CODE_PREFIX = "gov.wide-table.";
    public static final String AUDIT_ACTION = "GOV_WIDE_TABLE_BUILD";
    /**
     * Finite default timeout (seconds) passed to the manual build task so the
     * scheduler bounds the run and target DDL/DML statements get a query
     * timeout. Operators can lower it in the manual-only task definition; the
     * build module owns that definition and triggers with this default again.
     */
    public static final int DEFAULT_BUILD_TIMEOUT_SECONDS = 3600;

    private static final Logger log = LoggerFactory.getLogger(WideTableBuildService.class);
    private static final int MAX_SQL_LENGTH = 100_000;
    private static final int MAX_ACTOR_LENGTH = 64;
    private static final int MAX_TASK_NAME_LENGTH = 128;
    private static final String AUDIT_RESOURCE_TYPE = "model";
    private static final String RECOVERY_ACTOR = "system:wide-table-recovery";
    private static final String STARTUP_RUNNING_MESSAGE =
            "interrupted: application restarted before the wide-table build completed";
    private static final String STARTUP_QUEUED_MESSAGE =
            "interrupted: application restarted before the wide-table build started";
    private static final String RECOVERED_SWITCH_WARNING =
            "interrupted after target switch; metadata association pending; recovered on startup";
    /** Durable marker written when a build audit event could not be persisted. */
    static final String AUDIT_PENDING_MESSAGE =
            "audit pending: wide-table build audit could not be recorded; see application ERROR log";

    private final WideTableBuildRepository repository;
    private final WideTableMaterializer materializer;
    private final DataSourceService dataSourceService;
    private final DataSourceConnectionResolver connectionResolver;
    private final MetadataSyncService metadataSyncService;
    private final ObjectProvider<ManualTaskService> manualTaskServiceProvider;
    private final AuditService auditService;
    private final LineageService lineageService;
    /** Process-start instant used as the stale-row cutoff for startup recovery. */
    private final Instant processStart = Instant.now();

    public WideTableBuildService(
            WideTableBuildRepository repository,
            WideTableMaterializer materializer,
            DataSourceService dataSourceService,
            DataSourceConnectionResolver connectionResolver,
            MetadataSyncService metadataSyncService,
            ObjectProvider<ManualTaskService> manualTaskServiceProvider,
            AuditService auditService,
            LineageService lineageService) {
        this.repository = repository;
        this.materializer = materializer;
        this.dataSourceService = dataSourceService;
        this.connectionResolver = connectionResolver;
        this.metadataSyncService = metadataSyncService;
        // ObjectProvider breaks the Spring dependency cycle: the task handler
        // registry collects WideTableBuildTaskHandler -> WideTableBuildService,
        // while ManualTaskService depends on the registry. The provider is only
        // dereferenced on the REST trigger path, never during context startup.
        this.manualTaskServiceProvider = manualTaskServiceProvider;
        this.auditService = auditService;
        this.lineageService = lineageService;
    }

    /**
     * Validates the wide table and target, triggers the manual build run and
     * returns the QUEUED build view (or the current row when the async handler
     * already advanced it).
     */
    public WideTableBuildView triggerBuild(UUID assetId, String actor, AuditContext auditContext) {
        String cleanActor = normalizeActor(actor);
        try {
            ModelRow model = requireWideTable(assetId);
            reconcileFailedPendingSwitches(assetId);
            validateModelForBuild(model);
            Target target = resolveTarget(model, null);
            ReadOnlyQueryGuard.requireReadOnlySelect(
                    model.definitionSql(), target.targetType(), MAX_SQL_LENGTH);
            assertTargetOwnership(model, target, null);

            String taskCode = TASK_CODE_PREFIX + assetId;
            String taskName = truncate(
                    model.name() == null || model.name().isBlank() ? model.code() : model.name(),
                    MAX_TASK_NAME_LENGTH);
            TaskRun run = manualTaskServiceProvider.getObject().trigger(
                    new ManualTaskRequest(
                            taskCode,
                            taskName == null || taskName.isBlank() ? "wide-table-build" : taskName,
                            HANDLER_TYPE,
                            Map.of("assetId", assetId.toString()),
                            DEFAULT_BUILD_TIMEOUT_SECONDS),
                    cleanActor);
            repository.insertQueued(
                    run.runId(),
                    assetId,
                    taskCode,
                    model.targetSourceId(),
                    model.targetSchemaName(),
                    model.targetTableName(),
                    cleanActor);
            recordAudit(
                    auditContext,
                    cleanActor,
                    AuditResult.SUCCESS,
                    assetId,
                    "runId=" + run.runId()
                            + "; assetId=" + assetId
                            + "; taskCode=" + taskCode
                            + "; stage=triggered"
                            + "; status=QUEUED"
                            + "; target=" + model.targetSchemaName() + "." + model.targetTableName()
                            + "; targetSourceId=" + model.targetSourceId());
            return repository.findByRunId(run.runId())
                    .orElseThrow(() -> new IllegalStateException(
                            "wide-table build row was not persisted for run " + run.runId()));
        } catch (RuntimeException exception) {
            // Refused/failed trigger attempts are security-relevant (for example an
            // attempt to overwrite an unknown target table or to build a disabled
            // wide table). Record a stable reason code only; never copy the raw
            // exception/driver message into the audit detail.
            recordAudit(
                    auditContext,
                    cleanActor,
                    AuditResult.FAILED,
                    assetId,
                    "stage=trigger; status=FAILED; reason=" + triggerFailureReason(exception)
                            + "; assetId=" + assetId);
            throw exception;
        }
    }

    /** Build history of one wide table, newest first. */
    public PageResult<WideTableBuildView> listBuilds(UUID assetId, int page, int size) {
        PageResult.requireValidPage(page, size);
        ModelRow model = requireWideTable(assetId);
        if (!"WIDE_TABLE".equals(model.assetType())) {
            throw new BadRequestException(
                    "wide-table build history is only available for WIDE_TABLE assets: " + assetId);
        }
        long total = repository.countByAsset(assetId);
        long offset = (long) (page - 1) * size;
        List<WideTableBuildView> items = total == 0
                ? List.of()
                : repository.findByAsset(assetId, size, offset);
        return new PageResult<>(items, total, page, size);
    }

    /**
     * Executes one build run. Called by {@link WideTableBuildTaskHandler}; may
     * be invoked directly by tests. Throws on failure/cancellation so the
     * scheduler records a failed run.
     */
    public void executeBuild(
            UUID runId,
            UUID assetId,
            String taskCode,
            String actor,
            Integer timeoutSeconds,
            BooleanSupplier cancelled,
            BooleanSupplier timedOut,
            TaskLogger taskLogger,
            AuditContext auditContext) {
        if (runId == null || assetId == null) {
            throw new BadRequestException("runId and assetId are required");
        }
        String cleanActor = normalizeActor(actor);
        boolean rowEnsured = false;
        ModelRow model = null;
        try {
            model = repository.findModelAsset(assetId)
                    .orElseThrow(() -> new NotFoundException("model not found: " + assetId));
            repository.ensureRunning(
                    runId,
                    assetId,
                    taskCode,
                    model.targetSourceId(),
                    model.targetSchemaName(),
                    model.targetTableName(),
                    cleanActor);
            rowEnsured = true;
            final ModelRow buildModel = model;
            validateModelForBuild(model);
            Target target = resolveTarget(model, timeoutSeconds);
            String definitionSql = ReadOnlyQueryGuard.requireReadOnlySelect(
                    model.definitionSql(), target.targetType(), MAX_SQL_LENGTH);
            List<WideTableMaterializer.ColumnSpec> columns = model.fields().stream()
                    .filter(WideTableBuildRepository.FieldRow::active)
                    .map(field -> new WideTableMaterializer.ColumnSpec(
                            field.name(), field.description()))
                    .toList();
            WideTableMaterializer.Request request = new WideTableMaterializer.Request(
                    target.source().id(),
                    target.targetType(),
                    target.connection().jdbcUrl(),
                    target.connection().username(),
                    target.connection().password(),
                    model.targetSchemaName(),
                    model.targetTableName(),
                    definitionSql,
                    model.name(),
                    model.description(),
                    columns);
            logInfo(taskLogger, "governance.wide-table-build started runId=" + runId
                    + " assetId=" + assetId + " target=" + model.targetSchemaName()
                    + "." + model.targetTableName() + " targetSourceId=" + target.source().id());
            Runnable beforeSwitch = () -> {
                // Durable switch intent right before the target switch. If the
                // build row is no longer RUNNING (for example a deletion that
                // bypassed the API guard cascaded it away), refuse to switch.
                int updated = repository.markSwitchPending(runId);
                if (updated != 1) {
                    throw new ConflictException(
                            "wide-table build row is no longer RUNNING; refusing to switch the target: "
                                    + runId);
                }
            };
            WideTableMaterializer.Result result = materializer.materialize(
                    request,
                    tableExists -> assertBuildStillValid(
                            buildModel, tableExists, target.caseInsensitiveTableNames()),
                    beforeSwitch,
                    cancelled,
                    timedOut,
                    timeoutSeconds);
            for (String warning : result.warnings()) {
                logWarn(taskLogger, warning);
            }

            // The target table has been switched: the data build is committed.
            // Persist the SUCCEEDED row / ownership marker BEFORE any metadata
            // refresh. A crash or a hanging metadata sync therefore leaves a
            // SUCCEEDED row; target ownership recognizes a target switched by a
            // SUCCEEDED build of this wide table, so a retry is never rejected
            // as an occupied unknown table. Metadata refresh, physical-asset
            // association, audit and logs are best-effort post-switch work that
            // can only add a retry warning, never fail the build.
            repository.markSucceeded(runId, result.rowsWritten(), Instant.now());
            // Record the committed switch immediately, before the metadata
            // refresh can block or the process can crash: the audit trail must
            // show that target data was switched even if the following
            // metadata sync never completes.
            boolean switchedAudited = recordAudit(
                    auditContext,
                    cleanActor,
                    AuditResult.SUCCESS,
                    assetId,
                    "runId=" + runId
                            + "; assetId=" + assetId
                            + "; taskCode=" + taskCode
                            + "; stage=switched"
                            + "; status=SUCCEEDED"
                            + "; target=" + model.targetSchemaName() + "." + model.targetTableName()
                            + "; targetSourceId=" + target.source().id()
                            + "; rowsWritten=" + result.rowsWritten()
                            + "; metadataRefresh=PENDING");
            try {
                String metadataStatus = "SUCCEEDED";
                String metadataWarning = null;
                UUID physicalAssetId = null;
                try {
                    MetadataSyncRunView syncRun = metadataSyncService.sync(
                            target.source().id(),
                            List.of(model.targetSchemaName()),
                            cleanActor,
                            auditContext == null ? AuditContext.system(cleanActor) : auditContext);
                    if (GovMetadataSyncRun.SUCCEEDED.equals(syncRun.status())) {
                        UUID candidate = repository.findPhysicalAssetId(
                                        target.source().id(),
                                        model.targetSchemaName(),
                                        model.targetTableName(),
                                        target.caseInsensitiveTableNames())
                                .orElse(null);
                        if (candidate != null) {
                            repository.updateMaterialized(assetId, candidate, Instant.now(), cleanActor);
                            physicalAssetId = candidate;
                            try {
                                lineageService.replaceWideTableMaterializedEdges(
                                        assetId,
                                        candidate,
                                        "MYSQL".equals(target.targetType()),
                                        cleanActor);
                            } catch (RuntimeException lineageError) {
                                metadataWarning = "target metadata refresh succeeded but materialized"
                                        + " lineage could not be updated ("
                                        + WideTableMaterializer.sanitize(describe(lineageError))
                                        + "); target data was built, retry the build to reconcile lineage";
                            }
                        } else {
                            metadataStatus = "FAILED";
                            metadataWarning = "target metadata refresh completed but the target physical asset"
                                    + " was not found (syncRunId=" + syncRun.id()
                                    + "); target data was built, retry the build to reconcile metadata";
                        }
                    } else {
                        metadataStatus = "FAILED";
                        // The metadata sync error message is deliberately not
                        // copied (connector/driver text may embed values); the
                        // sync run id and status are enough to retry.
                        metadataWarning = "target metadata refresh failed (syncRunId=" + syncRun.id()
                                + ", syncStatus=" + syncRun.status()
                                + "); target data was built, retry the build to reconcile metadata";
                    }
                } catch (RuntimeException syncError) {
                    // updateMaterialized may have failed before physicalAssetId
                    // was assigned; the row stays SUCCEEDED and the warning
                    // tells the operator to retry.
                    physicalAssetId = null;
                    metadataStatus = "FAILED";
                    metadataWarning = "target metadata refresh failed ("
                            + WideTableMaterializer.sanitize(describe(syncError))
                            + "); target data was built, retry the build to reconcile metadata";
                }
                if (metadataWarning != null) {
                    try {
                        repository.updateMetadataWarning(runId, metadataWarning);
                    } catch (RuntimeException warningError) {
                        log.warn("Failed to record wide-table metadata refresh warning for run {}: {}",
                                runId, WideTableMaterializer.sanitize(warningError.getMessage()));
                    }
                }
                boolean completedAudited = recordAudit(
                        auditContext,
                        cleanActor,
                        AuditResult.SUCCESS,
                        assetId,
                        "runId=" + runId
                                + "; assetId=" + assetId
                                + "; taskCode=" + taskCode
                                + "; stage=completed"
                                + "; status=SUCCEEDED"
                                + "; target=" + model.targetSchemaName() + "." + model.targetTableName()
                                + "; targetSourceId=" + target.source().id()
                                + "; rowsWritten=" + result.rowsWritten()
                                + "; metadataRefresh=" + metadataStatus
                                + (physicalAssetId == null ? "" : "; physicalAssetId=" + physicalAssetId)
                                + (metadataWarning == null ? "" : "; metadataRefreshWarning=" + metadataWarning));
                if (!switchedAudited || !completedAudited) {
                    // The data switch is committed and the build row stays
                    // SUCCEEDED, but the audit trail is incomplete. Persist an
                    // observable pending marker without hiding existing warnings.
                    try {
                        repository.markAuditPending(runId, AUDIT_PENDING_MESSAGE);
                    } catch (RuntimeException pendingError) {
                        log.error("Failed to persist audit-pending marker for wide-table run {}: {}",
                                runId, pendingError.getClass().getSimpleName());
                    }
                    logError(taskLogger, "governance.wide-table-build audit pending runId=" + runId
                            + " assetId=" + assetId + "; " + AUDIT_PENDING_MESSAGE);
                }
                if (metadataWarning == null) {
                    logInfo(taskLogger, "governance.wide-table-build succeeded runId=" + runId
                            + " assetId=" + assetId + " rowsWritten=" + result.rowsWritten()
                            + " physicalAssetId=" + physicalAssetId);
                } else {
                    logWarn(taskLogger, "governance.wide-table-build data built runId=" + runId
                            + " assetId=" + assetId + " rowsWritten=" + result.rowsWritten()
                            + "; " + metadataWarning);
                }
            } catch (RuntimeException postSwitchError) {
                // The SUCCEEDED row/ownership marker is already persisted; a
                // post-switch bookkeeping failure must not turn the build or
                // the scheduler run into a failure. A retry reconciles.
                log.warn("Post-switch metadata reconciliation failed for wide-table run {}: {}",
                        runId, WideTableMaterializer.sanitize(describe(postSwitchError)));
            }
        } catch (WideTableCancelledException exception) {
            String status = exception.timedOut() ? "FAILED" : "CANCELLED";
            String message = WideTableMaterializer.sanitize(exception.getMessage());
            markFailedQuietly(runId, status, message, rowEnsured);
            boolean audited =
                    recordFailureAudit(auditContext, cleanActor, assetId, runId, model, status, message);
            if (!audited) {
                markAuditPendingQuietly(runId);
            }
            logWarn(taskLogger, "governance.wide-table-build " + status.toLowerCase() + " runId=" + runId
                    + " assetId=" + assetId + ": " + message);
            throw exception;
        } catch (RuntimeException exception) {
            String message = WideTableMaterializer.sanitize(describe(exception));
            markFailedQuietly(runId, "FAILED", message, rowEnsured);
            boolean audited =
                    recordFailureAudit(auditContext, cleanActor, assetId, runId, model, "FAILED", message);
            if (!audited) {
                markAuditPendingQuietly(runId);
            }
            logError(taskLogger, "governance.wide-table-build failed runId=" + runId
                    + " assetId=" + assetId + ": " + message);
            throw exception;
        }
    }

    // ------------------------------------------------------------------
    // Validation and target inspection
    // ------------------------------------------------------------------

    /**
     * Finalizes the FAILED/CANCELLED build row without masking the original
     * failure: if the bookkeeping write itself fails, log a sanitized warning
     * and let the caller rethrow the original exception.
     */
    private void markFailedQuietly(UUID runId, String status, String message, boolean rowEnsured) {
        try {
            if (rowEnsured || repository.findByRunId(runId).isPresent()) {
                repository.markFailed(runId, status, message, Instant.now());
            }
        } catch (RuntimeException markError) {
            log.warn("Failed to finalize wide-table build row {} as {}: {}",
                    runId, status, WideTableMaterializer.sanitize(markError.getMessage()));
        }
    }

    // ------------------------------------------------------------------
    // Startup recovery
    // ------------------------------------------------------------------

    /**
     * On application readiness, reconciles build rows left by a previous
     * process: legacy RUNNING rows become FAILED and QUEUED rows CANCELLED
     * (both with an explicit interruption message), while rows carrying the
     * durable V15 switch state are reconciled against the physical target
     * table (see {@link #recoverStaleBuilds(Instant)}). Afterwards, SUCCEEDED
     * builds whose materialized-asset association is still missing are
     * reconciled best-effort without rebuilding the data. Only rows from
     * before this process start are considered, so runs started after startup
     * are never harmed. Recovery failures never prevent application startup.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverStaleBuildsOnStartup() {
        try {
            int recovered = recoverStaleBuilds(processStart);
            if (recovered > 0) {
                log.warn("Recovered {} stale wide-table build row(s) on startup", recovered);
            }
        } catch (RuntimeException exception) {
            // Never prevent application startup because of build-row
            // bookkeeping; the rows can be recovered by a later restart or
            // reconciled by a new build.
            log.error("Failed to recover stale wide-table build rows on startup", exception);
        }
        try {
            int reconciled = reconcileMaterializedAssociations();
            if (reconciled > 0) {
                log.info("Reconciled {} wide-table materialized association(s) on startup", reconciled);
            }
        } catch (RuntimeException exception) {
            log.error("Failed to reconcile wide-table materialized associations on startup", exception);
        }
    }

    /**
     * Recovers build rows created before {@code createdBefore}:
     *
     * <ul>
     *   <li>QUEUED rows are CANCELLED with an interruption message;</li>
     *   <li>legacy RUNNING rows (no switch state) are FAILED with an
     *       interruption message;</li>
     *   <li>RUNNING rows with {@code switch_state=COMMITTED} are finalized as
     *       SUCCEEDED (the switch is proven);</li>
     *   <li>PENDING rows (RUNNING or already FAILED from an uncertain switch)
     *       are reconciled against the physical target table. A switched table
     *       is adopted only when the build already owns the target or the
     *       physical table matches the expected table/column comments and
     *       column set; otherwise the target is left untouched and the row is
     *       marked ABORTED/FAILED. When the target cannot even be inspected the
     *       row stays PENDING so a later startup can retry.</li>
     * </ul>
     *
     * <p>Rows of runs started after the cutoff are not touched. Every processed
     * row writes a recovery audit event with a stable reason code.</p>
     *
     * @return number of recovered rows
     */
    public int recoverStaleBuilds(Instant createdBefore) {
        if (createdBefore == null) {
            throw new IllegalArgumentException("createdBefore is required");
        }
        Instant now = Instant.now();
        int recovered = 0;
        for (WideTableBuildRepository.RecoveryRow row : repository.findRecoveryRows(createdBefore)) {
            try {
                if (recoverBuildRow(row, now)) {
                    recovered++;
                }
            } catch (RuntimeException exception) {
                log.warn("Failed to recover wide-table build row {}: {}",
                        row.runId(), WideTableMaterializer.sanitize(describe(exception)));
            }
        }
        return recovered;
    }

    private boolean recoverBuildRow(WideTableBuildRepository.RecoveryRow row, Instant now) {
        String switchState = row.switchState() == null ? "" : row.switchState();
        if ("QUEUED".equals(row.status())) {
            repository.markFailed(row.runId(), "CANCELLED", STARTUP_QUEUED_MESSAGE, now);
            auditRecovery(row, AuditResult.FAILED, "queued_interrupted", "CANCELLED");
            return true;
        }
        if ("RUNNING".equals(row.status())) {
            if ("COMMITTED".equals(switchState)) {
                return recoverSwitchedBuild(row, now, "committed_marker");
            }
            if ("PENDING".equals(switchState)) {
                reconcilePendingSwitch(row, now);
                return true;
            }
            repository.markFailed(row.runId(), "FAILED", STARTUP_RUNNING_MESSAGE, now);
            auditRecovery(row, AuditResult.FAILED, "interrupted_legacy", "FAILED");
            return true;
        }
        // A switch intent left behind by a cancelled/uncertain failure is
        // reconciled the same way; SUCCEEDED rows never stay PENDING.
        if ("PENDING".equals(switchState)) {
            reconcilePendingSwitch(row, now);
            return true;
        }
        return false;
    }

    /**
     * Reconciles an in-process "switch uncertain" failure before a new trigger
     * checks target ownership. Only FAILED/PENDING rows of this asset are
     * inspected, never a live RUNNING build.
     */
    private void reconcileFailedPendingSwitches(UUID assetId) {
        for (WideTableBuildRepository.RecoveryRow row : repository.findFailedPendingSwitchRows(assetId)) {
            try {
                reconcilePendingSwitch(row, Instant.now());
            } catch (RuntimeException exception) {
                log.warn("Failed to reconcile pending switch state for wide-table run {}: {}",
                        row.runId(), WideTableMaterializer.sanitize(describe(exception)));
            }
        }
    }

    private boolean recoverSwitchedBuild(
            WideTableBuildRepository.RecoveryRow row, Instant now, String reason) {
        int updated = repository.markRecoveredSucceeded(row.runId(), now, RECOVERED_SWITCH_WARNING);
        if (updated <= 0) {
            return false;
        }
        auditRecovery(row, AuditResult.SUCCESS, reason, "SUCCEEDED");
        return true;
    }

    /**
     * Reconciles a PENDING switch with the physical target table. The target
     * table is never modified here; the only question is whether this build's
     * switch can be proven. Unknown/foreign tables are never adopted.
     */
    private void reconcilePendingSwitch(WideTableBuildRepository.RecoveryRow row, Instant now) {
        ModelRow model = repository.findModelAsset(row.assetId()).orElse(null);
        if (model == null || row.targetSourceId() == null
                || isBlank(row.targetSchemaName()) || isBlank(row.targetTableName())) {
            markPendingAborted(row, now, "interrupted during target switch; target information is"
                    + " incomplete; the target table was left untouched", "target_info_missing");
            return;
        }
        DataSourceView source;
        try {
            source = dataSourceService.get(row.targetSourceId());
        } catch (NotFoundException exception) {
            keepPendingForLater(row, now, "target source not found", "target_source_missing");
            return;
        }
        if (!source.enabled()) {
            keepPendingForLater(row, now, "target data source is disabled", "target_source_disabled");
            return;
        }
        String targetType;
        DataSourceConnection connection;
        boolean caseInsensitiveTableNames;
        try {
            targetType = WideTableMaterializer.normalizeTargetType(source.sourceType());
            connection = connectionResolver.resolve(row.targetSourceId());
            caseInsensitiveTableNames = materializer.caseInsensitiveTableNames(
                    targetType, connection.jdbcUrl(), connection.username(), connection.password());
        } catch (RuntimeException exception) {
            keepPendingForLater(row, now, "target data source is unavailable", "target_unavailable");
            return;
        }
        WideTableTargetInspector.TargetState state;
        try {
            state = WideTableTargetInspector.inspect(
                    targetType,
                    connection.jdbcUrl(),
                    connection.username(),
                    connection.password(),
                    row.targetSchemaName(),
                    row.targetTableName());
        } catch (RuntimeException exception) {
            keepPendingForLater(row, now, "target table could not be inspected", "target_uninspectable");
            return;
        }
        boolean owned = isTargetOwned(model, row, caseInsensitiveTableNames);
        if (!state.tableExists()) {
            markPendingAborted(row, now, "interrupted before target switch; the target table was not"
                    + " created; retry the build", "target_absent");
            return;
        }
        if (owned) {
            if (state.swapTablePresent()) {
                recoverSwitchedBuild(row, now, "swap_table_present");
                return;
            }
            if (state.tempTablePresent()) {
                markPendingAborted(row, now, "interrupted before target switch; the target table is"
                        + " owned by this wide table; retry the build", "temp_table_present");
                return;
            }
            // The target was already owned before this build; its old and new
            // shapes are identical, so recovery cannot prove which one is in
            // place. Retrying is safe because ownership is recognized.
            markPendingAborted(row, now, "interrupted during target switch; the target table is owned"
                    + " by this wide table and was left unchanged; retry the build", "owned_ambiguous");
            return;
        }
        String expectedTableComment = WideTableMaterializer.tableComment(model.name(), model.description());
        Map<String, String> expectedColumns =
                WideTableTargetInspector.expectedColumnComments(model.fields());
        if (!state.tempTablePresent()
                && WideTableTargetInspector.matchesMaterializedTable(
                        state, targetType, expectedTableComment, expectedColumns)) {
            recoverSwitchedBuild(row, now, "verified_target_shape");
            return;
        }
        markPendingAborted(row, now, "interrupted during target switch; the target table exists but"
                + " is not owned or verified by this wide table; left untouched", "target_unverified");
    }

    private boolean isTargetOwned(
            ModelRow model,
            WideTableBuildRepository.RecoveryRow row,
            boolean caseInsensitiveTableNames) {
        UUID linked = model.materializedAssetId();
        if (linked != null
                && repository.physicalAssetMatches(
                        linked,
                        row.targetSourceId(),
                        row.targetSchemaName(),
                        row.targetTableName(),
                        caseInsensitiveTableNames)) {
            return true;
        }
        return repository.hasSuccessfulBuildForTarget(
                model.id(),
                row.targetSourceId(),
                row.targetSchemaName(),
                row.targetTableName(),
                caseInsensitiveTableNames);
    }

    private void markPendingAborted(
            WideTableBuildRepository.RecoveryRow row, Instant now, String message, String reason) {
        repository.markSwitchAborted(row.runId(), message, now);
        auditRecovery(row, AuditResult.FAILED, reason, "FAILED");
    }

    /**
     * Target cannot be inspected right now: mark a RUNNING row FAILED but keep
     * switch_state=PENDING so a later startup can inspect it again. The target
     * table is untouched and never claimed.
     */
    private void keepPendingForLater(
            WideTableBuildRepository.RecoveryRow row, Instant now, String message, String reason) {
        if ("RUNNING".equals(row.status()) || "QUEUED".equals(row.status())) {
            repository.markFailed(row.runId(), "FAILED",
                    "interrupted during target switch; switch state PENDING; " + message + "; target not claimed",
                    now);
        }
        auditRecovery(row, AuditResult.FAILED, reason, "FAILED");
    }

    private void auditRecovery(
            WideTableBuildRepository.RecoveryRow row, AuditResult result, String reason, String status) {
        boolean audited = recordAudit(
                null,
                RECOVERY_ACTOR,
                result,
                row.assetId(),
                "runId=" + row.runId()
                        + "; assetId=" + row.assetId()
                        + "; stage=recovery"
                        + "; status=" + status
                        + "; reason=" + reason
                        + "; switchState=" + (row.switchState() == null ? "NONE" : row.switchState())
                        + "; target=" + row.targetSchemaName() + "." + row.targetTableName()
                        + "; targetSourceId=" + row.targetSourceId());
        if (!audited) {
            markAuditPendingQuietly(row.runId());
        }
    }

    // ------------------------------------------------------------------
    // Post-switch metadata association reconciliation
    // ------------------------------------------------------------------

    /**
     * Best-effort startup reconciliation for SUCCEEDED builds whose
     * {@code materialized_asset_id} is still empty (metadata refresh failed,
     * or the process died after the switch). It first looks up an already
     * synced physical asset and only triggers a metadata sync when needed; it
     * never rebuilds the target data and never claims an unowned target.
     *
     * @return number of wide tables whose association was restored
     */
    public int reconcileMaterializedAssociations() {
        int reconciled = 0;
        for (UUID assetId : repository.findWideTablesMissingMaterializedAssociation()) {
            try {
                if (reconcileMaterializedAssociation(assetId)) {
                    reconciled++;
                }
            } catch (RuntimeException exception) {
                log.warn("Failed to reconcile materialized association for wide table {}: {}",
                        assetId, WideTableMaterializer.sanitize(describe(exception)));
            }
        }
        return reconciled;
    }

    private boolean reconcileMaterializedAssociation(UUID assetId) {
        ModelRow model = repository.findModelAsset(assetId).orElse(null);
        if (model == null || !"WIDE_TABLE".equals(model.assetType())
                || model.targetSourceId() == null
                || isBlank(model.targetSchemaName()) || isBlank(model.targetTableName())) {
            recordMetadataRecoveryAudit(assetId, model, null, false, "model_or_target_missing");
            return false;
        }
        Target target;
        try {
            target = resolveTarget(model, null);
        } catch (RuntimeException exception) {
            recordMetadataRecoveryAudit(assetId, model, null, false, "target_unavailable");
            return false;
        }
        boolean caseInsensitiveTableNames = target.caseInsensitiveTableNames();
        try {
            UUID candidate = repository.findPhysicalAssetId(
                            target.source().id(),
                            model.targetSchemaName(),
                            model.targetTableName(),
                            caseInsensitiveTableNames)
                    .orElse(null);
            if (candidate == null) {
                MetadataSyncRunView syncRun = metadataSyncService.sync(
                        target.source().id(),
                        List.of(model.targetSchemaName()),
                        RECOVERY_ACTOR,
                        AuditContext.system(RECOVERY_ACTOR));
                if (GovMetadataSyncRun.SUCCEEDED.equals(syncRun.status())) {
                    candidate = repository.findPhysicalAssetId(
                                    target.source().id(),
                                    model.targetSchemaName(),
                                    model.targetTableName(),
                                    caseInsensitiveTableNames)
                            .orElse(null);
                }
            }
            if (candidate == null) {
                recordMetadataRecoveryAudit(assetId, model, null, false, "physical_asset_missing");
                return false;
            }
            repository.updateMaterialized(assetId, candidate, Instant.now(), RECOVERY_ACTOR);
            try {
                lineageService.replaceWideTableMaterializedEdges(
                        assetId, candidate, "MYSQL".equals(target.targetType()), RECOVERY_ACTOR);
            } catch (RuntimeException lineageError) {
                log.warn("Materialized association restored for wide table {} but lineage could not be"
                        + " updated: {}", assetId, WideTableMaterializer.sanitize(describe(lineageError)));
            }
            repository.clearMetadataWarning(
                    assetId,
                    target.source().id(),
                    model.targetSchemaName(),
                    model.targetTableName(),
                    caseInsensitiveTableNames);
            recordMetadataRecoveryAudit(assetId, model, candidate, true, "physical_asset_associated");
            return true;
        } catch (RuntimeException exception) {
            log.warn("Metadata reconciliation failed for wide table {}: {}",
                    assetId, WideTableMaterializer.sanitize(describe(exception)));
            recordMetadataRecoveryAudit(assetId, model, null, false, "metadata_recovery_failed");
            return false;
        }
    }

    private void recordMetadataRecoveryAudit(
            UUID assetId, ModelRow model, UUID physicalAssetId, boolean success, String reason) {
        StringBuilder detail = new StringBuilder("assetId=").append(assetId)
                .append("; stage=metadata-recovery")
                .append("; status=").append(success ? "SUCCEEDED" : "FAILED")
                .append("; reason=").append(reason);
        if (model != null) {
            detail.append("; target=").append(model.targetSchemaName()).append('.')
                    .append(model.targetTableName())
                    .append("; targetSourceId=").append(model.targetSourceId());
        }
        if (physicalAssetId != null) {
            detail.append("; physicalAssetId=").append(physicalAssetId);
        }
        recordAudit(
                null,
                RECOVERY_ACTOR,
                success ? AuditResult.SUCCESS : AuditResult.FAILED,
                assetId,
                detail.toString());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String triggerFailureReason(RuntimeException exception) {
        if (exception instanceof NotFoundException) {
            return "model_not_found";
        }
        String message = exception.getMessage() == null ? "" : exception.getMessage();
        if (exception instanceof ConflictException) {
            if (message.contains("already exists") || message.contains("not associated")) {
                return "target_occupied";
            }
            if (message.contains("disabled")) {
                return "disabled";
            }
            if (message.contains("unavailable")) {
                return "target_unavailable";
            }
            if (message.contains("failed to inspect")) {
                return "target_inspect_failed";
            }
            if (message.contains("no longer RUNNING")) {
                return "build_row_not_running";
            }
            return "conflict";
        }
        if (exception instanceof BadRequestException) {
            if (message.contains("definitionSql") || message.contains("read-only")) {
                return "invalid_definition";
            }
            if (message.contains("WIDE_TABLE")) {
                return "not_wide_table";
            }
            if (message.contains("target") || message.contains("identifier")) {
                return "invalid_target";
            }
            return "invalid_request";
        }
        if (exception.getClass().getSimpleName().contains("DataIntegrity")) {
            return "persist_failed";
        }
        return "trigger_failed";
    }

    private ModelRow requireWideTable(UUID assetId) {
        if (assetId == null) {
            throw new BadRequestException("assetId is required");
        }
        ModelRow model = repository.findModelAsset(assetId)
                .orElseThrow(() -> new NotFoundException("model not found: " + assetId));
        if (!"WIDE_TABLE".equals(model.assetType())) {
            throw new BadRequestException(
                    "only WIDE_TABLE assets can be materialized: " + assetId
                            + " is " + model.assetType());
        }
        return model;
    }

    private void validateModelForBuild(ModelRow model) {
        if (!model.enabled()) {
            throw new ConflictException("wide table is disabled: " + model.id());
        }
        if (model.definitionSql() == null || model.definitionSql().isBlank()) {
            throw new BadRequestException("definitionSql is required to materialize a wide table");
        }
        if (model.targetSourceId() == null) {
            throw new BadRequestException("targetSourceId is required to materialize a wide table");
        }
        if (model.targetSchemaName() == null || model.targetSchemaName().isBlank()) {
            throw new BadRequestException("targetSchemaName is required to materialize a wide table");
        }
        if (model.targetTableName() == null || model.targetTableName().isBlank()) {
            throw new BadRequestException("targetTableName is required to materialize a wide table");
        }
    }

    private Target resolveTarget(ModelRow model, Integer timeoutSeconds) {
        DataSourceView source;
        try {
            source = dataSourceService.get(model.targetSourceId());
        } catch (NotFoundException exception) {
            throw new BadRequestException("unknown targetSourceId: " + model.targetSourceId());
        }
        if (!source.enabled()) {
            throw new ConflictException("target data source is disabled: " + model.targetSourceId());
        }
        String targetType = WideTableMaterializer.normalizeTargetType(source.sourceType());
        DataSourceConnection connection;
        try {
            connection = connectionResolver.resolve(model.targetSourceId());
        } catch (DataSourceUnavailableException exception) {
            throw new ConflictException(
                    "target data source is unavailable: " + WideTableMaterializer.sanitize(exception.getMessage()));
        }
        boolean caseInsensitiveTableNames;
        try {
            caseInsensitiveTableNames = materializer.caseInsensitiveTableNames(
                    targetType,
                    connection.jdbcUrl(),
                    connection.username(),
                    connection.password(),
                    timeoutSeconds);
        } catch (RuntimeException exception) {
            throw new ConflictException(
                    "failed to inspect wide-table target " + model.targetSchemaName() + "."
                            + model.targetTableName() + ": "
                            + WideTableMaterializer.sanitize(exception.getMessage()));
        }
        return new Target(source, targetType, connection, caseInsensitiveTableNames);
    }

    private void assertTargetOwnership(ModelRow model, Target target, Integer timeoutSeconds) {
        boolean exists;
        try {
            exists = materializer.targetTableExists(
                    target.targetType(),
                    target.connection().jdbcUrl(),
                    target.connection().username(),
                    target.connection().password(),
                    model.targetSchemaName(),
                    model.targetTableName(),
                    timeoutSeconds);
        } catch (RuntimeException exception) {
            throw new ConflictException(
                    "failed to inspect wide-table target "
                            + model.targetSchemaName() + "." + model.targetTableName()
                            + ": " + WideTableMaterializer.sanitize(exception.getMessage()));
        }
        assertOwnedWhenExists(model, exists, target.caseInsensitiveTableNames());
        // Validate identifier limits before the scheduler run is created (the
        // handler validates again).
        validateIdentifierLimits(model, target.targetType());
    }

    private void validateIdentifierLimits(ModelRow model, String targetType) {
        // The materializer repeats this check; running it here makes the REST
        // endpoint fail with 400 before any scheduler state is created.
        WideTableMaterializer.validateTargetNames(
                targetType, model.targetSchemaName(), model.targetTableName());
    }

    /**
     * 409 unless the existing target table is associated with this wide table
     * through {@code materialized_asset_id} pointing at the physical asset of
     * the same target (source, schema, table).
     */
    private void assertOwnedWhenExists(
            ModelRow model, boolean tableExists, boolean caseInsensitiveTableNames) {
        if (!tableExists) {
            return;
        }
        UUID linked = model.materializedAssetId();
        if (linked != null
                && repository.physicalAssetMatches(
                        linked,
                        model.targetSourceId(),
                        model.targetSchemaName(),
                        model.targetTableName(),
                        caseInsensitiveTableNames)) {
            return;
        }
        // A target table switched into place by a SUCCEEDED build of THIS wide
        // table is owned even when the following metadata refresh failed and
        // materialized_asset_id was not written yet (retry path).
        if (repository.hasSuccessfulBuildForTarget(
                model.id(),
                model.targetSourceId(),
                model.targetSchemaName(),
                model.targetTableName(),
                caseInsensitiveTableNames)) {
            return;
        }
        throw new ConflictException(
                "target table " + model.targetSchemaName() + "." + model.targetTableName()
                        + " already exists and is not associated with wide table "
                        + model.code() + " (" + model.id() + "); refusing to overwrite an unknown table");
    }

    /**
     * Target ownership check used while the handler runs: the materializer
     * invokes it before building the temporary table and again immediately
     * before switching the target into place. In addition to target ownership
     * it re-reads the model row and refuses to continue when the wide table was
     * deleted or retargeted after the handler loaded its snapshot. This closes
     * the window between the REST delete guard (409 for QUEUED/RUNNING builds)
     * and the actual table switch: the cascade delete of the build row must
     * never let an in-flight run rewrite a target that no longer belongs to an
     * existing wide table.
     */
    private void assertBuildStillValid(
            ModelRow buildModel, boolean tableExists, boolean caseInsensitiveTableNames) {
        ModelRow current = repository.findModelAsset(buildModel.id())
                .orElseThrow(() -> new ConflictException(
                        "wide table was deleted while its build was running; refusing to switch the target: "
                                + buildModel.id()));
        if (!"WIDE_TABLE".equals(current.assetType())) {
            throw new ConflictException(
                    "wide table is no longer a WIDE_TABLE asset; refusing to switch the target: "
                            + buildModel.id());
        }
        if (current.targetSourceId() == null
                || !current.targetSourceId().equals(buildModel.targetSourceId())
                || !Objects.equals(current.targetSchemaName(), buildModel.targetSchemaName())
                || !Objects.equals(current.targetTableName(), buildModel.targetTableName())) {
            throw new ConflictException(
                    "wide table target changed while its build was running; refusing to switch the target: "
                            + buildModel.id());
        }
        assertOwnedWhenExists(current, tableExists, caseInsensitiveTableNames);
    }

    // ------------------------------------------------------------------
    // Audit and logging helpers
    // ------------------------------------------------------------------

    private void markAuditPendingQuietly(UUID runId) {
        try {
            repository.markAuditPending(runId, AUDIT_PENDING_MESSAGE);
        } catch (RuntimeException pendingError) {
            log.error("Failed to persist audit-pending marker for wide-table run {}: {}",
                    runId, pendingError.getClass().getSimpleName());
        }
    }

    private boolean recordFailureAudit(
            AuditContext auditContext,
            String actor,
            UUID assetId,
            UUID runId,
            ModelRow model,
            String status,
            String message) {
        StringBuilder detail = new StringBuilder("runId=").append(runId)
                .append("; assetId=").append(assetId)
                .append("; stage=completed")
                .append("; status=").append(status)
                .append("; error=").append(truncate(message, 500));
        if (model != null) {
            detail.append("; target=").append(model.targetSchemaName())
                    .append('.').append(model.targetTableName())
                    .append("; targetSourceId=").append(model.targetSourceId());
        }
        return recordAudit(auditContext, actor, AuditResult.FAILED, assetId, detail.toString());
    }

    /**
     * @return whether the audit event was persisted. On failure an ERROR line
     *         with only the exception class is logged; callers of result audits
     *         persist {@link #AUDIT_PENDING_MESSAGE} through
     *         {@link WideTableBuildRepository#markAuditPending(UUID, String)}.
     *         The data/build status is never rewritten just because auditing
     *         failed.
     */
    private boolean recordAudit(
            AuditContext auditContext,
            String actor,
            AuditResult result,
            UUID assetId,
            String detail) {
        String resourceId = assetId == null ? "unknown" : assetId.toString();
        AuditEvent event = new AuditEvent(
                actor,
                AUDIT_ACTION,
                AUDIT_RESOURCE_TYPE,
                resourceId,
                result,
                auditContext == null ? null : auditContext.requestId(),
                auditContext == null ? null : auditContext.ip(),
                detail);
        try {
            auditService.record(event);
            return true;
        } catch (RuntimeException exception) {
            // Audit failures must not turn a completed materialization into a
            // failed run or leak driver text into logs; log only the exception
            // class and let the caller mark the build row as audit-pending.
            log.error("Failed to record {} audit for wide table {}; audit pending; errorType={}",
                    AUDIT_ACTION, resourceId, exception.getClass().getSimpleName());
            return false;
        }
    }

    private static void logInfo(TaskLogger taskLogger, String message) {
        if (taskLogger != null) {
            taskLogger.info(message);
        } else {
            log.info(message);
        }
    }

    private static void logWarn(TaskLogger taskLogger, String message) {
        if (taskLogger != null) {
            taskLogger.warn(message);
        } else {
            log.warn(message);
        }
    }

    private static void logError(TaskLogger taskLogger, String message) {
        if (taskLogger != null) {
            taskLogger.error(message);
        } else {
            log.error(message);
        }
    }

    private static String describe(Throwable throwable) {
        String message = throwable == null ? null : throwable.getMessage();
        if (message == null || message.isBlank()) {
            return throwable == null ? "wide-table build failed" : throwable.getClass().getSimpleName();
        }
        return message;
    }

    private static String normalizeActor(String actor) {
        String value = actor == null ? "" : actor.trim();
        if (value.isEmpty()) {
            return "system";
        }
        return truncate(value, MAX_ACTOR_LENGTH);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private record Target(
            DataSourceView source,
            String targetType,
            DataSourceConnection connection,
            boolean caseInsensitiveTableNames) {
    }
}
