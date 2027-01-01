package io.github.datagenplorix.commonbase.governance.collection;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.SOURCE_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.TARGET_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.collectionBody;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.model.GovernanceIntegrationTest;
import io.github.datagenplorix.commonbase.governance.quality.QualityCheckRunStartupRecovery;

/**
 * Governance-side startup recovery: stale QUEUED/RUNNING rows in
 * {@code gov_collection_run} and {@code gov_quality_check_run} are marked
 * FAILED with an interruption message and finished timestamp, terminal rows
 * are untouched, and runs created by the current process (created after the
 * captured process start) are never mis-marked. Both the explicit
 * {@code recover(cutoff)} path and the {@link ApplicationRunner} startup path
 * are covered.
 */
@GovernanceIntegrationTest
class StartupRecoveryIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CollectionRunStartupRecovery collectionRecovery;

    @Autowired
    private QualityCheckRunStartupRecovery qualityRecovery;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private long sourceId;
    private long targetSourceId;
    private UUID assetId;
    private final List<UUID> createdCollections = new ArrayList<>();
    private final List<UUID> qualityRunIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        CollectionTestSupport.recreateSchemas(jdbcTemplate);
        sourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("sr-src"), testJdbcUrl, testDbUsername, testDbPassword);
        targetSourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("sr-tgt"), testJdbcUrl, testDbUsername, testDbPassword);
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        assetId = CollectionTestSupport.findPhysicalAssetId(
                jdbcTemplate, sourceId, SOURCE_SCHEMA, "orders");
    }

    @AfterEach
    void tearDown() {
        for (UUID collectionId : createdCollections) {
            CollectionTestSupport.cleanupCollection(jdbcTemplate, collectionId);
        }
        for (UUID runId : qualityRunIds) {
            jdbcTemplate.update("DELETE FROM gov_quality_check_run WHERE run_id = ?", runId);
        }
        cleanupSource(jdbcTemplate, sourceId);
        cleanupSource(jdbcTemplate, targetSourceId);
        CollectionTestSupport.dropSchemas(jdbcTemplate);
    }

    @Test
    void startupRecoveryMarksStaleActiveRowsFailedAndLeavesNewRunsAlone() {
        assertThat(collectionRecovery).isInstanceOf(ApplicationRunner.class);
        assertThat(qualityRecovery).isInstanceOf(ApplicationRunner.class);

        UUID collectionId = createCollection();
        String taskCode = "gov.collection." + collectionId;
        UUID staleQueued = insertCollectionRun(collectionId, taskCode, "QUEUED", true);
        UUID staleRunning = insertCollectionRun(collectionId, taskCode, "RUNNING", true);
        UUID terminalSucceeded = insertCollectionRun(collectionId, taskCode, "SUCCEEDED", true);
        UUID currentQueued = insertCollectionRun(collectionId, taskCode, "QUEUED", false);

        Instant cutoff = Instant.now().minusSeconds(5);
        assertThat(collectionRecovery.recover(cutoff)).isGreaterThanOrEqualTo(2);
        assertThat(collectionRunStatus(staleQueued)).isEqualTo("FAILED");
        assertThat(collectionRunStatus(staleRunning)).isEqualTo("FAILED");
        Map<String, Object> staleRow = jdbcTemplate.queryForMap(
                "SELECT status, error_message, finished_at, rows_read, rows_written"
                        + " FROM gov_collection_run WHERE run_id = ?",
                staleRunning);
        assertThat(staleRow)
                .containsEntry("status", "FAILED")
                .containsEntry("error_message", CollectionRunStartupRecovery.STARTUP_INTERRUPTED_MESSAGE)
                .containsEntry("rows_read", 0L)
                .containsEntry("rows_written", 0L);
        assertThat(staleRow.get("finished_at")).isNotNull();
        assertThat(collectionRunStatus(terminalSucceeded)).isEqualTo("SUCCEEDED");
        assertThat(collectionRunStatus(currentQueued)).isEqualTo("QUEUED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT finished_at FROM gov_collection_run WHERE run_id = ?",
                Object.class,
                currentQueued)).isNull();
        assertThat(collectionRecovery.recover(cutoff)).isZero();

        // Production startup path: rows older than the captured process start
        // are recovered, rows created by this process (after start) are not.
        UUID autoStale = insertCollectionRun(collectionId, taskCode, "QUEUED", true);
        UUID autoNew = insertCollectionRun(collectionId, taskCode, "QUEUED", false);
        collectionRecovery.run(null);
        assertThat(collectionRunStatus(autoStale)).isEqualTo("FAILED");
        assertThat(collectionRunStatus(autoNew)).isEqualTo("QUEUED");

        // Quality check batches: same recovery semantics.
        UUID qStaleQueued = insertQualityRun("QUEUED", true);
        UUID qStaleRunning = insertQualityRun("RUNNING", true);
        UUID qTerminal = insertQualityRun("SUCCEEDED", true);
        UUID qCurrent = insertQualityRun("QUEUED", false);
        assertThat(qualityRecovery.recover(cutoff)).isGreaterThanOrEqualTo(2);
        assertThat(qualityRunStatus(qStaleQueued)).isEqualTo("FAILED");
        assertThat(qualityRunStatus(qStaleRunning)).isEqualTo("FAILED");
        Map<String, Object> qStaleRow = jdbcTemplate.queryForMap(
                "SELECT status, message, finished_at FROM gov_quality_check_run WHERE run_id = ?",
                qStaleRunning);
        assertThat(qStaleRow)
                .containsEntry("status", "FAILED")
                .containsEntry("message", QualityCheckRunStartupRecovery.STARTUP_INTERRUPTED_MESSAGE);
        assertThat(qStaleRow.get("finished_at")).isNotNull();
        assertThat(qualityRunStatus(qTerminal)).isEqualTo("SUCCEEDED");
        assertThat(qualityRunStatus(qCurrent)).isEqualTo("QUEUED");
        assertThat(qualityRecovery.recover(cutoff)).isZero();

        UUID qAutoStale = insertQualityRun("QUEUED", true);
        UUID qAutoNew = insertQualityRun("QUEUED", false);
        qualityRecovery.run(null);
        assertThat(qualityRunStatus(qAutoStale)).isEqualTo("FAILED");
        assertThat(qualityRunStatus(qAutoNew)).isEqualTo("QUEUED");
    }

    private UUID createCollection() {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/collections",
                collectionBody(
                        unique("sr"), "启动恢复采集", null, assetId, targetSourceId,
                        TARGET_SCHEMA, "orders_recovery", "FULL_OVERWRITE", true, true),
                adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID id = UUID.fromString((String) created.getBody().get("id"));
        createdCollections.add(id);
        return id;
    }

    private UUID insertCollectionRun(
            UUID collectionId, String taskCode, String status, boolean stale) {
        UUID runId = UUID.randomUUID();
        String createdAt = stale ? "CURRENT_TIMESTAMP - INTERVAL '1 hour'" : "CURRENT_TIMESTAMP";
        jdbcTemplate.update(
                "INSERT INTO gov_collection_run (run_id, collection_id, task_code, status,"
                        + " rows_read, rows_written, created_at)"
                        + " VALUES (?, ?, ?, ?, 0, 0, " + createdAt + ")",
                runId,
                collectionId,
                taskCode,
                status);
        return runId;
    }

    private UUID insertQualityRun(String status, boolean stale) {
        UUID runId = UUID.randomUUID();
        String createdAt = stale ? "CURRENT_TIMESTAMP - INTERVAL '1 hour'" : "CURRENT_TIMESTAMP";
        jdbcTemplate.update(
                "INSERT INTO gov_quality_check_run (run_id, task_code, rule_ids, status,"
                        + " rule_count, passed_count, failed_count, error_count, created_at)"
                        + " VALUES (?, 'gov.quality.recovery-test', '[]', ?, 0, 0, 0, 0, "
                        + createdAt + ")",
                runId,
                status);
        qualityRunIds.add(runId);
        return runId;
    }

    private String collectionRunStatus(UUID runId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM gov_collection_run WHERE run_id = ?", String.class, runId);
    }

    private String qualityRunStatus(UUID runId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM gov_quality_check_run WHERE run_id = ?", String.class, runId);
    }
}
