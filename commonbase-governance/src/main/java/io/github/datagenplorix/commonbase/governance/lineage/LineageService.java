package io.github.datagenplorix.commonbase.governance.lineage;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.governance.identifiers.JdbcIdentifierRules;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * Lineage graph queries and manual lineage edge management.
 *
 * <p>Asset-level graphs combine manually managed ASSET-to-ASSET edges with
 * ASSET-to-ASSET edges derived from column-level MODEL_MAPPING/WIDE_TABLE
 * edges; column-level graphs contain every COLUMN-to-COLUMN edge. Traversal is
 * breadth-first and bounded by the requested depth (1..5), which also keeps
 * cycles harmless.</p>
 */
@Service
public class LineageService {

    private static final int DEFAULT_DEPTH = 3;
    private static final int MAX_DEPTH = 5;

    private final LineageRepository repository;
    private final AuditService auditService;

    public LineageService(LineageRepository repository, AuditService auditService) {
        this.repository = repository;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public AssetLineageGraph assetGraph(UUID assetId, String directionRaw, Integer depthRaw) {
        LineageDirection direction = LineageDirection.parse(directionRaw);
        int depth = normalizeDepth(depthRaw);
        repository.findAsset(assetId)
                .orElseThrow(() -> new NotFoundException("asset not found: " + assetId));

        List<LineageRepository.EdgeRow> edges = repository.listAssetGraphEdges();
        Traversal traversal = traverse(assetId, direction, depth, edges);
        Map<UUID, LineageRepository.AssetRef> assets = repository.findAssets(traversal.nodeIds());

        List<AssetLineageNode> nodes = new ArrayList<>();
        for (UUID id : traversal.nodeIds()) {
            LineageRepository.AssetRef ref = assets.get(id);
            if (ref != null) {
                nodes.add(new AssetLineageNode(ref.id(), ref.assetType(), ref.code(), ref.name()));
            }
        }
        return new AssetLineageGraph(nodes, toViews(traversal.edges()));
    }

    @Transactional(readOnly = true)
    public ColumnLineageGraph columnGraph(UUID columnId, String directionRaw, Integer depthRaw) {
        LineageDirection direction = LineageDirection.parse(directionRaw);
        int depth = normalizeDepth(depthRaw);
        repository.findColumn(columnId)
                .orElseThrow(() -> new NotFoundException("column not found: " + columnId));

        List<LineageRepository.EdgeRow> edges = repository.listColumnEdges();
        Traversal traversal = traverse(columnId, direction, depth, edges);
        Map<UUID, LineageRepository.ColumnRef> columns = repository.findColumns(traversal.nodeIds());

        List<ColumnLineageNode> nodes = new ArrayList<>();
        for (UUID id : traversal.nodeIds()) {
            LineageRepository.ColumnRef ref = columns.get(id);
            if (ref != null) {
                nodes.add(new ColumnLineageNode(
                        ref.id(), ref.name(), ref.assetId(), ref.assetCode(), ref.assetName()));
            }
        }
        return new ColumnLineageGraph(nodes, toViews(traversal.edges()));
    }

    @Transactional
    public LineageEdgeView addManualEdge(CreateLineageEdgeRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        LineageNodeType sourceType = LineageNodeType.parse(request.sourceType(), "sourceType");
        LineageNodeType targetType = LineageNodeType.parse(request.targetType(), "targetType");
        if (sourceType != targetType) {
            throw new BadRequestException("sourceType and targetType must match");
        }
        UUID sourceId = request.sourceId();
        UUID targetId = request.targetId();
        if (sourceId == null || targetId == null) {
            throw new BadRequestException("sourceId and targetId are required");
        }
        if (sourceId.equals(targetId)) {
            throw new BadRequestException("lineage edge must not be a self-loop");
        }
        verifyNodeExists(sourceType, sourceId, "sourceId");
        verifyNodeExists(targetType, targetId, "targetId");
        String description = request.description() == null ? null : request.description().trim();
        if (description != null && description.isEmpty()) {
            description = null;
        }
        if (description != null && description.length() > 512) {
            throw new BadRequestException("description must be at most 512 characters");
        }
        if (repository.manualEdgeExists(sourceType.name(), sourceId, targetType.name(), targetId)) {
            throw new ConflictException("lineage edge already exists");
        }
        long id = repository.insertManualEdge(
                sourceType.name(), sourceId, targetType.name(), targetId, description, context.actor());
        LineageRepository.EdgeRow row = repository.findEdge(id)
                .orElseThrow(() -> new IllegalStateException("lineage edge " + id + " was not persisted"));
        auditService.record(context.success(
                "GOV_LINEAGE_MANUAL_ADD",
                "lineage_edge",
                String.valueOf(id),
                "sourceType=" + sourceType + "; sourceId=" + sourceId
                        + "; targetType=" + targetType + "; targetId=" + targetId));
        return toView(row);
    }

    @Transactional
    public void deleteManualEdge(long id, AuditContext context) {
        LineageRepository.EdgeRow row = repository.findEdge(id)
                .orElseThrow(() -> new NotFoundException("lineage edge not found: " + id));
        if (!LineageOrigin.MANUAL.name().equals(row.origin())) {
            throw new BadRequestException("only manual lineage edges can be deleted: " + id);
        }
        repository.deleteEdge(id);
        auditService.record(context.success(
                "GOV_LINEAGE_MANUAL_DELETE",
                "lineage_edge",
                String.valueOf(id),
                "sourceType=" + row.sourceType() + "; sourceId=" + row.sourceId()
                        + "; targetType=" + row.targetType() + "; targetId=" + row.targetId()));
    }

    /**
     * Replaces the generated materialized-target lineage of one wide table:
     * for every active wide-table field a COLUMN-to-COLUMN edge (origin
     * {@code WIDE_TABLE}) is written from the wide-table field column to the
     * matching column of the materialized physical asset. The asset graph then
     * shows {@code wide table -> materialized physical table} downstream of the
     * declared source edges.
     *
     * <p>Idempotent: previous generated edges of this wide table are removed
     * first, so rebuilding to the same target keeps the same edge set and
     * retargeting replaces the old target columns. Incoming declared source
     * edges are never touched. If either side has no active columns the
     * existing edges are left as they are.</p>
     *
     * @param caseInsensitiveColumns true for MySQL targets (column names are
     *        case-insensitive), false for PostgreSQL (exact quoted names)
     * @return number of edges written
     */
    @Transactional
    public int replaceWideTableMaterializedEdges(
            UUID wideTableId, UUID physicalAssetId, boolean caseInsensitiveColumns, String actor) {
        if (wideTableId == null || physicalAssetId == null) {
            throw new IllegalArgumentException("wideTableId and physicalAssetId are required");
        }
        List<LineageRepository.AssetColumnRow> fields = repository.findActiveAssetColumns(wideTableId);
        List<LineageRepository.AssetColumnRow> physicalColumns =
                repository.findActiveAssetColumns(physicalAssetId);
        if (fields.isEmpty() || physicalColumns.isEmpty()) {
            return 0;
        }
        String identifierType = caseInsensitiveColumns
                ? JdbcIdentifierRules.MYSQL
                : JdbcIdentifierRules.POSTGRESQL;
        repository.deleteWideTableMaterializedEdges(wideTableId);
        int inserted = 0;
        for (LineageRepository.AssetColumnRow field : fields) {
            for (LineageRepository.AssetColumnRow physical : physicalColumns) {
                String physicalName = physical.physicalName() == null || physical.physicalName().isBlank()
                        ? physical.name()
                        : physical.physicalName();
                if (JdbcIdentifierRules.columnEquals(identifierType, field.name(), physicalName)) {
                    repository.insertWideTableMaterializedEdge(field.id(), physical.id(), actor);
                    inserted++;
                    break;
                }
            }
        }
        return inserted;
    }

    private void verifyNodeExists(LineageNodeType type, UUID id, String field) {
        boolean exists = type == LineageNodeType.ASSET
                ? repository.findAsset(id).isPresent()
                : repository.findColumn(id).isPresent();
        if (!exists) {
            throw new BadRequestException("unknown " + field + ": " + id);
        }
    }

    private static int normalizeDepth(Integer depthRaw) {
        int depth = depthRaw == null ? DEFAULT_DEPTH : depthRaw;
        if (depth < 1 || depth > MAX_DEPTH) {
            throw new BadRequestException("depth must be between 1 and " + MAX_DEPTH);
        }
        return depth;
    }

    private static Traversal traverse(
            UUID startId, LineageDirection direction, int maxDepth, List<LineageRepository.EdgeRow> edges) {
        Map<UUID, List<LineageRepository.EdgeRow>> outgoing = new HashMap<>();
        Map<UUID, List<LineageRepository.EdgeRow>> incoming = new HashMap<>();
        for (LineageRepository.EdgeRow edge : edges) {
            outgoing.computeIfAbsent(edge.sourceId(), key -> new ArrayList<>()).add(edge);
            incoming.computeIfAbsent(edge.targetId(), key -> new ArrayList<>()).add(edge);
        }

        LinkedHashSet<UUID> visited = new LinkedHashSet<>();
        visited.add(startId);
        LinkedHashMap<String, LineageRepository.EdgeRow> traversed = new LinkedHashMap<>();
        Map<UUID, Integer> depths = new HashMap<>();
        ArrayDeque<UUID> queue = new ArrayDeque<>();
        depths.put(startId, 0);
        queue.add(startId);

        while (!queue.isEmpty()) {
            UUID current = queue.poll();
            int currentDepth = depths.get(current);
            if (currentDepth >= maxDepth) {
                continue;
            }
            List<LineageRepository.EdgeRow> candidates = new ArrayList<>();
            if (direction == LineageDirection.UPSTREAM || direction == LineageDirection.BOTH) {
                candidates.addAll(incoming.getOrDefault(current, List.of()));
            }
            if (direction == LineageDirection.DOWNSTREAM || direction == LineageDirection.BOTH) {
                candidates.addAll(outgoing.getOrDefault(current, List.of()));
            }
            for (LineageRepository.EdgeRow edge : candidates) {
                UUID next;
                if (edge.targetId().equals(current) && !edge.sourceId().equals(current)) {
                    next = edge.sourceId();
                } else if (edge.sourceId().equals(current) && !edge.targetId().equals(current)) {
                    next = edge.targetId();
                } else {
                    // Self-loop: the other endpoint is the node itself.
                    next = current;
                }
                traversed.putIfAbsent(edgeKey(edge), edge);
                if (!visited.contains(next)) {
                    visited.add(next);
                    depths.put(next, currentDepth + 1);
                    queue.add(next);
                }
            }
        }
        return new Traversal(new ArrayList<>(visited), new ArrayList<>(traversed.values()));
    }

    private static String edgeKey(LineageRepository.EdgeRow edge) {
        return edge.id() + ":" + edge.sourceType() + ":" + edge.sourceId() + ":"
                + edge.targetType() + ":" + edge.targetId() + ":" + edge.origin();
    }

    private static List<LineageEdgeView> toViews(List<LineageRepository.EdgeRow> rows) {
        return rows.stream().map(LineageService::toView).toList();
    }

    private static LineageEdgeView toView(LineageRepository.EdgeRow row) {
        return new LineageEdgeView(
                row.id(),
                row.sourceType(),
                row.sourceId(),
                row.targetType(),
                row.targetId(),
                row.origin(),
                row.description(),
                row.createdAt());
    }

    private record Traversal(List<UUID> nodeIds, List<LineageRepository.EdgeRow> edges) {
    }
}
