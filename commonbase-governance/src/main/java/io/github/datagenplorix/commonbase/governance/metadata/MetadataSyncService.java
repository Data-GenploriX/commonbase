package io.github.datagenplorix.commonbase.governance.metadata;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.datagenplorix.commonbase.governance.catalog.GovAsset;
import io.github.datagenplorix.commonbase.governance.catalog.GovAssetIndex;
import io.github.datagenplorix.commonbase.governance.catalog.GovAssetIndexRepository;
import io.github.datagenplorix.commonbase.governance.catalog.GovAssetRepository;
import io.github.datagenplorix.commonbase.governance.catalog.GovColumn;
import io.github.datagenplorix.commonbase.governance.catalog.GovColumnRepository;
import io.github.datagenplorix.commonbase.governance.connector.ColumnMetadata;
import io.github.datagenplorix.commonbase.governance.connector.ConnectorConfig;
import io.github.datagenplorix.commonbase.governance.connector.IndexMetadata;
import io.github.datagenplorix.commonbase.governance.connector.MetadataConnector;
import io.github.datagenplorix.commonbase.governance.connector.MetadataConnectorException;
import io.github.datagenplorix.commonbase.governance.connector.MetadataConnectorRegistry;
import io.github.datagenplorix.commonbase.governance.connector.SchemaMetadata;
import io.github.datagenplorix.commonbase.governance.connector.TableMetadata;
import io.github.datagenplorix.commonbase.governance.source.GovDataSource;
import io.github.datagenplorix.commonbase.governance.source.GovDataSourceRepository;
import io.github.datagenplorix.commonbase.governance.source.GovernanceProperties;
import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Metadata synchronization from governance data sources into the stable
 * catalog tables.
 *
 * <p>Semantics:</p>
 * <ul>
 *   <li>Physical assets are identified by {@code (source_id, schema_name,
 *       physical_name)} and physical columns by {@code (asset_id, physical_name)}.
 *       Existing rows keep their UUIDs; re-appearing objects are reactivated.</li>
 *   <li>Objects that no longer exist in the sync scope are marked
 *       {@code active=false}, never deleted.</li>
 *   <li>A fresh RUNNING row is written before the source is read; failures mark
 *       it FAILED and are returned as a run (HTTP 201) instead of an exception.</li>
 *   <li>Concurrent syncs of the same source are serialized through a PostgreSQL
 *       session advisory lock (bounded wait, 409 when the wait times out). The
 *       lock timeout is always restored and a connection whose lock cannot be
 *       released is discarded instead of returning to the pool.</li>
 *   <li>On success the metadata writes, run status, data source
 *       {@code last_sync_*} and the audit record commit in one transaction. A
 *       failure is recorded as FAILED in an independent transaction. Stale
 *       RUNNING runs left by a previous process are marked FAILED on startup
 *       (single node) and before a new sync of the same source.</li>
 * </ul>
 */
@Service
public class MetadataSyncService {

    private static final Logger log = LoggerFactory.getLogger(MetadataSyncService.class);
    private static final List<String> PHYSICAL_ASSET_TYPES = List.of("PHYSICAL_TABLE", "PHYSICAL_VIEW");
    private static final String ASSET_TYPE_TABLE = "PHYSICAL_TABLE";
    private static final String ASSET_TYPE_VIEW = "PHYSICAL_VIEW";
    private static final int MAX_ERROR_MESSAGE = 1000;
    private static final int MAX_ACTOR_LENGTH = 64;
    private static final String DEFAULT_ACTOR = "system";
    private static final String LOCK_KEY_PREFIX = "GOVSYNC:";

    private final GovDataSourceRepository sourceRepository;
    private final GovMetadataSyncRunRepository runRepository;
    private final GovAssetRepository assetRepository;
    private final GovColumnRepository columnRepository;
    private final GovAssetIndexRepository indexRepository;
    private final MetadataConnectorRegistry connectorRegistry;
    private final PasswordCipher passwordCipher;
    private final javax.sql.DataSource lockDataSource;
    private final AdvisorySyncLock advisoryLock;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    /**
     * Captured when this service bean is created. Startup recovery only closes
     * RUNNING runs that started before this instant, so a sync started by this
     * process (for example right after application readiness) is never
     * mis-marked as interrupted. Per-source recovery under the advisory lock
     * is intentionally not bounded by this cutoff.
     */
    private final Instant processStart = Instant.now();

    public MetadataSyncService(
            GovDataSourceRepository sourceRepository,
            GovMetadataSyncRunRepository runRepository,
            GovAssetRepository assetRepository,
            GovColumnRepository columnRepository,
            GovAssetIndexRepository indexRepository,
            MetadataConnectorRegistry connectorRegistry,
            PasswordCipher passwordCipher,
            javax.sql.DataSource lockDataSource,
            GovernanceProperties governanceProperties,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper,
            AuditService auditService) {
        this.sourceRepository = sourceRepository;
        this.runRepository = runRepository;
        this.assetRepository = assetRepository;
        this.columnRepository = columnRepository;
        this.indexRepository = indexRepository;
        this.connectorRegistry = connectorRegistry;
        this.passwordCipher = passwordCipher;
        this.lockDataSource = lockDataSource;
        this.advisoryLock = new AdvisorySyncLock(
                (int) Math.max(1L, governanceProperties.syncLockTimeout().toSeconds()));
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.objectMapper = objectMapper;
        this.auditService = auditService;
    }

    /**
     * Runs one synchronization. Connection/read failures are recorded on the
     * run and returned as {@code status=FAILED}; only a disabled source (409)
     * or invalid request (400) is rejected before a run is created.
     */
    public MetadataSyncRunView sync(
            long sourceId, List<String> requestedSchemas, String actor, AuditContext context) {
        GovDataSource source = sourceRepository.findById(sourceId)
                .orElseThrow(() -> new NotFoundException("data source not found: " + sourceId));
        if (!source.isEnabled()) {
            throw new ConflictException("data source is disabled: " + sourceId);
        }
        List<String> normalizedSchemas = normalizeSchemas(requestedSchemas);
        String actorName = normalizeActor(actor);

        Connection lockConnection;
        try {
            lockConnection = lockDataSource.getConnection();
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "failed to obtain a database connection for the metadata sync lock", exception);
        }
        boolean locked = false;
        boolean reusable = true;
        try {
            try {
                advisoryLock.acquire(lockConnection, lockKey(sourceId));
                locked = true;
            } catch (SQLException exception) {
                throw new ConflictException(
                        "metadata sync is already running for data source " + sourceId);
            }
            // We hold the per-source lock, so any RUNNING run for this source
            // was left behind by an interrupted process and can be closed.
            recoverStaleRunsForSource(sourceId);
            return executeSync(sourceId, normalizedSchemas, actorName, context);
        } finally {
            if (locked) {
                try {
                    advisoryLock.unlock(lockConnection, lockKey(sourceId));
                } catch (SQLException exception) {
                    reusable = false;
                    log.warn("Failed to release metadata sync advisory lock for source {}; "
                            + "the lock connection will be discarded", sourceId, exception);
                }
            }
            try {
                // Reset even when acquisition failed: the session-level
                // lock_timeout must not leak into the connection pool.
                advisoryLock.resetTimeout(lockConnection);
            } catch (SQLException exception) {
                reusable = false;
            }
            if (reusable) {
                closeQuietly(lockConnection);
            } else {
                AdvisorySyncLock.discard(lockConnection);
            }
        }
    }

    /**
     * Marks RUNNING sync runs left behind by a previous process as FAILED.
     * Called on application startup (single-node assumption: no other process
     * can still be running a sync) and exposed for integration tests.
     *
     * @return number of recovered runs
     */
    public int recoverStaleRuns() {
        return recoverStaleRuns(processStart);
    }

    /**
     * Marks RUNNING sync runs that started before {@code startedBefore} as
     * FAILED. Exposed so tests can simulate a previous process without
     * bouncing the application; production startup uses the bean-creation
     * instant as the cutoff.
     *
     * @return number of recovered runs
     */
    public int recoverStaleRuns(Instant startedBefore) {
        if (startedBefore == null) {
            throw new IllegalArgumentException("startedBefore is required");
        }
        List<GovMetadataSyncRun> stale = runRepository.findByStatus(GovMetadataSyncRun.RUNNING).stream()
                .filter(run -> run.getStartedAt() != null && run.getStartedAt().isBefore(startedBefore))
                .toList();
        Integer recovered = transactionTemplate.execute(status -> markStaleRuns(
                stale,
                Instant.now(),
                "interrupted: application restarted before metadata sync completed"));
        return recovered == null ? 0 : recovered;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverStaleRunsOnStartup() {
        try {
            int recovered = recoverStaleRuns();
            if (recovered > 0) {
                log.warn("Marked {} stale RUNNING metadata sync run(s) as FAILED on startup", recovered);
            }
        } catch (RuntimeException exception) {
            // Never prevent the application from starting because of stale
            // run bookkeeping; the rows will be recovered on the next attempt.
            log.error("Failed to recover stale metadata sync runs on startup", exception);
        }
    }

    private void recoverStaleRunsForSource(long sourceId) {
        transactionTemplate.executeWithoutResult(status -> markStaleRuns(
                runRepository.findBySourceIdAndStatus(sourceId, GovMetadataSyncRun.RUNNING),
                Instant.now(),
                "interrupted: previous metadata sync did not finish"));
    }

    private int markStaleRuns(List<GovMetadataSyncRun> runs, Instant now, String message) {
        if (runs.isEmpty()) {
            return 0;
        }
        int recovered = 0;
        for (GovMetadataSyncRun run : runs) {
            run.markFailed(now, message);
            runRepository.save(run);
            sourceRepository.findById(run.getSourceId()).ifPresent(source -> {
                // Do not overwrite last_sync_* that already describe a newer
                // completed synchronization.
                if (source.getLastSyncAt() == null || source.getLastSyncAt().isBefore(run.getStartedAt())) {
                    source.setLastSync(GovMetadataSyncRun.FAILED, message, now);
                    sourceRepository.save(source);
                }
            });
            recovered++;
        }
        runRepository.flush();
        return recovered;
    }

    public PageResult<MetadataSyncRunView> listRuns(long sourceId, int page, int size) {
        PageResult.requireValidPage(page, size);
        if (!sourceRepository.existsById(sourceId)) {
            throw new NotFoundException("data source not found: " + sourceId);
        }
        Page<GovMetadataSyncRun> result = runRepository.findBySourceId(
                sourceId,
                PageRequest.of(page - 1, size, Sort.by(
                        Sort.Order.desc("startedAt"), Sort.Order.desc("id"))));
        List<MetadataSyncRunView> items = result.getContent().stream().map(this::toView).toList();
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    private MetadataSyncRunView executeSync(
            long sourceId, List<String> requestedSchemas, String actor, AuditContext context) {
        Instant startedAt = Instant.now();
        GovMetadataSyncRun run = new GovMetadataSyncRun();
        run.setSourceId(sourceId);
        run.setStatus(GovMetadataSyncRun.RUNNING);
        run.setRequestedSchemas(writeSchemas(requestedSchemas));
        run.setStartedAt(startedAt);
        run.setRequestedBy(actor);
        long runId = runRepository.saveAndFlush(run).getId();

        MetadataSyncRunView result;
        try {
            GovDataSource source = sourceRepository.findById(sourceId)
                    .orElseThrow(() -> new NotFoundException("data source not found: " + sourceId));
            MetadataConnector connector = connectorRegistry.require(source.getSourceType());
            ConnectorConfig config = connectorConfig(source);
            List<String> availableSchemas = connector.listSchemas(config);
            List<String> schemas;
            boolean fullSync;
            if (requestedSchemas == null || requestedSchemas.isEmpty()) {
                schemas = availableSchemas;
                fullSync = true;
            } else {
                List<String> missing = requestedSchemas.stream()
                        .filter(schema -> !availableSchemas.contains(schema))
                        .toList();
                if (!missing.isEmpty()) {
                    throw new MetadataConnectorException("unknown schemas: " + missing);
                }
                schemas = requestedSchemas;
                fullSync = false;
            }
            List<SchemaMetadata> metadata = new ArrayList<>();
            for (String schema : schemas) {
                metadata.add(connector.readMetadata(config, schema));
            }
            boolean full = fullSync;
            // Metadata writes, the SUCCEEDED run state, the data source
            // last_sync_* fields and the success audit record commit atomically.
            // If the audit insert fails the whole transaction rolls back and
            // the catch block records FAILED in an independent transaction, so
            // there is never committed metadata with a stale RUNNING run.
            transactionTemplate.executeWithoutResult(status -> {
                GovDataSource currentSource = sourceRepository.findById(sourceId)
                        .orElseThrow(() -> new IllegalStateException("data source disappeared: " + sourceId));
                Instant writeTime = Instant.now();
                SyncCounts counts = writeMetadata(currentSource, metadata, schemas, full, writeTime, actor);
                Instant finishedAt = Instant.now();
                GovMetadataSyncRun currentRun = runRepository.findById(runId)
                        .orElseThrow(() -> new IllegalStateException("sync run disappeared: " + runId));
                currentRun.markSucceeded(finishedAt, counts.tableCount(), counts.columnCount());
                runRepository.save(currentRun);
                currentSource.setLastSync(GovMetadataSyncRun.SUCCEEDED, null, finishedAt);
                sourceRepository.save(currentSource);
                auditService.record(syncAuditEvent(
                        actor,
                        sourceId,
                        runId,
                        GovMetadataSyncRun.SUCCEEDED,
                        counts.tableCount(),
                        counts.columnCount(),
                        context));
            });
            result = toView(runRepository.findById(runId).orElseThrow());
        } catch (Exception exception) {
            String message = sanitizeErrorMessage(exception);
            Instant finishedAt = Instant.now();
            // Failure bookkeeping uses its own transaction so the FAILED state
            // is committed even though the success transaction rolled back.
            transactionTemplate.executeWithoutResult(status -> {
                GovMetadataSyncRun currentRun = runRepository.findById(runId)
                        .orElseThrow(() -> new IllegalStateException("sync run disappeared: " + runId));
                currentRun.markFailed(finishedAt, message);
                runRepository.save(currentRun);
                sourceRepository.findById(sourceId).ifPresent(currentSource -> {
                    currentSource.setLastSync(GovMetadataSyncRun.FAILED, truncate(message, 1024), finishedAt);
                    sourceRepository.save(currentSource);
                });
            });
            result = toView(runRepository.findById(runId).orElseThrow());
        }
        if (!GovMetadataSyncRun.SUCCEEDED.equals(result.status())) {
            // The failure audit runs after the FAILED state is committed: an
            // audit failure can surface as an error but cannot roll back the
            // run/data source consistency.
            auditService.record(syncAuditEvent(
                    actor,
                    sourceId,
                    result.id(),
                    GovMetadataSyncRun.FAILED,
                    result.tableCount(),
                    result.columnCount(),
                    context));
        }
        return result;
    }

    private static AuditEvent syncAuditEvent(
            String actor,
            long sourceId,
            long runId,
            String status,
            int tableCount,
            int columnCount,
            AuditContext context) {
        AuditResult auditResult = GovMetadataSyncRun.SUCCEEDED.equals(status)
                ? AuditResult.SUCCESS
                : AuditResult.FAILED;
        String detail = "runId=" + runId + "; status=" + status
                + "; tables=" + tableCount + "; columns=" + columnCount;
        return new AuditEvent(
                actor,
                "GOV_DATA_SOURCE_SYNC",
                "data_source",
                String.valueOf(sourceId),
                auditResult,
                context == null ? null : context.requestId(),
                context == null ? null : context.ip(),
                detail);
    }

    private SyncCounts writeMetadata(
            GovDataSource source,
            List<SchemaMetadata> schemasMetadata,
            List<String> syncedSchemas,
            boolean fullSync,
            Instant now,
            String actor) {
        long sourceId = source.getId();
        List<GovAsset> existingAssets = assetRepository.findBySourceIdAndAssetTypeIn(sourceId, PHYSICAL_ASSET_TYPES);
        Map<String, GovAsset> existingByKey = new HashMap<>();
        for (GovAsset asset : existingAssets) {
            if (asset.getSchemaName() != null && asset.getPhysicalName() != null) {
                existingByKey.putIfAbsent(naturalKey(asset.getSchemaName(), asset.getPhysicalName()), asset);
            }
        }
        Set<UUID> seenAssetIds = new HashSet<>();
        Set<String> syncedSchemaSet = new HashSet<>(syncedSchemas);
        int tableCount = 0;
        int columnCount = 0;

        for (SchemaMetadata schemaMetadata : schemasMetadata) {
            String schemaName = schemaMetadata.schema();
            for (TableMetadata table : schemaMetadata.tables()) {
                GovAsset asset = existingByKey.get(naturalKey(schemaName, table.name()));
                boolean created = asset == null;
                if (created) {
                    asset = new GovAsset();
                    asset.setId(UUID.randomUUID());
                    String code = assetCode(source.getCode(), schemaName, table.name());
                    assetRepository.findByCode(code).ifPresent(existing -> {
                        throw new ConflictException(
                                "cannot create physical asset '" + schemaName + "." + table.name()
                                        + "': asset code already exists: " + code
                                        + " (existing assetType: " + existing.getAssetType() + ")");
                    });
                    asset.setCode(code);
                    asset.setName(table.name());
                    asset.setSourceId(sourceId);
                    asset.setSchemaName(schemaName);
                    asset.setPhysicalName(table.name());
                    asset.setEnabled(true);
                    asset.setCreatedBy(actor);
                    asset.setCreatedAt(now);
                }
                asset.setAssetType(table.isView() ? ASSET_TYPE_VIEW : ASSET_TYPE_TABLE);
                asset.setSourceComment(truncate(table.comment(), 1024));
                asset.setActive(true);
                asset.setLastSeenAt(now);
                asset.setUpdatedBy(actor);
                asset.setUpdatedAt(now);
                asset = assetRepository.saveAndFlush(asset);
                seenAssetIds.add(asset.getId());
                tableCount++;

                columnCount += syncColumns(asset, table.columns(), now);
                replaceIndexes(asset, table.indexes(), now);
            }
        }

        for (GovAsset asset : existingAssets) {
            if (seenAssetIds.contains(asset.getId())) {
                continue;
            }
            if (!fullSync && !syncedSchemaSet.contains(asset.getSchemaName())) {
                continue;
            }
            if (!asset.isActive()) {
                continue;
            }
            asset.setActive(false);
            asset.setUpdatedBy(actor);
            asset.setUpdatedAt(now);
            assetRepository.save(asset);
            for (GovColumn column : columnRepository.findByAssetIdOrderByOrdinalPositionAscNameAsc(asset.getId())) {
                if (column.isActive()) {
                    column.setActive(false);
                    column.setUpdatedAt(now);
                    columnRepository.save(column);
                }
            }
        }
        return new SyncCounts(tableCount, columnCount);
    }

    private int syncColumns(GovAsset asset, List<ColumnMetadata> columns, Instant now) {
        List<GovColumn> existingColumns =
                columnRepository.findByAssetIdOrderByOrdinalPositionAscNameAsc(asset.getId());
        // Natural key of a physical column is (asset_id, physical_name); the
        // logical name is preserved on re-sync so business edits survive.
        Map<String, GovColumn> columnsByPhysicalName = new HashMap<>();
        for (GovColumn column : existingColumns) {
            columnsByPhysicalName.putIfAbsent(columnKey(column), column);
        }
        Set<String> seenKeys = new HashSet<>();
        int count = 0;
        for (ColumnMetadata metadata : columns) {
            GovColumn column = columnsByPhysicalName.get(metadata.name());
            if (column == null) {
                column = new GovColumn();
                column.setId(UUID.randomUUID());
                column.setAssetId(asset.getId());
                column.setName(metadata.name());
                column.setPhysicalName(metadata.name());
                column.setCreatedAt(now);
            }
            column.setPhysicalName(metadata.name());
            column.setOrdinalPosition(metadata.ordinalPosition());
            column.setDataType(metadata.dataType());
            column.setNullable(metadata.nullable());
            column.setDefaultValue(truncate(metadata.defaultValue(), 1024));
            column.setSourceComment(truncate(metadata.comment(), 1024));
            column.setActive(true);
            column.setLastSeenAt(now);
            column.setUpdatedAt(now);
            columnRepository.save(column);
            seenKeys.add(metadata.name());
            count++;
        }
        for (GovColumn column : existingColumns) {
            if (!seenKeys.contains(columnKey(column)) && column.isActive()) {
                column.setActive(false);
                column.setUpdatedAt(now);
                columnRepository.save(column);
            }
        }
        return count;
    }

    private static String columnKey(GovColumn column) {
        return column.getPhysicalName() != null && !column.getPhysicalName().isBlank()
                ? column.getPhysicalName()
                : column.getName();
    }

    private void replaceIndexes(GovAsset asset, List<IndexMetadata> indexes, Instant now) {
        indexRepository.deleteByAssetId(asset.getId());
        List<GovAssetIndex> rows = new ArrayList<>();
        for (IndexMetadata index : indexes) {
            if (index.name() == null || index.name().isBlank()) {
                continue;
            }
            GovAssetIndex row = new GovAssetIndex();
            row.setAssetId(asset.getId());
            row.setName(truncate(index.name(), 256));
            row.setPrimaryKey(index.primaryKey());
            row.setUniqueIndex(index.unique());
            row.setColumnNames(writeJson(index.columnNames()));
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            rows.add(row);
        }
        if (!rows.isEmpty()) {
            indexRepository.saveAll(rows);
        }
    }

    private ConnectorConfig connectorConfig(GovDataSource source) {
        String password = passwordCipher.decrypt(source.getPasswordCipher());
        return new ConnectorConfig(source.getJdbcUrl(), source.getUsername(), password);
    }

    private static long lockKey(long sourceId) {
        byte[] prefix = LOCK_KEY_PREFIX.getBytes(StandardCharsets.US_ASCII);
        long hash = 0xcbf29ce484222325L;
        for (byte value : prefix) {
            hash ^= (value & 0xffL);
            hash *= 0x100000001b3L;
        }
        hash ^= (sourceId & 0xffffffffL) * 0x9e3779b97f4a7c15L;
        return hash;
    }

    private static void closeQuietly(Connection connection) {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // best-effort cleanup
        }
    }

    private List<String> normalizeSchemas(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String value : raw) {
            if (value == null || value.isBlank()) {
                throw new BadRequestException("schemas must not contain blank values");
            }
            String trimmed = value.trim();
            if (trimmed.length() > 128) {
                throw new BadRequestException("schema name must be at most 128 characters");
            }
            normalized.add(trimmed);
        }
        if (normalized.size() > 100) {
            throw new BadRequestException("schemas must contain at most 100 entries");
        }
        return new ArrayList<>(normalized);
    }

    private static String normalizeActor(String actor) {
        String value = actor == null ? "" : actor.trim();
        if (value.isEmpty()) {
            return DEFAULT_ACTOR;
        }
        return truncate(value, MAX_ACTOR_LENGTH);
    }

    private String sanitizeErrorMessage(Throwable throwable) {
        String message = throwable == null ? null : throwable.getMessage();
        if (message == null || message.isBlank()) {
            message = throwable == null ? "metadata sync failed" : throwable.getClass().getSimpleName();
        }
        message = message.replaceAll("(?i)(password|passwd|pwd)\\s*[=:]\\s*\\S+", "$1=***");
        message = message.replaceAll("[\\p{Cntrl}]+", " ").trim();
        return truncate(message, MAX_ERROR_MESSAGE);
    }

    private MetadataSyncRunView toView(GovMetadataSyncRun run) {
        return new MetadataSyncRunView(
                run.getId(),
                run.getSourceId(),
                run.getStatus(),
                readSchemas(run.getRequestedSchemas()),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getTableCount(),
                run.getColumnCount(),
                run.getErrorMessage(),
                run.getRequestedBy());
    }

    private String writeSchemas(List<String> schemas) {
        if (schemas == null || schemas.isEmpty()) {
            return null;
        }
        return writeJson(schemas);
    }

    private List<String> readSchemas(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (JacksonException exception) {
            return List.of();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("failed to serialize metadata", exception);
        }
    }

    private static String assetCode(String sourceCode, String schema, String table) {
        String full = sourceCode + "." + schema + "." + table;
        if (full.length() <= 256) {
            return full;
        }
        String hash = sha256Hex(full).substring(0, 16);
        return full.substring(0, 239) + "#" + hash;
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (byte item : digest) {
                builder.append(Character.forDigit((item >> 4) & 0xf, 16));
                builder.append(Character.forDigit(item & 0xf, 16));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static String naturalKey(String schema, String table) {
        return schema + "\u0000" + table;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private record SyncCounts(int tableCount, int columnCount) {
    }
}
