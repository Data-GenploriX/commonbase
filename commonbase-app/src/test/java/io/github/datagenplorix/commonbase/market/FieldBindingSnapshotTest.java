package io.github.datagenplorix.commonbase.market;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinition;
import io.github.datagenplorix.commonbase.analytics.query.DatasetFieldBinding;
import io.github.datagenplorix.commonbase.analytics.query.PhysicalColumnRef;
import io.github.datagenplorix.commonbase.market.product.FieldBindingSnapshot;

/**
 * Pure unit tests for the version-2 product binding envelope: the approved
 * field binding, ordered physical sources, resolved column names and the
 * version-level base/execution fingerprint.
 */
class FieldBindingSnapshotTest {

    private static final UUID DATASET_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ASSET_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID PHYSICAL_ASSET_ID = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID FIELD_ID = UUID.fromString("00000000-0000-0000-0000-000000000010");
    private static final UUID SOURCE_COLUMN_ID = UUID.fromString("00000000-0000-0000-0000-000000000020");
    private static final UUID PHYSICAL_EMAIL_ID = UUID.fromString("00000000-0000-0000-0000-000000000021");
    private static final UUID PHYSICAL_PHONE_ID = UUID.fromString("00000000-0000-0000-0000-000000000022");
    private static final UUID MATERIALIZED_ASSET_ID = UUID.fromString("00000000-0000-0000-0000-000000000030");
    private static final UUID MATERIALIZED_COLUMN_ID = UUID.fromString("00000000-0000-0000-0000-000000000031");

    private static final String MODEL_SQL = "select id, name as customer_name, email from analytics_sample.customers";
    private static final String WIDE_SQL = "select id, name as customer_name, email from analytics_sample.customers";

    @Test
    void physicalBaseSnapshotFreezesExistingBindingsWithoutChangingDeliveryScope() {
        DatasetDefinition definition = definition("PHYSICAL_TABLE", null, null, null, null, null, null,
                List.of(new DatasetFieldBinding(
                        FIELD_ID, "customer_email", SOURCE_COLUMN_ID.toString(), "email", "email",
                        "VARCHAR(128)", "VARCHAR(128)", 1, true, List.of())));
        DatasetDefinition renamed = definition("PHYSICAL_TABLE", null, null, null, null, null, null,
                List.of(new DatasetFieldBinding(
                        FIELD_ID, "customer_email", SOURCE_COLUMN_ID.toString(), "email", "email",
                        "VARCHAR(128)", "VARCHAR(128)", 1, true, List.of())),
                "Customers renamed", "Renamed description");

        FieldBindingSnapshot.VersionSnapshot frozen = FieldBindingSnapshot.freeze(definition, List.of(FIELD_ID));
        String raw = FieldBindingSnapshot.encode(frozen);
        JsonNode json = readTree(raw);
        assertThat(json.get("schemaVersion").asInt()).isEqualTo(2);
        assertThat(json.get("binding").get("assetType").asString()).isEqualTo("PHYSICAL_TABLE");
        assertThat(json.get("binding").get("assetId").asString()).isEqualTo(ASSET_ID.toString());
        assertThat(json.get("binding").get("executionSourceId").isNull()).isTrue();
        assertThat(json.get("binding").get("bindingFingerprint").asString()).hasSize(64);
        JsonNode field = json.get("fields").get(0);
        assertThat(field.get("physicalSources").isArray()).isTrue();
        assertThat(field.get("physicalSources").size()).isZero();
        assertThat(field.get("resolvedColumnName").asString()).isEqualTo("email");

        FieldBindingSnapshot.Check unchanged = FieldBindingSnapshot.check(raw, List.of(FIELD_ID), definition);
        assertThat(unchanged.valid()).isTrue();
        assertThat(unchanged.bindings()).hasSize(1);
        assertThat(FieldBindingSnapshot.encode(frozen)).isEqualTo(raw);

        // Dataset/product name and description are not part of the approved binding.
        assertThat(FieldBindingSnapshot.check(raw, List.of(FIELD_ID), renamed).valid()).isTrue();
    }

    @Test
    void logicalModelSnapshotFreezesPhysicalSourcesAndExecutionBinding() {
        DatasetDefinition definition = modelDefinition(11L, MODEL_SQL, PHYSICAL_EMAIL_ID, "email");
        FieldBindingSnapshot.VersionSnapshot frozen = FieldBindingSnapshot.freeze(definition, List.of(FIELD_ID));
        String raw = FieldBindingSnapshot.encode(frozen);
        JsonNode field = readTree(raw).get("fields").get(0);
        assertThat(field.get("physicalSources").size()).isEqualTo(1);
        assertThat(field.get("physicalSources").get(0).get("assetId").asString())
                .isEqualTo(PHYSICAL_ASSET_ID.toString());
        assertThat(field.get("physicalSources").get(0).get("columnId").asString())
                .isEqualTo(PHYSICAL_EMAIL_ID.toString());
        assertThat(field.get("resolvedColumnName").asString()).isEqualTo("email");
        assertThat(FieldBindingSnapshot.check(raw, List.of(FIELD_ID), definition).valid()).isTrue();

        // Only model/asset names/descriptions changed: the snapshot stays valid.
        DatasetDefinition renamed = definition("LOGICAL_MODEL", 11L, MODEL_SQL, null, null, null, null,
                List.of(new DatasetFieldBinding(FIELD_ID, "customer_email", SOURCE_COLUMN_ID.toString(),
                        "email", "email", "VARCHAR(128)", "VARCHAR(128)", 1, true,
                        List.of(new PhysicalColumnRef(PHYSICAL_ASSET_ID, PHYSICAL_EMAIL_ID)))),
                "Renamed model", "Renamed description");
        assertThat(FieldBindingSnapshot.check(raw, List.of(FIELD_ID), renamed).valid()).isTrue();

        // Lineage remap: same model field, different physical source.
        DatasetDefinition remapped = modelDefinition(11L, MODEL_SQL, PHYSICAL_PHONE_ID, "email");
        assertMismatch(raw, remapped, "physical_source_mismatch");

        // The resolved SQL column name used for the model output changed.
        DatasetDefinition renamedColumn = definition("LOGICAL_MODEL", 11L, MODEL_SQL, null, null, null, null,
                List.of(new DatasetFieldBinding(FIELD_ID, "customer_email", SOURCE_COLUMN_ID.toString(),
                        "mail", "mail", "VARCHAR(128)", "VARCHAR(128)", 1, true,
                        List.of(new PhysicalColumnRef(PHYSICAL_ASSET_ID, PHYSICAL_EMAIL_ID)))));
        assertMismatch(raw, renamedColumn, "physical_source_mismatch");

        // definitionSql and execution source are version-level execution binding.
        assertMismatch(raw, modelDefinition(11L, MODEL_SQL + " where 1 = 1", PHYSICAL_EMAIL_ID, "email"),
                "model_binding_mismatch");
        assertMismatch(raw, modelDefinition(12L, MODEL_SQL, PHYSICAL_EMAIL_ID, "email"),
                "model_binding_mismatch");

        // The original four field checks keep their reason.
        DatasetDefinition aliased = definition("LOGICAL_MODEL", 11L, MODEL_SQL, null, null, null, null,
                List.of(new DatasetFieldBinding(FIELD_ID, "renamed_alias", SOURCE_COLUMN_ID.toString(),
                        "email", "email", "VARCHAR(128)", "VARCHAR(128)", 1, true,
                        List.of(new PhysicalColumnRef(PHYSICAL_ASSET_ID, PHYSICAL_EMAIL_ID)))));
        assertMismatch(raw, aliased, "binding_mismatch");
    }

    @Test
    void wideTableSnapshotFreezesTargetDefinitionAndMaterializedState() {
        DatasetDefinition definition = wideDefinition("wide_a", MATERIALIZED_ASSET_ID, MATERIALIZED_COLUMN_ID,
                WIDE_SQL, "customer_name");
        FieldBindingSnapshot.VersionSnapshot frozen = FieldBindingSnapshot.freeze(definition, List.of(FIELD_ID));
        String raw = FieldBindingSnapshot.encode(frozen);
        FieldBindingSnapshot.Check valid = FieldBindingSnapshot.check(raw, List.of(FIELD_ID), definition);
        assertThat(valid.valid()).isTrue();

        // Rebuilding the same target with the same configuration keeps the snapshot valid.
        DatasetDefinition sameRebuild = wideDefinition("wide_a", MATERIALIZED_ASSET_ID, MATERIALIZED_COLUMN_ID,
                WIDE_SQL, "customer_name");
        assertThat(FieldBindingSnapshot.check(raw, List.of(FIELD_ID), sameRebuild).valid()).isTrue();
        assertThat(FieldBindingSnapshot.encode(FieldBindingSnapshot.freeze(sameRebuild, List.of(FIELD_ID))))
                .isEqualTo(raw);

        // Changing the target table / materialized asset / definition SQL invalidates.
        assertMismatch(raw, wideDefinition("wide_b", MATERIALIZED_ASSET_ID, MATERIALIZED_COLUMN_ID,
                WIDE_SQL, "customer_name"), "model_binding_mismatch");
        assertMismatch(raw, wideDefinition("wide_a", UUID.randomUUID(), MATERIALIZED_COLUMN_ID,
                WIDE_SQL, "customer_name"), "model_binding_mismatch");
        assertMismatch(raw, wideDefinition("wide_a", MATERIALIZED_ASSET_ID, MATERIALIZED_COLUMN_ID,
                WIDE_SQL + " where 1 = 1", "customer_name"), "model_binding_mismatch");

        // The materialized target column is part of the ordered physical sources.
        DatasetDefinition retargetedColumn = wideDefinition("wide_a", MATERIALIZED_ASSET_ID, UUID.randomUUID(),
                WIDE_SQL, "customer_name");
        assertMismatch(raw, retargetedColumn, "physical_source_mismatch");
    }

    @Test
    void legacyMalformedAndIncompleteSnapshotsFailClosed() {
        DatasetDefinition definition = modelDefinition(11L, MODEL_SQL, PHYSICAL_EMAIL_ID, "email");
        FieldBindingSnapshot.VersionSnapshot frozen = FieldBindingSnapshot.freeze(definition, List.of(FIELD_ID));
        String raw = FieldBindingSnapshot.encode(frozen);

        // Old bare-array JSON with the matching field list is legacy, not silently accepted.
        String legacy = "[{\"fieldId\":\"" + FIELD_ID + "\",\"fieldName\":\"customer_email\","
                + "\"sourceColumnId\":\"" + SOURCE_COLUMN_ID + "\",\"dataType\":\"VARCHAR(128)\"}]";
        FieldBindingSnapshot.Check legacyCheck =
                FieldBindingSnapshot.check(legacy, List.of(FIELD_ID), definition);
        assertThat(legacyCheck.valid()).isFalse();
        assertThat(legacyCheck.reason()).isEqualTo("binding_snapshot_legacy");
        assertThat(legacyCheck.message()).contains("legacy").contains("resubmit");

        // Legacy arrays still report the historical field-list/order errors.
        assertThat(FieldBindingSnapshot.check("[]", List.of(FIELD_ID), definition).reason())
                .isEqualTo("binding_snapshot_invalid");
        assertThat(FieldBindingSnapshot.check(legacy, List.of(UUID.randomUUID()), definition).reason())
                .isEqualTo("binding_snapshot_invalid");
        assertThat(FieldBindingSnapshot.check(legacy, List.of(UUID.randomUUID()), definition).message())
                .contains("does not match its field list");

        assertThat(FieldBindingSnapshot.check(null, List.of(FIELD_ID), definition).reason())
                .isEqualTo("binding_snapshot_missing");
        assertThat(FieldBindingSnapshot.check("  ", List.of(FIELD_ID), definition).reason())
                .isEqualTo("binding_snapshot_missing");
        FieldBindingSnapshot.Check malformed =
                FieldBindingSnapshot.check("not-json", List.of(FIELD_ID), definition);
        assertThat(malformed.reason()).isEqualTo("binding_snapshot_invalid");
        assertThat(malformed.message()).contains("malformed").contains("resubmit");

        // New envelope with the same field list but different order is invalid.
        String wrongOrder = raw.replace(FIELD_ID.toString(), UUID.randomUUID().toString());
        FieldBindingSnapshot.Check wrongOrderCheck =
                FieldBindingSnapshot.check(wrongOrder, List.of(FIELD_ID), definition);
        assertThat(wrongOrderCheck.reason()).isEqualTo("binding_snapshot_invalid");
        assertThat(wrongOrderCheck.message()).contains("does not match its field list");

        // A schema-v2 envelope lacking the new structural data is invalid, never accepted.
        String missingBinding = "{\"schemaVersion\":2,\"fields\":"
                + readTree(raw).get("fields") + "}";
        assertThat(FieldBindingSnapshot.check(missingBinding, List.of(FIELD_ID), definition).reason())
                .isEqualTo("binding_snapshot_invalid");
        String missingPhysicalSources = raw.replace("\"physicalSources\":[{"
                + "\"assetId\":\"" + PHYSICAL_ASSET_ID + "\",\"columnId\":\"" + PHYSICAL_EMAIL_ID + "\"}],", "");
        assertThat(missingPhysicalSources).isNotEqualTo(raw);
        assertThat(FieldBindingSnapshot.check(missingPhysicalSources, List.of(FIELD_ID), definition).reason())
                .isEqualTo("binding_snapshot_invalid");
    }

    @Test
    void fingerprintCoversOrderedPhysicalSources() {
        DatasetDefinition first = definition("LOGICAL_MODEL", 11L, MODEL_SQL, null, null, null, null,
                List.of(fieldWithSources(List.of(
                        new PhysicalColumnRef(PHYSICAL_ASSET_ID, PHYSICAL_EMAIL_ID),
                        new PhysicalColumnRef(PHYSICAL_ASSET_ID, PHYSICAL_PHONE_ID)))));
        DatasetDefinition reordered = definition("LOGICAL_MODEL", 11L, MODEL_SQL, null, null, null, null,
                List.of(fieldWithSources(List.of(
                        new PhysicalColumnRef(PHYSICAL_ASSET_ID, PHYSICAL_PHONE_ID),
                        new PhysicalColumnRef(PHYSICAL_ASSET_ID, PHYSICAL_EMAIL_ID)))));
        String raw = FieldBindingSnapshot.encode(FieldBindingSnapshot.freeze(first, List.of(FIELD_ID)));
        assertThat(FieldBindingSnapshot.check(raw, List.of(FIELD_ID), first).valid()).isTrue();
        FieldBindingSnapshot.Check check =
                FieldBindingSnapshot.check(raw, List.of(FIELD_ID), reordered);
        assertThat(check.valid()).isFalse();
        assertThat(check.reason()).isEqualTo("physical_source_mismatch");
    }

    private static DatasetFieldBinding fieldWithSources(List<PhysicalColumnRef> sources) {
        return new DatasetFieldBinding(FIELD_ID, "customer_email", SOURCE_COLUMN_ID.toString(),
                "email", "email", "VARCHAR(128)", "VARCHAR(128)", 1, true, sources);
    }

    private static DatasetDefinition modelDefinition(
            long executionSourceId, String definitionSql, UUID physicalColumnId, String physicalColumnName) {
        return definition("LOGICAL_MODEL", executionSourceId, definitionSql, null, null, null, null,
                List.of(new DatasetFieldBinding(FIELD_ID, "customer_email", SOURCE_COLUMN_ID.toString(),
                        "email", physicalColumnName, "VARCHAR(128)", "VARCHAR(128)", 1, true,
                        List.of(new PhysicalColumnRef(PHYSICAL_ASSET_ID, physicalColumnId)))));
    }

    private static DatasetDefinition wideDefinition(
            String targetTable, UUID materializedAssetId, UUID materializedColumnId,
            String definitionSql, String materializedColumnName) {
        List<PhysicalColumnRef> sources = new ArrayList<>();
        sources.add(new PhysicalColumnRef(PHYSICAL_ASSET_ID, PHYSICAL_EMAIL_ID));
        sources.add(new PhysicalColumnRef(materializedAssetId, materializedColumnId));
        return definition("WIDE_TABLE", null, definitionSql, materializedAssetId, 11L,
                "ana_model_tgt", targetTable,
                List.of(new DatasetFieldBinding(FIELD_ID, "customer_email", SOURCE_COLUMN_ID.toString(),
                        "customer_name", materializedColumnName, "VARCHAR(128)", "VARCHAR(128)", 1, true,
                        sources)));
    }

    private static DatasetDefinition definition(
            String assetType, Long executionSourceId, String definitionSql, UUID materializedAssetId,
            Long targetSourceId, String targetSchemaName, String targetTableName,
            List<DatasetFieldBinding> fields) {
        return definition(assetType, executionSourceId, definitionSql, materializedAssetId,
                targetSourceId, targetSchemaName, targetTableName, fields, "Customers", "Customer dataset");
    }

    private static DatasetDefinition definition(
            String assetType, Long executionSourceId, String definitionSql, UUID materializedAssetId,
            Long targetSourceId, String targetSchemaName, String targetTableName,
            List<DatasetFieldBinding> fields, String name, String description) {
        Map<UUID, DatasetFieldBinding> byId = new LinkedHashMap<>();
        for (DatasetFieldBinding field : fields) {
            byId.put(field.fieldId(), field);
        }
        boolean wide = "WIDE_TABLE".equals(assetType);
        return new DatasetDefinition(
                DATASET_ID,
                "binding_test_ds",
                name,
                true,
                ASSET_ID,
                "binding-test-asset",
                "Binding test asset",
                assetType,
                11L,
                "Binding test source",
                "POSTGRESQL",
                wide ? targetSchemaName : "analytics_sample",
                wide ? targetTableName : "customers",
                true,
                true,
                "relation",
                executionSourceId,
                definitionSql,
                materializedAssetId,
                targetSourceId,
                targetSchemaName,
                targetTableName,
                List.copyOf(fields),
                byId);
    }

    private static void assertMismatch(String raw, DatasetDefinition definition, String reason) {
        FieldBindingSnapshot.Check check = FieldBindingSnapshot.check(raw, List.of(FIELD_ID), definition);
        assertThat(check.valid()).as("reason for %s", reason).isFalse();
        assertThat(check.reason()).isEqualTo(reason);
        assertThat(check.message()).contains("reason=" + reason).contains("resubmit");
    }

    private static JsonNode readTree(String raw) {
        return JsonMapper.builderWithJackson2Defaults().build().readTree(raw);
    }
}
