package io.github.datagenplorix.commonbase.analytics.cube;

import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.asMap;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.assertError;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.auditRows;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.get;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.insertColumn;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.insertPhysicalAsset;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.insertPolicy;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.listOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.post;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.put;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.unique;
import static io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.analytics.query.AnalyticsTestSupport;

/**
 * Phase 7 follow-up: cube metadata permission paths for logical-model and
 * wide-table dataset bases.
 *
 * <p>The fixture assets are real governance rows in PostgreSQL: a logical
 * model with {@code execution_source_id}/definition SQL and
 * {@code MODEL_MAPPING} lineage to the physical {@code customers} columns, and
 * a materialized wide table whose physical target table/columns and
 * {@code WIDE_TABLE} lineage mirror a completed materialization. Datasets and
 * cubes are created through the real REST APIs.</p>
 *
 * <p>Denying a physical source column (model lineage, wide-table lineage or the
 * materialized target column) must hide {@code fieldName} in cube detail /
 * create / update responses and reject cube create/update with 403, because the
 * complete {@code QueryBindings.columnPath(DatasetDefinition, ...)} path now
 * includes those physical columns.</p>
 */
class CubeModelBasePermissionIntegrationTest extends Analytics6BIntegrationTestBase {

    private final List<UUID> fixtureDatasets = new ArrayList<>();
    private final List<UUID> fixtureLogicalAssets = new ArrayList<>();
    private final List<UUID> fixtureWideAssets = new ArrayList<>();
    private final List<UUID> fixtureMaterializedAssets = new ArrayList<>();
    private final List<String> createdTables = new ArrayList<>();

    @AfterEach
    void cleanupModelWideFixtures() {
        // Cubes/dashboards bound to the fixture datasets go first (the base
        // teardown of Analytics6BIntegrationTestBase runs after this method).
        for (UUID datasetId : fixtureDatasets) {
            AnalyticsTestSupport.cleanupDataset(jdbcTemplate, datasetId);
        }
        fixtureDatasets.clear();
        for (UUID assetId : fixtureLogicalAssets) {
            cleanupGovernanceAsset(assetId);
        }
        fixtureLogicalAssets.clear();
        // Wide-table assets reference the materialized physical asset; remove
        // the wide table row before its target.
        for (UUID assetId : fixtureWideAssets) {
            cleanupGovernanceAsset(assetId);
        }
        fixtureWideAssets.clear();
        for (UUID assetId : fixtureMaterializedAssets) {
            cleanupGovernanceAsset(assetId);
        }
        fixtureMaterializedAssets.clear();
        for (String table : createdTables) {
            jdbcTemplate.execute("drop table if exists analytics_sample." + table);
        }
        createdTables.clear();
    }

    @Test
    void logicalModelCubeDetailHidesFieldNamesDeniedOnPhysicalSourceColumns() {
        ModelFixture model = createLogicalModelFixture();
        Map<String, UUID> datasetFields = new LinkedHashMap<>();
        UUID datasetId = createModelDataset(model, datasetFields);
        CubeFixture cube = createCube(
                "cube_model_detail",
                "Model cube detail",
                datasetId,
                List.of(
                        dimension("customer_dim", datasetFields.get("customer")),
                        dimension("email_dim", datasetFields.get("email")),
                        dimension("phone_dim", datasetFields.get("phone")),
                        dimension("status_dim", datasetFields.get("status"))),
                List.of(measure("row_count", datasetFields.get("id"), "COUNT")));

        RestrictedUser user = createRestrictedUser("analytics:cube:read");
        // Physical source column DENY reached through MODEL_MAPPING lineage.
        saveUserPolicy(user, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);
        // ROLE subject on another physical source column.
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "ROLE",
                String.valueOf(user.roleId()),
                "COLUMN",
                customerColumns.get("status").toString(),
                "QUERY",
                "DENY",
                null));
        // MASK on a physical source column does not hide the metadata name.
        saveUserPolicy(user, "COLUMN", customerColumns.get("phone"), "QUERY", "MASK", "PARTIAL");

        ResponseEntity<Map<String, Object>> asUser = get(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), user.token());
        assertThat(asUser.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(asUser.getBody())
                .containsEntry("dimensionCount", 4)
                .containsEntry("measureCount", 1)
                .containsEntry("datasetId", datasetId.toString());
        // Dimension/measure ids and names stay; only denied field names vanish.
        assertThat(idsByName(asUser.getBody(), "dimensions"))
                .containsEntry("customer_dim", cube.dimensions().get("customer_dim"))
                .containsEntry("email_dim", cube.dimensions().get("email_dim"))
                .containsEntry("phone_dim", cube.dimensions().get("phone_dim"))
                .containsEntry("status_dim", cube.dimensions().get("status_dim"));
        assertThat(fieldNames(asUser.getBody()))
                .containsEntry("dimension:customer_dim", "customer")
                .containsEntry("dimension:email_dim", null)
                .containsEntry("dimension:phone_dim", "phone")
                .containsEntry("dimension:status_dim", null)
                .containsEntry("measure:row_count", "id");

        // The admin is not a policy subject: every field name is visible.
        ResponseEntity<Map<String, Object>> asAdmin = get(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken);
        assertThat(fieldNames(asAdmin.getBody()))
                .containsEntry("dimension:customer_dim", "customer")
                .containsEntry("dimension:email_dim", "email")
                .containsEntry("dimension:phone_dim", "phone")
                .containsEntry("dimension:status_dim", "status")
                .containsEntry("measure:row_count", "id");
    }

    @Test
    void logicalModelCubeCreateRejectsFieldsDeniedOnPhysicalSourceColumns() {
        ModelFixture model = createLogicalModelFixture();
        Map<String, UUID> datasetFields = new LinkedHashMap<>();
        UUID datasetId = createModelDataset(model, datasetFields);
        UUID emailField = datasetFields.get("email");
        UUID customerField = datasetFields.get("customer");
        UUID idField = datasetFields.get("id");

        // Physical source DENY reached through the model lineage.
        RestrictedUser creator = createRestrictedUser("analytics:cube:create");
        saveUserPolicy(creator, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);
        String deniedCode = unique("cube_model_denied");
        ResponseEntity<Map<String, Object>> denied = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", deniedCode,
                        "name", "Model denied cube",
                        "datasetId", datasetId,
                        "dimensions", List.of(dimension("email_dim", emailField)),
                        "measures", List.of(measure("row_count", idField, "COUNT"))),
                creator.token());
        assertError(denied, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) denied.getBody().get("message"))
                .contains("denied by a data policy")
                .contains(emailField.toString());
        assertThat(count("select count(*) from ana_cube where code = ?", deniedCode)).isZero();
        assertThat(auditRows(jdbcTemplate, creator.username(), "ANA_CUBE_CREATE", "success")).isEmpty();

        // A DENY on the model field segment itself (second path segment) also
        // blocks cube creation.
        RestrictedUser modelFieldDenied = createRestrictedUser("analytics:cube:create");
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "USER",
                String.valueOf(modelFieldDenied.userId()),
                "COLUMN",
                model.columnIds().get("phone").toString(),
                "QUERY",
                "DENY",
                null));
        ResponseEntity<Map<String, Object>> deniedModelField = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", unique("cube_model_field_denied"),
                        "name", "Model field denied cube",
                        "datasetId", datasetId,
                        "dimensions", List.of(dimension("phone_dim", datasetFields.get("phone")))),
                modelFieldDenied.token());
        assertError(deniedModelField, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedModelField.getBody().get("message"))
                .contains("denied by a data policy")
                .contains(datasetFields.get("phone").toString());

        // Creating from allowed fields succeeds.
        ResponseEntity<Map<String, Object>> allowed = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", unique("cube_model_allowed"),
                        "name", "Model allowed cube",
                        "datasetId", datasetId,
                        "dimensions", List.of(dimension("customer_dim", customerField)),
                        "measures", List.of(measure("row_count", idField, "COUNT"))),
                creator.token());
        assertThat(allowed.getStatusCode()).as("allowed model cube: %s", allowed.getBody())
                .isEqualTo(HttpStatus.CREATED);
        cubeIds.add(uuidOf(allowed, "id"));
        assertThat(fieldNames(allowed.getBody()))
                .containsEntry("dimension:customer_dim", "customer")
                .containsEntry("measure:row_count", "id");
        assertThat(auditRows(jdbcTemplate, creator.username(), "ANA_CUBE_CREATE", "success")).hasSize(1);
    }

    @Test
    void logicalModelCubeUpdateRejectsDeniedFieldsAndHidesFieldNamesInResponse() {
        ModelFixture model = createLogicalModelFixture();
        Map<String, UUID> datasetFields = new LinkedHashMap<>();
        UUID datasetId = createModelDataset(model, datasetFields);
        UUID customerField = datasetFields.get("customer");
        UUID emailField = datasetFields.get("email");
        UUID phoneField = datasetFields.get("phone");
        UUID idField = datasetFields.get("id");

        CubeFixture cube = createCube(
                "cube_model_update",
                "Model permission cube",
                datasetId,
                List.of(
                        dimension("customer_dim", customerField),
                        dimension("email_dim", emailField)),
                List.of(measure("row_count", idField, "COUNT")));
        UUID customerDimensionId = cube.dimensions().get("customer_dim");
        UUID emailDimensionId = cube.dimensions().get("email_dim");

        RestrictedUser updater = createRestrictedUser("analytics:cube:read", "analytics:cube:update");
        saveUserPolicy(updater, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);

        // Referencing the denied physical source column (kept dimension) is 403.
        ResponseEntity<Map<String, Object>> deniedUpdate = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf(
                        "name", "Should not be applied",
                        "dimensions", List.of(
                                dimension(customerDimensionId, "customer_dim", customerField, null),
                                dimension(emailDimensionId, "email_dim", emailField, null))),
                updater.token());
        assertError(deniedUpdate, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedUpdate.getBody().get("message"))
                .contains("denied by a data policy")
                .contains(emailField.toString());
        assertThat(count(
                "select count(*) from ana_cube where id = ? and name = 'Model permission cube'",
                cube.id())).isEqualTo(1L);

        // Metadata-only update stays allowed and hides the denied field name.
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf("name", "Updated model cube"),
                updater.token());
        assertThat(updated.getStatusCode()).as("metadata update: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("name", "Updated model cube")
                .containsEntry("dimensionCount", 2)
                .containsEntry("measureCount", 1);
        assertThat(fieldNames(updated.getBody()))
                .containsEntry("dimension:customer_dim", "customer")
                .containsEntry("dimension:email_dim", null)
                .containsEntry("measure:row_count", "id");
        assertThat(fieldNames(get(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken).getBody()))
                .containsEntry("dimension:email_dim", "email");
        assertThat(auditRows(jdbcTemplate, updater.username(), "ANA_CUBE_UPDATE", "success"))
                .hasSize(1);

        // Adding a newly denied physical-source field to a cube without it is
        // rejected as well.
        CubeFixture plainCube = createCube(
                "cube_model_add",
                "Model add cube",
                datasetId,
                List.of(dimension("customer_dim", customerField)),
                List.of(measure("row_count", idField, "COUNT")));
        RestrictedUser adder = createRestrictedUser("analytics:cube:update");
        saveUserPolicy(adder, "COLUMN", customerColumns.get("phone"), "QUERY", "DENY", null);
        ResponseEntity<Map<String, Object>> deniedAdd = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + plainCube.id(),
                mapOf("dimensions", List.of(
                        dimension(plainCube.dimensions().get("customer_dim"),
                                "customer_dim", customerField, null),
                        dimension(null, "phone_dim", phoneField, null))),
                adder.token());
        assertError(deniedAdd, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedAdd.getBody().get("message"))
                .contains("denied by a data policy")
                .contains(phoneField.toString());
        assertThat(count("select count(*) from ana_cube_dimension where cube_id = ?", plainCube.id()))
                .isEqualTo(1L);
    }

    @Test
    void wideTableCubeDetailHidesMaterializedAndLineageDeniedFieldNames() {
        WideFixture wide = createWideTableFixture();
        Map<String, UUID> datasetFields = new LinkedHashMap<>();
        UUID datasetId = createWideDataset(wide, datasetFields);
        CubeFixture cube = createCube(
                "cube_wide_detail",
                "Wide cube detail",
                datasetId,
                List.of(
                        dimension("customer_dim", datasetFields.get("customer")),
                        dimension("phone_dim", datasetFields.get("phone")),
                        dimension("email_dim", datasetFields.get("email"))),
                List.of(measure("row_count", datasetFields.get("id"), "COUNT")));

        RestrictedUser user = createRestrictedUser("analytics:cube:read");
        // Materialized target column DENY (wide-table base + materialized target).
        saveUserPolicy(
                user,
                "COLUMN",
                wide.materializedColumnIds().get("phone"),
                "QUERY",
                "DENY",
                null);
        // Lineage physical source column DENY (wide-table lineage path).
        trackPolicy(insertPolicy(
                jdbcTemplate,
                "ROLE",
                String.valueOf(user.roleId()),
                "COLUMN",
                customerColumns.get("email").toString(),
                "QUERY",
                "DENY",
                null));

        ResponseEntity<Map<String, Object>> asUser = get(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), user.token());
        assertThat(asUser.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(asUser.getBody())
                .containsEntry("dimensionCount", 3)
                .containsEntry("measureCount", 1);
        assertThat(idsByName(asUser.getBody(), "dimensions"))
                .containsEntry("customer_dim", cube.dimensions().get("customer_dim"))
                .containsEntry("phone_dim", cube.dimensions().get("phone_dim"))
                .containsEntry("email_dim", cube.dimensions().get("email_dim"));
        assertThat(fieldNames(asUser.getBody()))
                .containsEntry("dimension:customer_dim", "customer")
                .containsEntry("dimension:phone_dim", null)
                .containsEntry("dimension:email_dim", null)
                .containsEntry("measure:row_count", "id");

        assertThat(fieldNames(get(
                restTemplate, "/api/v1/analytics/cubes/" + cube.id(), adminToken).getBody()))
                .containsEntry("dimension:customer_dim", "customer")
                .containsEntry("dimension:phone_dim", "phone")
                .containsEntry("dimension:email_dim", "email")
                .containsEntry("measure:row_count", "id");
    }

    @Test
    void wideTableCubeCreateAndUpdateRejectMaterializedAndLineageDeniedFields() {
        WideFixture wide = createWideTableFixture();
        Map<String, UUID> datasetFields = new LinkedHashMap<>();
        UUID datasetId = createWideDataset(wide, datasetFields);
        UUID statusField = datasetFields.get("status");
        UUID emailField = datasetFields.get("email");
        UUID phoneField = datasetFields.get("phone");
        UUID customerField = datasetFields.get("customer");
        UUID idField = datasetFields.get("id");

        // Create: physical lineage source column DENY.
        RestrictedUser lineageCreator = createRestrictedUser("analytics:cube:create");
        saveUserPolicy(lineageCreator, "COLUMN", customerColumns.get("email"), "QUERY", "DENY", null);
        String lineageCode = unique("cube_wide_lineage_denied");
        ResponseEntity<Map<String, Object>> lineageDenied = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", lineageCode,
                        "name", "Wide lineage denied cube",
                        "datasetId", datasetId,
                        "dimensions", List.of(dimension("email_dim", emailField))),
                lineageCreator.token());
        assertError(lineageDenied, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) lineageDenied.getBody().get("message"))
                .contains("denied by a data policy")
                .contains(emailField.toString());
        assertThat(count("select count(*) from ana_cube where code = ?", lineageCode)).isZero();
        assertThat(auditRows(jdbcTemplate, lineageCreator.username(), "ANA_CUBE_CREATE", "success"))
                .isEmpty();

        // Create: materialized target column DENY.
        RestrictedUser targetCreator = createRestrictedUser("analytics:cube:create");
        saveUserPolicy(
                targetCreator,
                "COLUMN",
                wide.materializedColumnIds().get("status"),
                "QUERY",
                "DENY",
                null);
        ResponseEntity<Map<String, Object>> targetDenied = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", unique("cube_wide_target_denied"),
                        "name", "Wide target denied cube",
                        "datasetId", datasetId,
                        "dimensions", List.of(dimension("status_dim", statusField))),
                targetCreator.token());
        assertError(targetDenied, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) targetDenied.getBody().get("message"))
                .contains("denied by a data policy")
                .contains(statusField.toString());

        // Allowed physical columns can still create a cube.
        ResponseEntity<Map<String, Object>> allowed = post(
                restTemplate,
                "/api/v1/analytics/cubes",
                mapOf(
                        "code", unique("cube_wide_allowed"),
                        "name", "Wide allowed cube",
                        "datasetId", datasetId,
                        "dimensions", List.of(dimension("customer_dim", customerField)),
                        "measures", List.of(measure("row_count", idField, "COUNT"))),
                lineageCreator.token());
        assertThat(allowed.getStatusCode()).as("allowed wide cube: %s", allowed.getBody())
                .isEqualTo(HttpStatus.CREATED);
        cubeIds.add(uuidOf(allowed, "id"));
        assertThat(fieldNames(allowed.getBody()))
                .containsEntry("dimension:customer_dim", "customer")
                .containsEntry("measure:row_count", "id");

        // Update: adding a dimension denied via the materialized target column.
        CubeFixture cube = createCube(
                "cube_wide_update",
                "Wide permission cube",
                datasetId,
                List.of(dimension("customer_dim", customerField)),
                List.of(measure("row_count", idField, "COUNT")));
        RestrictedUser updater = createRestrictedUser("analytics:cube:read", "analytics:cube:update");
        saveUserPolicy(
                updater,
                "COLUMN",
                wide.materializedColumnIds().get("phone"),
                "QUERY",
                "DENY",
                null);
        ResponseEntity<Map<String, Object>> deniedUpdate = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + cube.id(),
                mapOf(
                        "name", "Should not be applied",
                        "dimensions", List.of(
                                dimension(cube.dimensions().get("customer_dim"),
                                        "customer_dim", customerField, null),
                                dimension(null, "phone_dim", phoneField, null))),
                updater.token());
        assertError(deniedUpdate, HttpStatus.FORBIDDEN, "forbidden");
        assertThat((String) deniedUpdate.getBody().get("message"))
                .contains("denied by a data policy")
                .contains(phoneField.toString());
        assertThat(count(
                "select count(*) from ana_cube where id = ? and name = 'Wide permission cube'",
                cube.id())).isEqualTo(1L);
        assertThat(count("select count(*) from ana_cube_dimension where cube_id = ?", cube.id()))
                .isEqualTo(1L);
        assertThat(auditRows(jdbcTemplate, updater.username(), "ANA_CUBE_UPDATE", "success"))
                .isEmpty();

        // Update metadata on a cube with a lineage-denied field: allowed, and
        // the update response hides that field name.
        CubeFixture hideCube = createCube(
                "cube_wide_hide",
                "Wide hide cube",
                datasetId,
                List.of(
                        dimension("customer_dim", customerField),
                        dimension("email_dim", emailField)),
                List.of(measure("row_count", idField, "COUNT")));
        RestrictedUser metadataUpdater =
                createRestrictedUser("analytics:cube:read", "analytics:cube:update");
        saveUserPolicy(
                metadataUpdater,
                "COLUMN",
                customerColumns.get("email"),
                "QUERY",
                "DENY",
                null);
        ResponseEntity<Map<String, Object>> updated = put(
                restTemplate,
                "/api/v1/analytics/cubes/" + hideCube.id(),
                mapOf("name", "Updated wide cube"),
                metadataUpdater.token());
        assertThat(updated.getStatusCode()).as("metadata update: %s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody())
                .containsEntry("name", "Updated wide cube")
                .containsEntry("dimensionCount", 2)
                .containsEntry("measureCount", 1);
        assertThat(fieldNames(updated.getBody()))
                .containsEntry("dimension:customer_dim", "customer")
                .containsEntry("dimension:email_dim", null)
                .containsEntry("measure:row_count", "id");
    }

    // ------------------------------------------------------------------
    // Governance fixtures
    // ------------------------------------------------------------------

    /** Logical model over analytics_sample.customers with MODEL_MAPPING lineage. */
    private ModelFixture createLogicalModelFixture() {
        UUID modelAssetId = UUID.randomUUID();
        String definitionSql = "select id, name as customer_name, email, phone, balance, status"
                + " from analytics_sample.customers";
        jdbcTemplate.update(
                "insert into gov_asset (id, asset_type, code, name, description, definition_sql,"
                        + " enabled, active, version, created_by, created_at, updated_by, updated_at,"
                        + " execution_source_id) values (?, 'LOGICAL_MODEL', ?, ?, ?, ?, true, true, 0,"
                        + " 'cube-test', current_timestamp, 'cube-test', current_timestamp, ?)",
                modelAssetId,
                unique("cube_model_asset"),
                "Cube model fixture",
                "Phase 7 cube metadata fixture logical model",
                definitionSql,
                sourceId);
        fixtureLogicalAssets.add(modelAssetId);
        Map<String, UUID> columnIds = new LinkedHashMap<>();
        columnIds.put("id", addLogicalColumn(
                modelAssetId, "id", "BIGINT", 1, "MODEL_MAPPING", customerColumns.get("id")));
        columnIds.put("customer_name", addLogicalColumn(
                modelAssetId, "customer_name", "VARCHAR(64)", 2, "MODEL_MAPPING",
                customerColumns.get("name")));
        columnIds.put("email", addLogicalColumn(
                modelAssetId, "email", "VARCHAR(128)", 3, "MODEL_MAPPING",
                customerColumns.get("email")));
        columnIds.put("phone", addLogicalColumn(
                modelAssetId, "phone", "VARCHAR(32)", 4, "MODEL_MAPPING",
                customerColumns.get("phone")));
        columnIds.put("balance", addLogicalColumn(
                modelAssetId, "balance", "NUMERIC(12,2)", 5, "MODEL_MAPPING",
                customerColumns.get("balance")));
        columnIds.put("status", addLogicalColumn(
                modelAssetId, "status", "VARCHAR(16)", 6, "MODEL_MAPPING",
                customerColumns.get("status")));
        return new ModelFixture(modelAssetId, columnIds);
    }

    /**
     * Wide table with a materialized physical target table, materialized
     * asset/columns and WIDE_TABLE lineage from the physical customers columns.
     */
    private WideFixture createWideTableFixture() {
        String targetTable = "cube_wide_" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.execute("create table analytics_sample." + targetTable + " ("
                + "id bigint not null, "
                + "customer_name varchar(64), "
                + "email varchar(128), "
                + "phone varchar(32), "
                + "balance numeric(12,2), "
                + "status varchar(16), "
                + "constraint pk_" + targetTable + " primary key (id))");
        jdbcTemplate.execute("comment on table analytics_sample." + targetTable
                + " is 'Cube wide-table materialized target fixture'");
        jdbcTemplate.execute("comment on column analytics_sample." + targetTable
                + ".id is 'Cube wide fixture id'");
        jdbcTemplate.execute("comment on column analytics_sample." + targetTable
                + ".customer_name is 'Cube wide fixture customer name'");
        jdbcTemplate.execute("comment on column analytics_sample." + targetTable
                + ".email is 'Cube wide fixture email'");
        jdbcTemplate.execute("comment on column analytics_sample." + targetTable
                + ".phone is 'Cube wide fixture phone'");
        jdbcTemplate.execute("comment on column analytics_sample." + targetTable
                + ".balance is 'Cube wide fixture balance'");
        jdbcTemplate.execute("comment on column analytics_sample." + targetTable
                + ".status is 'Cube wide fixture status'");
        createdTables.add(targetTable);

        UUID materializedAssetId = insertPhysicalAsset(
                jdbcTemplate,
                sourceId,
                "PHYSICAL_TABLE",
                "cube-wide-phys",
                "analytics_sample",
                targetTable);
        fixtureMaterializedAssets.add(materializedAssetId);
        Map<String, UUID> materializedColumnIds = new LinkedHashMap<>();
        materializedColumnIds.put("id", insertColumn(
                jdbcTemplate, materializedAssetId, "id", "id", "BIGINT", 1, true));
        materializedColumnIds.put("customer_name", insertColumn(
                jdbcTemplate, materializedAssetId, "customer_name", "customer_name",
                "VARCHAR(64)", 2, true));
        materializedColumnIds.put("email", insertColumn(
                jdbcTemplate, materializedAssetId, "email", "email", "VARCHAR(128)", 3, true));
        materializedColumnIds.put("phone", insertColumn(
                jdbcTemplate, materializedAssetId, "phone", "phone", "VARCHAR(32)", 4, true));
        materializedColumnIds.put("balance", insertColumn(
                jdbcTemplate, materializedAssetId, "balance", "balance", "NUMERIC(12,2)", 5, true));
        materializedColumnIds.put("status", insertColumn(
                jdbcTemplate, materializedAssetId, "status", "status", "VARCHAR(16)", 6, true));

        UUID wideAssetId = UUID.randomUUID();
        String definitionSql = "select id, name as customer_name, email, phone, balance, status"
                + " from analytics_sample.customers";
        jdbcTemplate.update(
                "insert into gov_asset (id, asset_type, code, name, description, definition_sql,"
                        + " target_source_id, target_schema_name, target_table_name, enabled, active,"
                        + " version, created_by, created_at, updated_by, updated_at,"
                        + " materialized_asset_id, materialized_at) values (?, 'WIDE_TABLE', ?, ?, ?, ?,"
                        + " ?, 'analytics_sample', ?, true, true, 0, 'cube-test', current_timestamp,"
                        + " 'cube-test', current_timestamp, ?, current_timestamp)",
                wideAssetId,
                unique("cube_wide_asset"),
                "Cube wide fixture",
                "Phase 7 cube metadata fixture wide table",
                definitionSql,
                sourceId,
                targetTable,
                materializedAssetId);
        fixtureWideAssets.add(wideAssetId);
        Map<String, UUID> columnIds = new LinkedHashMap<>();
        columnIds.put("id", addLogicalColumn(
                wideAssetId, "id", "BIGINT", 1, "WIDE_TABLE", customerColumns.get("id")));
        columnIds.put("customer_name", addLogicalColumn(
                wideAssetId, "customer_name", "VARCHAR(64)", 2, "WIDE_TABLE",
                customerColumns.get("name")));
        columnIds.put("email", addLogicalColumn(
                wideAssetId, "email", "VARCHAR(128)", 3, "WIDE_TABLE",
                customerColumns.get("email")));
        columnIds.put("phone", addLogicalColumn(
                wideAssetId, "phone", "VARCHAR(32)", 4, "WIDE_TABLE",
                customerColumns.get("phone")));
        columnIds.put("balance", addLogicalColumn(
                wideAssetId, "balance", "NUMERIC(12,2)", 5, "WIDE_TABLE",
                customerColumns.get("balance")));
        columnIds.put("status", addLogicalColumn(
                wideAssetId, "status", "VARCHAR(16)", 6, "WIDE_TABLE",
                customerColumns.get("status")));
        return new WideFixture(wideAssetId, materializedAssetId, columnIds, materializedColumnIds);
    }

    private UUID addLogicalColumn(
            UUID assetId,
            String name,
            String dataType,
            int ordinalPosition,
            String origin,
            UUID physicalSourceColumnId) {
        UUID columnId = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into gov_column (id, asset_id, name, physical_name, ordinal_position,"
                        + " data_type, nullable, description, active, created_at, updated_at)"
                        + " values (?, ?, ?, null, ?, ?, true, ?, true, current_timestamp,"
                        + " current_timestamp)",
                columnId,
                assetId,
                name,
                ordinalPosition,
                dataType,
                "Cube model/wide fixture field " + name);
        jdbcTemplate.update(
                "insert into gov_lineage_edge (source_type, source_id, target_type, target_id,"
                        + " origin, description, created_by) values ('COLUMN', ?, 'COLUMN', ?, ?,"
                        + " 'Cube model/wide fixture lineage', 'cube-test')",
                physicalSourceColumnId,
                columnId,
                origin);
        return columnId;
    }

    private UUID createModelDataset(ModelFixture model, Map<String, UUID> datasetFields) {
        UUID datasetId = createDataset(
                "cube_model_ds",
                "Cube model dataset",
                model.assetId(),
                List.of(
                        field("id", model.columnIds().get("id")),
                        field("customer", model.columnIds().get("customer_name")),
                        field("email", model.columnIds().get("email")),
                        field("phone", model.columnIds().get("phone")),
                        field("balance", model.columnIds().get("balance")),
                        field("status", model.columnIds().get("status"))),
                datasetFields);
        fixtureDatasets.add(datasetId);
        return datasetId;
    }

    private UUID createWideDataset(WideFixture wide, Map<String, UUID> datasetFields) {
        UUID datasetId = createDataset(
                "cube_wide_ds",
                "Cube wide dataset",
                wide.assetId(),
                List.of(
                        field("id", wide.columnIds().get("id")),
                        field("customer", wide.columnIds().get("customer_name")),
                        field("email", wide.columnIds().get("email")),
                        field("phone", wide.columnIds().get("phone")),
                        field("status", wide.columnIds().get("status"))),
                datasetFields);
        fixtureDatasets.add(datasetId);
        return datasetId;
    }

    private void cleanupGovernanceAsset(UUID assetId) {
        jdbcTemplate.update(
                "delete from gov_lineage_edge where"
                        + " (source_type = 'COLUMN' and source_id in"
                        + "   (select id from gov_column where asset_id = ?))"
                        + " or (target_type = 'COLUMN' and target_id in"
                        + "   (select id from gov_column where asset_id = ?))",
                assetId,
                assetId);
        jdbcTemplate.update(
                "delete from gov_asset_index where asset_id = ?", assetId);
        jdbcTemplate.update("delete from gov_column where asset_id = ?", assetId);
        jdbcTemplate.update("delete from gov_asset where id = ?", assetId);
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'model' and resource_id = ?",
                assetId.toString());
    }

    private Map<String, String> fieldNames(Map<String, Object> cubeBody) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Object entry : listOf(cubeBody, "dimensions")) {
            Map<String, Object> dimension = asMap(entry);
            result.put("dimension:" + dimension.get("name"), (String) dimension.get("fieldName"));
        }
        for (Object entry : listOf(cubeBody, "measures")) {
            Map<String, Object> measure = asMap(entry);
            result.put("measure:" + measure.get("name"), (String) measure.get("fieldName"));
        }
        return result;
    }

    private long count(String sql, Object... args) {
        return AnalyticsTestSupport.count(jdbcTemplate, sql, args);
    }

    private record ModelFixture(UUID assetId, Map<String, UUID> columnIds) {
    }

    private record WideFixture(
            UUID assetId,
            UUID materializedAssetId,
            Map<String, UUID> columnIds,
            Map<String, UUID> materializedColumnIds) {
    }
}
