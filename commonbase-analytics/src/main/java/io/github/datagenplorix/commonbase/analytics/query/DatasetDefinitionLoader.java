package io.github.datagenplorix.commonbase.analytics.query;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.analytics.common.AnalyticsText;
import io.github.datagenplorix.commonbase.analytics.dataset.Dataset;
import io.github.datagenplorix.commonbase.analytics.dataset.DatasetField;
import io.github.datagenplorix.commonbase.analytics.dataset.DatasetFieldRepository;
import io.github.datagenplorix.commonbase.analytics.dataset.DatasetRepository;
import io.github.datagenplorix.commonbase.governance.catalog.AssetDetailView;
import io.github.datagenplorix.commonbase.governance.catalog.CatalogService;
import io.github.datagenplorix.commonbase.governance.catalog.ColumnView;
import io.github.datagenplorix.commonbase.governance.source.DataSourceService;
import io.github.datagenplorix.commonbase.governance.source.DataSourceView;
import io.github.datagenplorix.commonbase.governance.wide.ReadOnlyQueryGuard;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * Resolves a dataset into the shared {@link DatasetDefinition}: the dataset
 * row, its base governance asset (read through {@link CatalogService}), the
 * execution data source and every dataset field mapped to its governance
 * column.
 *
 * <p>Phase 6 only allowed physical tables/views; Phase 7 also accepts:</p>
 * <ul>
 *   <li>{@code LOGICAL_MODEL}: must have {@code execution_source_id} and a
 *       read-only {@code definition_sql}; the SQL is wrapped as a subquery on
 *       the execution data source and model field names map to subquery output
 *       columns. Physical source columns come from the field's lineage
 *       ({@code MODEL_MAPPING}/{@code WIDE_TABLE} edges) and are appended to
 *       the field permission path.</li>
 *   <li>{@code WIDE_TABLE}: must have a successful materialization
 *       ({@code materialized_asset_id}) whose physical asset is an active
 *       physical table/view; queries run against the materialized target table.
 *       The path includes the wide-table asset/field, the lineage source
 *       columns and the materialized target column.</li>
 * </ul>
 *
 * <p>{@link #requireQueryable} additionally enforces the execution gates:
 * dataset enabled, base asset enabled/active, source data source enabled. Model
 * execution sources are limited to PostgreSQL/MySQL.</p>
 *
 * <p><strong>Physical source columns and trusted modeling.</strong> The
 * physical source columns appended to a field permission path come from
 * COLUMN-to-COLUMN lineage edges ({@code MODEL_MAPPING}/{@code WIDE_TABLE}).
 * Only columns of PHYSICAL_TABLE/PHYSICAL_VIEW assets are accepted as sources;
 * legacy edges that point at another logical-model/wide-table field are
 * expanded recursively until physical columns are reached (cycles are ignored
 * and a chain that never reaches a physical column fails closed at query time).
 * Model {@code definitionSql}/execution bindings and wide-table target
 * configuration are a trusted modeling capability: they decide which SQL and
 * which physical tables back a model, so the physical sources declared in
 * lineage must be complete for data policies to apply.</p>
 *
 * <p>For model/wide-table bases the execution data source is resolved
 * dynamically from the base asset (current {@code execution_source_id} /
 * current materialized physical asset), so an existing dataset keeps working
 * when a model's execution source or a wide table's target data source is
 * changed. The {@code ana_dataset.source_id} column records the source at
 * dataset creation; physical-table datasets still require it to match their
 * base asset.</p>
 */
@Service
public class DatasetDefinitionLoader {

    private static final int MAX_DEFINITION_SQL = 100_000;
    private static final int MAX_LINEAGE_DEPTH = 16;
    private static final String MODEL_SOURCE_ALIAS = "cb_model_src";
    private static final List<String> MODEL_EXECUTION_TYPES = List.of("POSTGRESQL", "MYSQL");
    private static final Set<String> PHYSICAL_ASSET_TYPES = Set.of("PHYSICAL_TABLE", "PHYSICAL_VIEW");

    private final DatasetRepository datasetRepository;
    private final DatasetFieldRepository fieldRepository;
    private final CatalogService catalogService;
    private final DataSourceService dataSourceService;
    private final JdbcTemplate jdbcTemplate;

    public DatasetDefinitionLoader(
            DatasetRepository datasetRepository,
            DatasetFieldRepository fieldRepository,
            CatalogService catalogService,
            DataSourceService dataSourceService,
            JdbcTemplate jdbcTemplate) {
        this.datasetRepository = datasetRepository;
        this.fieldRepository = fieldRepository;
        this.catalogService = catalogService;
        this.dataSourceService = dataSourceService;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Resolved base asset for dataset create/update validation. Ineligible
     * bases are reported as 400 (bad request) because they are part of the
     * request being validated.
     */
    public record ResolvedBase(
            AssetDetailView asset,
            long sourceId,
            String sourceType,
            String sourceName,
            boolean assetEnabled,
            boolean assetActive,
            List<ColumnView> columns,
            Map<UUID, ColumnView> columnsById,
            Map<UUID, List<PhysicalColumnRef>> physicalSourcesByColumn) {
    }

    /**
     * Current execution source of an asset, used by dataset list rows so a
     * model/wide-table dataset reports its dynamically resolved data source
     * after the model binding or materialized target changed.
     */
    public record EffectiveSource(Long sourceId, String sourceName) {
    }

    /**
     * Result of resolving whether a dataset can currently be queried. The
     * {@code reason} is the same message {@link #requireQueryable(UUID)} throws
     * as a conflict, so catalog/delivery preconditions cannot drift apart.
     * Unavailable results carry no definition.
     */
    public record Queryability(boolean available, String reason, DatasetDefinition definition) {

        private static Queryability available(DatasetDefinition definition) {
            return new Queryability(true, null, definition);
        }

        private static Queryability unavailable(String reason) {
            return new Queryability(false, reason, null);
        }
    }

    @Transactional(readOnly = true)
    public DatasetDefinition load(UUID datasetId) {
        if (datasetId == null) {
            throw new IllegalArgumentException("datasetId must not be null");
        }
        Dataset dataset = datasetRepository.findById(datasetId)
                .orElseThrow(() -> new NotFoundException("dataset not found: " + datasetId));
        return build(dataset);
    }

    @Transactional(readOnly = true)
    public DatasetDefinition requireQueryable(UUID datasetId) {
        DatasetDefinition definition = load(datasetId);
        String reason = queryabilityProblem(definition);
        if (reason != null) {
            throw new ConflictException(reason);
        }
        return definition;
    }

    /**
     * Non-throwing form of {@link #requireQueryable(UUID)} used by catalog
     * availability: the same checks and the same reason text, with a missing
     * dataset or an unresolvable base reported as unavailable instead of
     * escaping as an exception. This keeps catalog visibility and delivery
     * 409 responses on one source of truth.
     */
    @Transactional(readOnly = true)
    public Queryability resolveQueryable(UUID datasetId) {
        DatasetDefinition definition;
        try {
            definition = load(datasetId);
        } catch (NotFoundException | ConflictException exception) {
            return Queryability.unavailable(exception.getMessage());
        }
        String reason = queryabilityProblem(definition);
        return reason == null ? Queryability.available(definition) : Queryability.unavailable(reason);
    }

    /**
     * Shared queryability predicate/messages for {@link #requireQueryable(UUID)}
     * and {@link #resolveQueryable(UUID)}. Returns {@code null} when queryable.
     */
    private String queryabilityProblem(DatasetDefinition definition) {
        if (!definition.enabled()) {
            return "dataset is disabled: " + definition.datasetId();
        }
        switch (definition.assetType()) {
            case "PHYSICAL_TABLE", "PHYSICAL_VIEW" -> {
                // resolved by build(); nothing further to require
            }
            case "LOGICAL_MODEL" -> {
                if (definition.executionSourceId() == null
                        || definition.definitionSql() == null
                        || definition.definitionSql().isBlank()) {
                    return "logical model base is not executable (executionSourceId/definitionSql missing): "
                            + definition.assetId();
                }
            }
            case "WIDE_TABLE" -> {
                if (definition.materializedAssetId() == null) {
                    return "wide table base is not materialized: " + definition.assetId();
                }
            }
            default -> {
                return "dataset base must be a physical table/view, an executable"
                    + " logical model or a materialized wide table: " + definition.assetId()
                    + " is " + definition.assetType();
            }
        }
        if (!definition.assetEnabled()) {
            return "dataset base asset is disabled: " + definition.assetId();
        }
        if (!definition.assetActive()) {
            return "dataset base asset is inactive: " + definition.assetId();
        }
        DataSourceView source;
        try {
            source = dataSourceService.get(definition.sourceId());
        } catch (NotFoundException exception) {
            return "data source not found: " + definition.sourceId();
        }
        if (!source.enabled()) {
            return "data source is disabled: " + definition.sourceId();
        }
        return null;
    }

    /**
     * Resolves and validates a base asset for dataset create/update. Throws
     * {@link BadRequestException} when the base is unknown or not executable
     * (the caller maps messages to the {@code {error,message}} body).
     *
     * @param requireActive require the base asset (and for wide tables the
     *                      materialized physical asset) to be active/enabled
     */
    @Transactional(readOnly = true)
    public ResolvedBase requireDatasetBase(UUID assetId, boolean requireActive) {
        if (assetId == null) {
            throw new BadRequestException("assetId is required");
        }
        AssetDetailView asset;
        try {
            asset = catalogService.get(assetId);
        } catch (NotFoundException exception) {
            throw new BadRequestException("unknown assetId: " + assetId);
        }
        Resolved resolved;
        try {
            resolved = resolve(asset);
        } catch (ConflictException exception) {
            throw new BadRequestException(exception.getMessage());
        }
        if (requireActive && !resolved.assetActive()) {
            throw new BadRequestException("dataset base asset is inactive: " + assetId);
        }
        if (requireActive && resolved.assetEnabled() == false && resolved.modelBased()) {
            throw new BadRequestException("dataset base asset is disabled: " + assetId);
        }
        Map<UUID, List<PhysicalColumnRef>> physicalSources = new LinkedHashMap<>();
        for (Map.Entry<UUID, ResolvedColumn> entry : resolved.resolvedColumns().entrySet()) {
            physicalSources.put(entry.getKey(), entry.getValue().physicalSources());
        }
        return new ResolvedBase(
                asset,
                resolved.sourceId(),
                resolved.sourceType(),
                resolved.sourceName(),
                resolved.assetEnabled(),
                resolved.assetActive(),
                resolved.columns(),
                resolved.columnsById(),
                physicalSources);
    }

    /**
     * Resolves the source data source name for a dataset list row; returns
     * {@code null} when the source no longer resolves.
     */
    @Transactional(readOnly = true)
    public String sourceName(long sourceId) {
        try {
            return dataSourceService.get(sourceId).name();
        } catch (NotFoundException exception) {
            return null;
        }
    }

    /**
     * Resolves the current execution source of a base asset without loading
     * the dataset fields: physical assets use their own source, logical models
     * their {@code execution_source_id}, wide tables the source of their
     * current materialized physical asset. Returns {@code null} when it cannot
     * be resolved (for example an unbound model or an unmaterialized wide
     * table); the caller falls back to the stored dataset source.
     */
    @Transactional(readOnly = true)
    public EffectiveSource effectiveSource(UUID assetId) {
        List<AssetSourceRow> rows = jdbcTemplate.query(
                "SELECT asset_type, source_id, execution_source_id, materialized_asset_id"
                        + " FROM gov_asset WHERE id = ?",
                (ResultSet rs, int rowNum) -> new AssetSourceRow(
                        rs.getString("asset_type"),
                        nullableLong(rs, "source_id"),
                        nullableLong(rs, "execution_source_id"),
                        rs.getObject("materialized_asset_id", UUID.class)),
                assetId);
        if (rows.isEmpty()) {
            return null;
        }
        AssetSourceRow row = rows.get(0);
        Long sourceId = switch (row.assetType() == null ? "" : row.assetType()) {
            case "PHYSICAL_TABLE", "PHYSICAL_VIEW" -> row.sourceId();
            case "LOGICAL_MODEL" -> row.executionSourceId();
            case "WIDE_TABLE" -> row.materializedAssetId() == null
                    ? null
                    : physicalAssetSourceId(row.materializedAssetId());
            default -> null;
        };
        if (sourceId == null) {
            return null;
        }
        return new EffectiveSource(sourceId, sourceName(sourceId));
    }

    private Long physicalAssetSourceId(UUID physicalAssetId) {
        List<Long> values = jdbcTemplate.query(
                "SELECT source_id FROM gov_asset WHERE id = ?",
                (ResultSet rs, int rowNum) -> nullableLong(rs, "source_id"),
                physicalAssetId);
        return values.isEmpty() ? null : values.get(0);
    }

    private DatasetDefinition build(Dataset dataset) {
        AssetDetailView asset;
        try {
            asset = catalogService.get(dataset.getAssetId());
        } catch (NotFoundException exception) {
            throw new ConflictException("dataset base asset not found: " + dataset.getAssetId());
        }
        Resolved resolved = resolve(asset);
        boolean physicalBase = "PHYSICAL_TABLE".equals(asset.assetType())
                || "PHYSICAL_VIEW".equals(asset.assetType());
        if (physicalBase && resolved.sourceId() != dataset.getSourceId()) {
            throw new ConflictException("dataset source does not match its base asset: " + dataset.getId());
        }
        List<DatasetField> fields = fieldRepository
                .findByDatasetIdOrderByOrdinalPositionAscNameAsc(dataset.getId());
        List<DatasetFieldBinding> bindings = new ArrayList<>(fields.size());
        Map<UUID, DatasetFieldBinding> bindingsById = new LinkedHashMap<>();
        for (DatasetField field : fields) {
            ResolvedColumn resolvedColumn = resolved.resolvedColumns().get(field.getSourceColumnId());
            ColumnView column = resolvedColumn == null ? null : resolvedColumn.column();
            String physicalName = resolvedColumn == null ? null : resolvedColumn.sqlColumnName();
            String sourceDataType = column == null ? null : column.dataType();
            String fieldDataType = field.getDataType() == null || field.getDataType().isBlank()
                    ? sourceDataType
                    : field.getDataType();
            DatasetFieldBinding binding = new DatasetFieldBinding(
                    field.getId(),
                    field.getName(),
                    field.getSourceColumnId().toString(),
                    column == null ? null : column.name(),
                    physicalName,
                    fieldDataType,
                    sourceDataType,
                    field.getOrdinalPosition(),
                    resolvedColumn != null && resolvedColumn.usable(),
                    resolvedColumn == null ? List.of() : resolvedColumn.physicalSources());
            bindings.add(binding);
            bindingsById.put(field.getId(), binding);
        }
        return new DatasetDefinition(
                dataset.getId(),
                dataset.getCode(),
                dataset.getName(),
                dataset.isEnabled(),
                dataset.getAssetId(),
                asset.code(),
                asset.name(),
                asset.assetType(),
                resolved.sourceId(),
                resolved.sourceName(),
                resolved.sourceType(),
                resolved.schemaName(),
                resolved.physicalName(),
                resolved.assetEnabled(),
                resolved.assetActive(),
                resolved.relationSql(),
                resolved.executionSourceId(),
                resolved.definitionSql(),
                resolved.materializedAssetId(),
                resolved.targetSourceId(),
                resolved.targetSchemaName(),
                resolved.targetTableName(),
                bindings,
                bindingsById);
    }

    // ------------------------------------------------------------------
    // Base resolution
    // ------------------------------------------------------------------

    private record AssetExtras(
            Long executionSourceId,
            UUID materializedAssetId,
            Long targetSourceId,
            String targetSchemaName,
            String targetTableName) {
    }

    private record AssetSourceRow(
            String assetType, Long sourceId, Long executionSourceId, UUID materializedAssetId) {
    }

    private record ResolvedColumn(
            ColumnView column,
            String sqlColumnName,
            boolean usable,
            List<PhysicalColumnRef> physicalSources) {
    }

    private record Resolved(
            AssetDetailView asset,
            long sourceId,
            String sourceType,
            String sourceName,
            boolean assetEnabled,
            boolean assetActive,
            String schemaName,
            String physicalName,
            String relationSql,
            Long executionSourceId,
            String definitionSql,
            UUID materializedAssetId,
            Long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            List<ColumnView> columns,
            Map<UUID, ColumnView> columnsById,
            Map<UUID, ResolvedColumn> resolvedColumns) {

        boolean modelBased() {
            return "LOGICAL_MODEL".equals(asset.assetType()) || "WIDE_TABLE".equals(asset.assetType());
        }
    }

    private Resolved resolve(AssetDetailView asset) {
        return switch (asset.assetType()) {
            case "PHYSICAL_TABLE", "PHYSICAL_VIEW" -> resolvePhysical(asset);
            case "LOGICAL_MODEL" -> resolveLogicalModel(asset);
            case "WIDE_TABLE" -> resolveWideTable(asset);
            default -> throw new ConflictException("dataset base must be a physical table/view, an executable"
                    + " logical model or a materialized wide table: " + asset.id()
                    + " is " + asset.assetType());
        };
    }

    private Resolved resolvePhysical(AssetDetailView asset) {
        if (asset.sourceId() == null) {
            throw new ConflictException("dataset base asset has no data source: " + asset.id());
        }
        DataSourceView source = requireSource(asset.sourceId(), "dataset base asset " + asset.id());
        Map<UUID, ColumnView> columnsById = columnsById(asset.columns());
        Map<UUID, ResolvedColumn> resolvedColumns = new LinkedHashMap<>();
        for (ColumnView column : asset.columns()) {
            String sqlColumnName = physicalColumnName(column);
            resolvedColumns.put(
                    UUID.fromString(column.id()),
                    new ResolvedColumn(column, sqlColumnName, column.active(), List.of()));
        }
        return new Resolved(
                asset,
                source.id(),
                source.sourceType(),
                source.name(),
                asset.enabled(),
                asset.active(),
                asset.schemaName(),
                asset.physicalName(),
                SqlIdentifiers.qualifiedTable(asset.schemaName(), asset.physicalName(), source.sourceType()),
                null,
                asset.definitionSql(),
                null,
                null,
                null,
                null,
                asset.columns(),
                columnsById,
                resolvedColumns);
    }

    private Resolved resolveLogicalModel(AssetDetailView asset) {
        UUID assetId = UUID.fromString(asset.id());
        AssetExtras extras = loadExtras(assetId);
        if (extras.executionSourceId() == null) {
            throw new ConflictException("logical model " + asset.code()
                    + " is not executable: executionSourceId is not set");
        }
        String definitionSql = asset.definitionSql();
        if (definitionSql == null || definitionSql.isBlank()) {
            throw new ConflictException("logical model " + asset.code()
                    + " is not executable: definitionSql is empty");
        }
        DataSourceView source = requireSource(extras.executionSourceId(), "logical model " + asset.code());
        if (!source.enabled()) {
            throw new ConflictException("logical model " + asset.code()
                    + " execution data source is disabled: " + source.id());
        }
        String sourceType = requireModelExecutionType(source.sourceType(), "logical model " + asset.code());
        String normalizedSql;
        try {
            normalizedSql = ReadOnlyQueryGuard.requireReadOnlySelect(definitionSql, sourceType, MAX_DEFINITION_SQL);
        } catch (BadRequestException exception) {
            throw new ConflictException("logical model " + asset.code()
                    + " has an invalid definitionSql: " + exception.getMessage());
        }
        String relation = "(" + normalizedSql + "\n) AS "
                + SqlIdentifiers.quote(MODEL_SOURCE_ALIAS, sourceType);
        Map<UUID, ColumnView> columnsById = columnsById(asset.columns());
        Map<UUID, ResolvedColumn> resolvedColumns = new LinkedHashMap<>();
        for (ColumnView column : asset.columns()) {
            UUID columnId = UUID.fromString(column.id());
            List<PhysicalColumnRef> sources = lineageSources(columnId);
            resolvedColumns.put(
                    columnId,
                    new ResolvedColumn(column, column.name(), column.active(), sources));
        }
        return new Resolved(
                asset,
                source.id(),
                source.sourceType(),
                source.name(),
                asset.enabled(),
                asset.active(),
                null,
                null,
                relation,
                extras.executionSourceId(),
                normalizedSql,
                null,
                null,
                null,
                null,
                asset.columns(),
                columnsById,
                resolvedColumns);
    }

    private Resolved resolveWideTable(AssetDetailView asset) {
        UUID assetId = UUID.fromString(asset.id());
        AssetExtras extras = loadExtras(assetId);
        if (extras.materializedAssetId() == null) {
            throw new ConflictException("wide table " + asset.code()
                    + " is not materialized; materialize it before using it as a dataset base");
        }
        AssetDetailView physical;
        try {
            physical = catalogService.get(extras.materializedAssetId());
        } catch (NotFoundException exception) {
            throw new ConflictException("materialized physical asset of wide table " + asset.code()
                    + " was not found: " + extras.materializedAssetId());
        }
        if (!"PHYSICAL_TABLE".equals(physical.assetType())
                && !"PHYSICAL_VIEW".equals(physical.assetType())) {
            throw new ConflictException("materialized asset of wide table " + asset.code()
                    + " is not a physical table or view: " + physical.assetType());
        }
        if (physical.sourceId() == null) {
            throw new ConflictException("materialized physical asset of wide table " + asset.code()
                    + " has no data source");
        }
        DataSourceView source = requireSource(physical.sourceId(), "wide table " + asset.code());
        if (!source.enabled()) {
            throw new ConflictException("wide table " + asset.code()
                    + " target data source is disabled: " + source.id());
        }
        String sourceType = requireModelExecutionType(source.sourceType(), "wide table " + asset.code());
        UUID physicalAssetId = UUID.fromString(physical.id());
        Map<String, ColumnView> physicalColumnsByName = new LinkedHashMap<>();
        for (ColumnView column : physical.columns()) {
            if (column.active()) {
                physicalColumnsByName.putIfAbsent(physicalColumnName(column), column);
            }
        }
        Map<UUID, ColumnView> columnsById = columnsById(asset.columns());
        Map<UUID, ResolvedColumn> resolvedColumns = new LinkedHashMap<>();
        for (ColumnView column : asset.columns()) {
            UUID columnId = UUID.fromString(column.id());
            ColumnView materializedColumn = physicalColumnsByName.get(column.name());
            LinkedHashSet<PhysicalColumnRef> sources = new LinkedHashSet<>(lineageSources(columnId));
            String sqlColumnName = column.name();
            boolean usable = column.active();
            if (materializedColumn != null) {
                sqlColumnName = physicalColumnName(materializedColumn);
                sources.add(new PhysicalColumnRef(physicalAssetId, UUID.fromString(materializedColumn.id())));
            } else {
                usable = false;
            }
            resolvedColumns.put(
                    columnId,
                    new ResolvedColumn(column, sqlColumnName, usable, List.copyOf(sources)));
        }
        return new Resolved(
                asset,
                source.id(),
                source.sourceType(),
                source.name(),
                asset.enabled() && physical.enabled(),
                asset.active() && physical.active(),
                physical.schemaName(),
                physical.physicalName(),
                SqlIdentifiers.qualifiedTable(physical.schemaName(), physical.physicalName(), source.sourceType()),
                null,
                normalizedDefinitionSql(asset.definitionSql()),
                extras.materializedAssetId(),
                extras.targetSourceId(),
                extras.targetSchemaName(),
                extras.targetTableName(),
                asset.columns(),
                columnsById,
                resolvedColumns);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private AssetExtras loadExtras(UUID assetId) {
        List<AssetExtras> rows = jdbcTemplate.query(
                "SELECT execution_source_id, materialized_asset_id, target_source_id,"
                        + " target_schema_name, target_table_name FROM gov_asset WHERE id = ?",
                (ResultSet rs, int rowNum) -> new AssetExtras(
                        nullableLong(rs, "execution_source_id"),
                        rs.getObject("materialized_asset_id", UUID.class),
                        nullableLong(rs, "target_source_id"),
                        rs.getString("target_schema_name"),
                        rs.getString("target_table_name")),
                assetId);
        if (rows.isEmpty()) {
            throw new ConflictException("dataset base asset not found: " + assetId);
        }
        return rows.get(0);
    }

    /**
     * Physical COLUMN-to-COLUMN lineage source columns of a model/wide-table
     * field (origins {@code MODEL_MAPPING}/{@code WIDE_TABLE}), ordered by edge
     * id and resolved to their owner asset.
     *
     * <p>Only columns of PHYSICAL_TABLE/PHYSICAL_VIEW assets are returned.
     * Legacy edges that point at another logical-model/wide-table field are
     * expanded recursively until physical columns are reached, with cycle
     * detection; a chain deeper than {@link #MAX_LINEAGE_DEPTH} fails closed
     * with a conflict instead of silently dropping permission segments.</p>
     */
    private List<PhysicalColumnRef> lineageSources(UUID columnId) {
        LinkedHashSet<PhysicalColumnRef> result = new LinkedHashSet<>();
        LinkedHashSet<UUID> visited = new LinkedHashSet<>();
        expandLineageSources(columnId, result, visited, 0);
        return List.copyOf(result);
    }

    private record LineageSource(UUID columnId, UUID assetId, String assetType) {
    }

    private void expandLineageSources(
            UUID columnId,
            LinkedHashSet<PhysicalColumnRef> result,
            LinkedHashSet<UUID> visited,
            int depth) {
        if (depth > MAX_LINEAGE_DEPTH) {
            throw new ConflictException(
                    "physical source lineage is deeper than " + MAX_LINEAGE_DEPTH
                            + " levels; cannot verify physical column permissions for column " + columnId);
        }
        if (!visited.add(columnId)) {
            // Already expanded on this or an earlier branch; cycles terminate and
            // leave the field without physical sources, which fails closed later.
            return;
        }
        List<LineageSource> sources = jdbcTemplate.query(
                "SELECT c.id AS column_id, c.asset_id AS asset_id, a.asset_type AS asset_type"
                        + " FROM gov_lineage_edge e"
                        + " JOIN gov_column c ON c.id = e.source_id"
                        + " JOIN gov_asset a ON a.id = c.asset_id"
                        + " WHERE e.source_type = 'COLUMN' AND e.target_type = 'COLUMN'"
                        + " AND e.target_id = ? AND e.origin IN ('MODEL_MAPPING', 'WIDE_TABLE')"
                        + " ORDER BY e.id",
                (ResultSet rs, int rowNum) -> new LineageSource(
                        rs.getObject("column_id", UUID.class),
                        rs.getObject("asset_id", UUID.class),
                        rs.getString("asset_type")),
                columnId);
        for (LineageSource source : sources) {
            if (PHYSICAL_ASSET_TYPES.contains(source.assetType())) {
                result.add(new PhysicalColumnRef(source.assetId(), source.columnId()));
            } else {
                expandLineageSources(source.columnId(), result, visited, depth + 1);
            }
        }
    }

    private DataSourceView requireSource(long sourceId, String context) {
        try {
            return dataSourceService.get(sourceId);
        } catch (NotFoundException exception) {
            throw new ConflictException(context + " data source not found: " + sourceId);
        }
    }

    private static String requireModelExecutionType(String sourceType, String context) {
        String normalized = sourceType == null ? "" : sourceType.trim().toUpperCase(Locale.ROOT);
        if (!MODEL_EXECUTION_TYPES.contains(normalized)) {
            throw new ConflictException(context + " execution source type is not supported: " + sourceType
                    + " (allowed: " + String.join(", ", MODEL_EXECUTION_TYPES) + ")");
        }
        return normalized;
    }

    private static Map<UUID, ColumnView> columnsById(List<ColumnView> columns) {
        Map<UUID, ColumnView> result = new LinkedHashMap<>();
        for (ColumnView column : columns) {
            result.put(UUID.fromString(column.id()), column);
        }
        return result;
    }

    private static String physicalColumnName(ColumnView column) {
        return column.physicalName() == null || column.physicalName().isBlank()
                ? column.name()
                : column.physicalName();
    }

    /**
     * Stable normalization for the model definition SQL frozen into product
     * version bindings: surrounding whitespace and an optional trailing
     * semicolon are ignored. Logical models are already normalized by
     * {@code ReadOnlyQueryGuard}; wide tables use this lighter normalization
     * because their configured SQL may be edited ahead of the next build.
     */
    private static String normalizedDefinitionSql(String sql) {
        if (sql == null) {
            return null;
        }
        String normalized = sql.trim();
        if (normalized.endsWith(";")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        return normalized.isEmpty() ? null : normalized;
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    /**
     * Bounds an actor for audit/created_by while keeping the original value for
     * permission evaluation in callers. Exposed for reuse by dataset services.
     */
    public static String auditActor(String actor) {
        return AnalyticsText.actor(actor, 64);
    }
}
