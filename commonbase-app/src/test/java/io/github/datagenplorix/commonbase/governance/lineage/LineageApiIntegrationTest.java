package io.github.datagenplorix.commonbase.governance.lineage;

import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.cleanupAudit;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.count;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.delete;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.get;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.idOf;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertColumn;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.insertPhysicalAsset;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.unique;
import static io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.model.GovernanceIntegrationTest;
import io.github.datagenplorix.commonbase.governance.model.GovernanceTestSupport;

/**
 * Phase 4B lineage: column lineage produced from model field sourceColumnIds,
 * asset-level lineage derived from those column edges plus manual ASSET edges,
 * traversal direction/depth limits, manual edge validation and deletion.
 */
@GovernanceIntegrationTest
class LineageApiIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String adminToken;
    private final List<UUID> modelIds = new ArrayList<>();
    private final List<UUID> fixtureAssets = new ArrayList<>();
    private final List<Long> manualEdgeIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
    }

    @AfterEach
    void cleanup() {
        for (UUID modelId : modelIds) {
            cleanupAsset(jdbcTemplate, modelId);
            cleanupAudit(jdbcTemplate, "model", modelId.toString());
        }
        for (UUID fixture : fixtureAssets) {
            cleanupAsset(jdbcTemplate, fixture);
        }
        for (Long edgeId : manualEdgeIds) {
            jdbcTemplate.update("DELETE FROM gov_lineage_edge WHERE id = ?", edgeId);
            cleanupAudit(jdbcTemplate, "lineage_edge", String.valueOf(edgeId));
        }
    }

    @Test
    void derivesAssetUpstreamAndDownstreamFromModelFieldMappings() {
        UUID assetA = insertPhysicalAsset(jdbcTemplate, unique("phys-src"), "orders");
        fixtureAssets.add(assetA);
        UUID columnA1 = insertColumn(jdbcTemplate, assetA, "id", "id", 1);
        UUID columnA2 = insertColumn(jdbcTemplate, assetA, "amount", "amount", 2);
        // Physical columns used as the wide table's sources. Phase 7 restricts
        // sourceColumnIds to PHYSICAL_TABLE/PHYSICAL_VIEW columns, so a wide
        // table can no longer map its fields from logical-model fields.
        UUID columnW1 = insertColumn(jdbcTemplate, assetA, "wide_order_id", "wide_order_id", 3);
        UUID columnW2 = insertColumn(jdbcTemplate, assetA, "wide_amount", "wide_amount", 4);

        UUID modelId = createModel(unique("orders_model"), "订单模型", "LOGICAL_MODEL", List.of(
                field("order_id", "BIGINT", "o.id", List.of(columnA1)),
                field("amount", "DECIMAL(18,2)", "o.amount", List.of(columnA2))));
        UUID fieldOrderId = firstFieldId(modelId);
        UUID fieldAmount = fieldIdByName(modelId, "amount");

        UUID wideId = createModel(unique("wide_orders"), "订单宽表", "WIDE_TABLE", List.of(
                field("order_id", "BIGINT", "o.id", List.of(columnW1)),
                field("amount", "DECIMAL(18,2)", "o.amount", List.of(columnW2))));
        UUID wideOrderId = fieldIdByName(wideId, "order_id");

        // Column lineage: physical columns feed model fields (MODEL_MAPPING)
        // and wide-table fields (WIDE_TABLE) directly.
        Graph columnDownstream = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/columns/" + columnA1 + "?direction=DOWNSTREAM&depth=2",
                adminToken));
        assertThat(columnNodeIds(columnDownstream))
                .containsExactly(columnA1.toString(), fieldOrderId.toString());
        assertThat(columnDownstream.edges).hasSize(1);
        assertThat(edgeSummary(columnDownstream.edges)).containsExactlyInAnyOrder(
                columnA1 + "->" + fieldOrderId + ":MODEL_MAPPING");
        Map<String, Object> firstNode = columnDownstream.nodes.get(0);
        assertThat(firstNode)
                .containsEntry("id", columnA1.toString())
                .containsEntry("name", "id")
                .containsEntry("assetId", assetA.toString());
        assertThat(firstNode.get("assetCode")).isNotNull();
        assertThat(firstNode.get("assetName")).isNotNull();

        Graph depthOne = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/columns/" + columnA1 + "?direction=DOWNSTREAM&depth=1",
                adminToken));
        assertThat(columnNodeIds(depthOne))
                .containsExactly(columnA1.toString(), fieldOrderId.toString());
        assertThat(depthOne.edges).hasSize(1);

        Graph columnUpstream = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/columns/" + wideOrderId + "?direction=UPSTREAM&depth=3",
                adminToken));
        assertThat(columnNodeIds(columnUpstream))
                .containsExactly(wideOrderId.toString(), columnW1.toString());
        assertThat(columnUpstream.edges).hasSize(1);
        assertThat(edgeSummary(columnUpstream.edges)).containsExactly(
                columnW1 + "->" + wideOrderId + ":WIDE_TABLE");

        Graph wideColumnDownstream = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/columns/" + columnW1 + "?direction=DOWNSTREAM&depth=1",
                adminToken));
        assertThat(columnNodeIds(wideColumnDownstream))
                .containsExactly(columnW1.toString(), wideOrderId.toString());
        assertThat(wideColumnDownstream.edges).hasSize(1);

        // Asset lineage derived from MODEL_MAPPING/WIDE_TABLE column edges.
        Graph assetDownstream = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + assetA + "?direction=DOWNSTREAM&depth=2",
                adminToken));
        assertThat(assetNodeIds(assetDownstream))
                .containsExactly(assetA.toString(), modelId.toString(), wideId.toString());
        assertThat(assetDownstream.edges).hasSize(2);
        assertThat(edgeSummary(assetDownstream.edges)).containsExactlyInAnyOrder(
                assetA + "->" + modelId + ":MODEL_MAPPING",
                assetA + "->" + wideId + ":WIDE_TABLE");
        Map<String, Object> derived = assetDownstream.edges.stream()
                .filter(edge -> modelId.toString().equals(edge.get("targetId")))
                .findFirst()
                .orElseThrow();
        assertThat(derived)
                .containsEntry("sourceType", "ASSET")
                .containsEntry("targetType", "ASSET")
                .containsEntry("sourceId", assetA.toString())
                .containsEntry("targetId", modelId.toString())
                .containsEntry("origin", "MODEL_MAPPING");
        long generatedEdgeId = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_lineage_edge WHERE target_type = 'COLUMN' AND target_id = ?"
                        + " AND origin = 'MODEL_MAPPING'",
                Long.class,
                fieldOrderId);
        assertThat(((Number) derived.get("id")).longValue()).isEqualTo(generatedEdgeId);
        assertThat(derived.get("createdAt")).isNotNull();
        Map<String, Object> derivedWide = assetDownstream.edges.stream()
                .filter(edge -> wideId.toString().equals(edge.get("targetId")))
                .findFirst()
                .orElseThrow();
        assertThat(derivedWide)
                .containsEntry("sourceType", "ASSET")
                .containsEntry("targetType", "ASSET")
                .containsEntry("sourceId", assetA.toString())
                .containsEntry("targetId", wideId.toString())
                .containsEntry("origin", "WIDE_TABLE");
        long generatedWideEdgeId = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_lineage_edge WHERE target_type = 'COLUMN' AND target_id = ?"
                        + " AND origin = 'WIDE_TABLE'",
                Long.class,
                wideOrderId);
        assertThat(((Number) derivedWide.get("id")).longValue()).isEqualTo(generatedWideEdgeId);

        // Derived edges never create asset self-loops.
        for (Map<String, Object> edge : assetDownstream.edges) {
            assertThat(edge.get("sourceId")).isNotEqualTo(edge.get("targetId"));
        }

        Graph assetUpstreamOne = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + wideId + "?direction=UPSTREAM&depth=1",
                adminToken));
        assertThat(assetNodeIds(assetUpstreamOne))
                .containsExactly(wideId.toString(), assetA.toString());
        assertThat(assetUpstreamOne.edges).hasSize(1);
        Graph assetUpstreamTwo = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + wideId + "?direction=UPSTREAM&depth=2",
                adminToken));
        assertThat(assetNodeIds(assetUpstreamTwo)).containsExactly(
                wideId.toString(), assetA.toString());
        assertThat(assetUpstreamTwo.edges).hasSize(1);

        Graph both = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + modelId + "?direction=BOTH&depth=1",
                adminToken));
        assertThat(assetNodeIds(both)).containsExactlyInAnyOrder(
                modelId.toString(), assetA.toString());
        assertThat(both.edges).hasSize(1);

        // Generated edges are not deletable through the manual edge endpoint.
        ResponseEntity<Map<String, Object>> protectedEdge = restTemplate.exchange(
                "/api/v1/governance/lineage/edges/" + generatedEdgeId,
                org.springframework.http.HttpMethod.DELETE,
                new org.springframework.http.HttpEntity<>(GovernanceTestSupport.authHeaders(adminToken)),
                new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {
                });
        assertThat(protectedEdge.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(count(
                jdbcTemplate,
                "SELECT COUNT(*) FROM gov_lineage_edge WHERE id = ?", generatedEdgeId)).isEqualTo(1L);
    }

    @Test
    void manualAssetEdgesSupportTraversalAndDepthLimits() {
        UUID assetA = insertPhysicalAsset(jdbcTemplate, unique("phys-a"), "a");
        UUID assetB = insertPhysicalAsset(jdbcTemplate, unique("phys-b"), "b");
        UUID assetC = insertPhysicalAsset(jdbcTemplate, unique("phys-c"), "c");
        UUID assetD = insertPhysicalAsset(jdbcTemplate, unique("phys-d"), "d");
        fixtureAssets.addAll(List.of(assetA, assetB, assetC, assetD));
        UUID columnA = insertColumn(jdbcTemplate, assetA, "id", "id", 1);

        Map<String, Object> edgeBody = new LinkedHashMap<>();
        edgeBody.put("sourceType", "ASSET");
        edgeBody.put("sourceId", assetA);
        edgeBody.put("targetType", "ASSET");
        edgeBody.put("targetId", assetB);
        edgeBody.put("description", "手工边 A->B");
        ResponseEntity<Map<String, Object>> edge = post(
                restTemplate, "/api/v1/governance/lineage/edges", edgeBody, adminToken);
        assertThat(edge.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long edgeId = idOf(edge);
        manualEdgeIds.add(edgeId);
        assertThat(edge.getBody())
                .containsEntry("sourceType", "ASSET")
                .containsEntry("sourceId", assetA.toString())
                .containsEntry("targetType", "ASSET")
                .containsEntry("targetId", assetB.toString())
                .containsEntry("origin", "MANUAL")
                .containsEntry("description", "手工边 A->B");
        assertThat(edge.getBody().get("createdAt")).isNotNull();

        // Duplicate edges conflict; self loops and bad types are rejected.
        ResponseEntity<Map<String, Object>> duplicate = post(
                restTemplate, "/api/v1/governance/lineage/edges", edgeBody, adminToken);
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicate.getBody()).containsEntry("error", "conflict");

        Map<String, Object> selfLoop = new LinkedHashMap<>(edgeBody);
        selfLoop.put("targetId", assetA);
        assertThat(post(restTemplate, "/api/v1/governance/lineage/edges", selfLoop, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> unknownSource = new LinkedHashMap<>(edgeBody);
        unknownSource.put("sourceId", UUID.randomUUID());
        assertThat(post(restTemplate, "/api/v1/governance/lineage/edges", unknownSource, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> unknownTarget = new LinkedHashMap<>(edgeBody);
        unknownTarget.put("targetId", UUID.randomUUID());
        assertThat(post(restTemplate, "/api/v1/governance/lineage/edges", unknownTarget, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> mixedTypes = new LinkedHashMap<>(edgeBody);
        mixedTypes.put("targetType", "COLUMN");
        mixedTypes.put("targetId", columnA);
        assertThat(post(restTemplate, "/api/v1/governance/lineage/edges", mixedTypes, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> badType = new LinkedHashMap<>(edgeBody);
        badType.put("sourceType", "TABLE");
        assertThat(post(restTemplate, "/api/v1/governance/lineage/edges", badType, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> malformedUuid = new LinkedHashMap<>(edgeBody);
        malformedUuid.put("sourceId", "not-a-uuid");
        assertThat(post(restTemplate, "/api/v1/governance/lineage/edges", malformedUuid, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        addManualEdge(assetB, assetC, "B->C");
        addManualEdge(assetC, assetD, "C->D");

        Graph depthOne = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + assetA + "?direction=DOWNSTREAM&depth=1",
                adminToken));
        assertThat(assetNodeIds(depthOne)).containsExactly(assetA.toString(), assetB.toString());
        assertThat(depthOne.edges).hasSize(1);

        Graph depthTwo = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + assetA + "?direction=DOWNSTREAM&depth=2",
                adminToken));
        assertThat(assetNodeIds(depthTwo)).containsExactly(
                assetA.toString(), assetB.toString(), assetC.toString());
        assertThat(depthTwo.edges).hasSize(2);

        Graph depthThree = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + assetA + "?direction=DOWNSTREAM&depth=3",
                adminToken));
        assertThat(assetNodeIds(depthThree)).containsExactly(
                assetA.toString(), assetB.toString(), assetC.toString(), assetD.toString());
        assertThat(depthThree.edges).hasSize(3);

        Graph upstream = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + assetD + "?direction=UPSTREAM&depth=2",
                adminToken));
        assertThat(assetNodeIds(upstream)).containsExactly(
                assetD.toString(), assetC.toString(), assetB.toString());
        assertThat(upstream.edges).hasSize(2);

        Graph both = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + assetB + "?direction=BOTH&depth=1",
                adminToken));
        assertThat(assetNodeIds(both)).containsExactlyInAnyOrder(
                assetB.toString(), assetA.toString(), assetC.toString());
        assertThat(both.edges).hasSize(2);

        // Depth bounds and direction validation.
        for (String url : List.of(
                "/api/v1/governance/lineage/assets/" + assetA + "?depth=0",
                "/api/v1/governance/lineage/assets/" + assetA + "?depth=6",
                "/api/v1/governance/lineage/assets/" + assetA + "?direction=SIDEWAYS",
                "/api/v1/governance/lineage/assets/" + assetA + "?depth=abc")) {
            ResponseEntity<Map<String, Object>> invalid = get(restTemplate, url, adminToken);
            assertThat(invalid.getStatusCode()).as("invalid lineage query %s", url)
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(invalid.getBody()).containsKeys("error", "message");
        }
        assertThat(get(restTemplate, "/api/v1/governance/lineage/assets/" + UUID.randomUUID(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get(restTemplate, "/api/v1/governance/lineage/assets/not-a-uuid", adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(restTemplate, "/api/v1/governance/lineage/columns/" + UUID.randomUUID(), adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Manual edge deletion.
        ResponseEntity<String> deleted = delete(
                restTemplate, "/api/v1/governance/lineage/edges/" + edgeId, adminToken);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        Graph afterDelete = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + assetA + "?direction=DOWNSTREAM&depth=1",
                adminToken));
        assertThat(assetNodeIds(afterDelete)).containsExactly(assetA.toString());
        assertThat(afterDelete.edges).isEmpty();
        assertThat(delete(restTemplate, "/api/v1/governance/lineage/edges/" + edgeId, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void manualColumnEdgesAppearOnlyInColumnLineage() {
        UUID assetA = insertPhysicalAsset(jdbcTemplate, unique("phys-src"), "orders");
        UUID assetB = insertPhysicalAsset(jdbcTemplate, unique("phys-dst"), "reports");
        fixtureAssets.addAll(List.of(assetA, assetB));
        UUID columnA = insertColumn(jdbcTemplate, assetA, "id", "id", 1);
        UUID columnB = insertColumn(jdbcTemplate, assetB, "order_id", "order_id", 1);

        Map<String, Object> edgeBody = new LinkedHashMap<>();
        edgeBody.put("sourceType", "COLUMN");
        edgeBody.put("sourceId", columnA);
        edgeBody.put("targetType", "COLUMN");
        edgeBody.put("targetId", columnB);
        ResponseEntity<Map<String, Object>> edge = post(
                restTemplate, "/api/v1/governance/lineage/edges", edgeBody, adminToken);
        assertThat(edge.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long manualEdgeId = idOf(edge);
        manualEdgeIds.add(manualEdgeId);
        assertThat(edge.getBody()).containsEntry("origin", "MANUAL");

        assertThat(post(restTemplate, "/api/v1/governance/lineage/edges", edgeBody, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        Map<String, Object> selfLoop = new LinkedHashMap<>(edgeBody);
        selfLoop.put("targetId", columnA);
        assertThat(post(restTemplate, "/api/v1/governance/lineage/edges", selfLoop, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> unknownColumn = new LinkedHashMap<>(edgeBody);
        unknownColumn.put("targetId", UUID.randomUUID());
        assertThat(post(restTemplate, "/api/v1/governance/lineage/edges", unknownColumn, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> crossType = new LinkedHashMap<>(edgeBody);
        crossType.put("sourceType", "ASSET");
        crossType.put("sourceId", assetA);
        assertThat(post(restTemplate, "/api/v1/governance/lineage/edges", crossType, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Graph columns = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/columns/" + columnA + "?direction=DOWNSTREAM&depth=1",
                adminToken));
        assertThat(columnNodeIds(columns))
                .containsExactly(columnA.toString(), columnB.toString());
        assertThat(edgeSummary(columns.edges)).containsExactly(columnA + "->" + columnB + ":MANUAL");

        // A manual COLUMN edge is not promoted to an asset-level edge.
        Graph assets = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + assetA + "?direction=DOWNSTREAM&depth=2",
                adminToken));
        assertThat(assetNodeIds(assets)).containsExactly(assetA.toString());
        assertThat(assets.edges).isEmpty();

        // Generated column edges reach asset lineage, and cannot be deleted.
        UUID modelId = createModel(unique("orders_model"), "订单模型", "LOGICAL_MODEL", List.of(
                field("order_id", "BIGINT", "o.id", List.of(columnA))));
        UUID fieldId = firstFieldId(modelId);
        Graph assetDerived = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/assets/" + assetA + "?direction=DOWNSTREAM&depth=1",
                adminToken));
        assertThat(assetNodeIds(assetDerived))
                .containsExactly(assetA.toString(), modelId.toString());
        assertThat(edgeSummary(assetDerived.edges))
                .containsExactly(assetA + "->" + modelId + ":MODEL_MAPPING");

        long generatedEdgeId = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_lineage_edge WHERE source_type = 'COLUMN' AND target_type = 'COLUMN'"
                        + " AND target_id = ? AND origin = 'MODEL_MAPPING'",
                Long.class,
                fieldId);
        ResponseEntity<Map<String, Object>> protectedEdge = restTemplate.exchange(
                "/api/v1/governance/lineage/edges/" + generatedEdgeId,
                org.springframework.http.HttpMethod.DELETE,
                new org.springframework.http.HttpEntity<>(GovernanceTestSupport.authHeaders(adminToken)),
                new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {
                });
        assertThat(protectedEdge.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(delete(restTemplate, "/api/v1/governance/lineage/edges/" + manualEdgeId, adminToken)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        Graph columnsAfter = graph(get(
                restTemplate,
                "/api/v1/governance/lineage/columns/" + columnA + "?direction=BOTH&depth=2",
                adminToken));
        assertThat(columnNodeIds(columnsAfter))
                .containsExactly(columnA.toString(), fieldId.toString());
        assertThat(columnsAfter.edges).hasSize(1);
    }

    private void addManualEdge(UUID source, UUID target, String description) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sourceType", "ASSET");
        body.put("sourceId", source);
        body.put("targetType", "ASSET");
        body.put("targetId", target);
        body.put("description", description);
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/lineage/edges", body, adminToken);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        manualEdgeIds.add(idOf(response));
    }

    private UUID createModel(
            String code, String name, String assetType, List<Map<String, Object>> fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", name);
        body.put("assetType", assetType);
        body.put("enabled", true);
        body.put("fields", fields);
        ResponseEntity<Map<String, Object>> response = post(
                restTemplate, "/api/v1/governance/models", body, adminToken);
        assertThat(response.getStatusCode()).as("create model %s", code).isEqualTo(HttpStatus.CREATED);
        UUID id = uuidOf(response, "id");
        modelIds.add(id);
        return id;
    }

    private static Map<String, Object> field(
            String name, String dataType, String expression, List<UUID> sourceColumnIds) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("name", name);
        field.put("dataType", dataType);
        field.put("expression", expression);
        field.put("sourceColumnIds", sourceColumnIds);
        return field;
    }

    private UUID firstFieldId(UUID modelId) {
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        return fieldIdByName(detail.getBody(), "__first__");
    }

    private UUID fieldIdByName(UUID modelId, String name) {
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/governance/models/" + modelId, adminToken);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        return fieldIdByName(detail.getBody(), name);
    }

    @SuppressWarnings("unchecked")
    private static UUID fieldIdByName(Map<String, Object> detail, String name) {
        List<Map<String, Object>> fields = (List<Map<String, Object>>) detail.get("fields");
        assertThat(fields).isNotNull();
        if ("__first__".equals(name)) {
            return UUID.fromString((String) fields.get(0).get("id"));
        }
        return fields.stream()
                .filter(field -> name.equals(field.get("name")))
                .map(field -> UUID.fromString((String) field.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("field not found: " + name));
    }

    private static Graph graph(ResponseEntity<Map<String, Object>> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) response.getBody().get("nodes");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> edges = (List<Map<String, Object>>) response.getBody().get("edges");
        assertThat(nodes).isNotNull();
        assertThat(edges).isNotNull();
        return new Graph(nodes, edges);
    }

    private static List<String> assetNodeIds(Graph graph) {
        return graph.nodes.stream().map(node -> (String) node.get("id")).toList();
    }

    private static List<String> columnNodeIds(Graph graph) {
        return graph.nodes.stream().map(node -> (String) node.get("id")).toList();
    }

    private static List<String> edgeSummary(List<Map<String, Object>> edges) {
        return edges.stream()
                .map(edge -> edge.get("sourceId") + "->" + edge.get("targetId") + ":" + edge.get("origin"))
                .toList();
    }

    private record Graph(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {
    }
}
