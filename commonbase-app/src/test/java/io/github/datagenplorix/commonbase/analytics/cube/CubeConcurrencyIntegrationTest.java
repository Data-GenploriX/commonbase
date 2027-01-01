package io.github.datagenplorix.commonbase.analytics.cube;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.auditRows;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.ConflictException;

/**
 * Phase 6B cube name-uniqueness concurrency guarantees.
 *
 * <p>Dimension and measure names are unique across both child tables
 * (case-insensitively) in the application, while the V6 unique constraints are
 * per table and case-sensitive. Update/delete therefore lock the cube row with
 * {@code findByIdForUpdate}. The first test holds that lock in a separate
 * transaction and proves that a concurrent cube update waits for it; after the
 * lock is released the update sees the concurrently inserted measure and is
 * rejected with 409 instead of inserting a duplicate cross-table name. The
 * second test exercises the same rule serially through the REST API.</p>
 */
class CubeConcurrencyIntegrationTest extends Analytics6BIntegrationTestBase {

    @Autowired
    private CubeService cubeService;

    @Autowired
    private CubeRepository cubeRepository;

    @Autowired
    private CubeMeasureRepository cubeMeasureRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void updateWaitsForCubeRowLockAndKeepsCrossTableNamesUnique() throws Exception {
        CubeFixture cube = createCube(
                "cube_lock",
                "Lock cube",
                customersDatasetId,
                List.of(dimension("status_dim", customerFields.get("status"))),
                List.of(measure("customer_count", customerFields.get("id"), "COUNT")));
        UUID statusDimensionId = cube.dimensions().get("status_dim");
        UUID statusField = customerFields.get("status");
        UUID balanceField = customerFields.get("balance");
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch rowLocked = new CountDownLatch(1);
        CountDownLatch releaseRow = new CountDownLatch(1);
        try {
            Future<?> lockHolder = executor.submit(() -> transactionTemplate.executeWithoutResult(status -> {
                cubeRepository.findByIdForUpdate(cube.id()).orElseThrow();
                cubeMeasureRepository.saveAndFlush(new CubeMeasure(
                        UUID.randomUUID(), cube.id(), balanceField, "shared_name", "SUM", null, 2));
                rowLocked.countDown();
                try {
                    if (!releaseRow.await(20, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting to release the cube row lock");
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            }));
            assertThat(rowLocked.await(10, TimeUnit.SECONDS))
                    .as("row lock holder should lock the cube row")
                    .isTrue();

            // The update adds a dimension named like the still-uncommitted
            // measure; it must block on the cube row lock before validating.
            Future<Object> blockedUpdate = executor.submit(() -> {
                try {
                    return cubeService.update(
                            cube.id(),
                            new UpdateCubeRequest(
                                    null,
                                    null,
                                    null,
                                    List.of(
                                            new CubeDimensionRequest(
                                                    statusDimensionId, "status_dim", statusField, null),
                                            new CubeDimensionRequest(
                                                    null, "shared_name", balanceField, null)),
                                    null),
                            "test-admin",
                            AuditContext.of("test-admin", true));
                } catch (RuntimeException exception) {
                    return exception;
                }
            });
            assertThat(waitForLockWait())
                    .as("cube update should wait on the cube row lock held by the other transaction")
                    .isTrue();
            assertThat(blockedUpdate.isDone())
                    .as("cube update must not finish while the cube row is locked")
                    .isFalse();

            releaseRow.countDown();
            lockHolder.get(20, TimeUnit.SECONDS);
            Object result = blockedUpdate.get(20, TimeUnit.SECONDS);
            assertThat(result).isInstanceOf(ConflictException.class);
            assertThat(((ConflictException) result).getMessage())
                    .contains("duplicate dimension or measure name")
                    .contains("shared_name");

            // The concurrent measure is committed once; the conflicting
            // dimension was never inserted and the failed update was not
            // audited as a success.
            assertThat(count(
                    "select count(*) from ana_cube_measure where cube_id = ? and name = 'shared_name'",
                    cube.id())).isEqualTo(1L);
            assertThat(count("select count(*) from ana_cube_measure where cube_id = ?", cube.id()))
                    .isEqualTo(2L);
            assertThat(count("select count(*) from ana_cube_dimension where cube_id = ?", cube.id()))
                    .isEqualTo(1L);
            assertThat(count(
                    "select count(*) from ana_cube_dimension where cube_id = ? and name = 'shared_name'",
                    cube.id())).isZero();
            assertThat(auditRows(jdbcTemplate, "test-admin", "ANA_CUBE_UPDATE", "success")).isEmpty();
        } finally {
            releaseRow.countDown();
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void serialUpdatesEnforceCrossTableNameUniqueness() {
        CubeFixture cube = createCube(
                "cube_serial",
                "Serial cube",
                customersDatasetId,
                List.of(dimension("status_dim", customerFields.get("status"))),
                List.of(measure("customer_count", customerFields.get("id"), "COUNT")));
        UUID statusDimensionId = cube.dimensions().get("status_dim");
        UUID customerCountId = cube.measures().get("customer_count");
        UUID statusField = customerFields.get("status");
        UUID customerNameField = customerFields.get("customer_name");

        // Add a measure named "shared_name".
        ResponseEntity<Map<String, Object>> addedMeasure = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("measures", List.of(
                        measure(customerCountId, "customer_count",
                                customerFields.get("id"), "COUNT", null),
                        measure(null, "shared_name", customerFields.get("balance"), "SUM", null))),
                adminToken);
        assertThat(addedMeasure.getStatusCode()).as("add measure: %s", addedMeasure.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(addedMeasure.getBody()).containsEntry("measureCount", 2);

        // A later request adding a dimension with the same name is rejected.
        ResponseEntity<Map<String, Object>> duplicateDimension = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("dimensions", List.of(
                        dimension(statusDimensionId, "status_dim", statusField, null),
                        dimension(null, "shared_name", customerNameField, null))),
                adminToken);
        assertError(duplicateDimension, HttpStatus.CONFLICT, "conflict");
        assertThat((String) duplicateDimension.getBody().get("message"))
                .contains("duplicate dimension or measure name");
        assertThat(count("select count(*) from ana_cube_dimension where cube_id = ?", cube.id()))
                .isEqualTo(1L);
        assertThat(count("select count(*) from ana_cube_measure where cube_id = ?", cube.id()))
                .isEqualTo(2L);
        assertThat(count(
                "select count(*) from ana_cube_dimension where cube_id = ? and name = 'shared_name'",
                cube.id())).isZero();

        // Name uniqueness is case-insensitive across the two tables.
        ResponseEntity<Map<String, Object>> caseVariant = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("dimensions", List.of(
                        dimension(statusDimensionId, "status_dim", statusField, null),
                        dimension(null, "SHARED_NAME", customerNameField, null))),
                adminToken);
        assertError(caseVariant, HttpStatus.CONFLICT, "conflict");

        // A duplicate inside the measures array is rejected as well.
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken);
        UUID sharedMeasureId = idsByName(detail.getBody(), "measures").get("shared_name");
        ResponseEntity<Map<String, Object>> duplicateMeasure = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("measures", List.of(
                        measure(customerCountId, "customer_count",
                                customerFields.get("id"), "COUNT", null),
                        measure(sharedMeasureId, "shared_name",
                                customerFields.get("balance"), "SUM", null),
                        measure(null, "Shared_Name", customerFields.get("balance"), "AVG", null))),
                adminToken);
        assertError(duplicateMeasure, HttpStatus.CONFLICT, "conflict");

        // Renaming the measure releases the name for a dimension added in the
        // same serialized update.
        ResponseEntity<Map<String, Object>> renamedAndAdded = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf(
                        "dimensions", List.of(
                                dimension(statusDimensionId, "status_dim", statusField, null),
                                dimension(null, "shared_name", customerNameField, null)),
                        "measures", List.of(
                                measure(customerCountId, "customer_count",
                                        customerFields.get("id"), "COUNT", null),
                                measure(sharedMeasureId, "renamed_measure",
                                        customerFields.get("balance"), "SUM", null))),
                adminToken);
        assertThat(renamedAndAdded.getStatusCode())
                .as("rename measure and add dimension: %s", renamedAndAdded.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(renamedAndAdded.getBody())
                .containsEntry("dimensionCount", 2)
                .containsEntry("measureCount", 2);
        assertThat(idsByName(renamedAndAdded.getBody(), "dimensions"))
                .containsEntry("status_dim", statusDimensionId)
                .containsKey("shared_name");
        assertThat(idsByName(renamedAndAdded.getBody(), "measures"))
                .containsEntry("customer_count", customerCountId)
                .containsEntry("renamed_measure", sharedMeasureId);
    }

    /**
     * Waits until some database session is blocked on a lock while running a
     * statement against {@code ana_cube}; the blocked cube update uses
     * {@code findByIdForUpdate}, so its statement is the row-lock select.
     */
    private boolean waitForLockWait() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            Integer waiting = jdbcTemplate.queryForObject(
                    "select count(*) from pg_stat_activity where datname = current_database()"
                            + " and wait_event_type = 'Lock' and query ilike '%ana_cube%'",
                    Integer.class);
            if (waiting != null && waiting > 0) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }

    private long count(String sql, Object... args) {
        return AnalyticsTestSupport.count(jdbcTemplate, sql, args);
    }
}
