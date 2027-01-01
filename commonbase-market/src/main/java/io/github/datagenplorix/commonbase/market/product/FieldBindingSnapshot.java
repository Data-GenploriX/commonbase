package io.github.datagenplorix.commonbase.market.product;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

import io.github.datagenplorix.commonbase.analytics.query.DatasetDefinition;
import io.github.datagenplorix.commonbase.analytics.query.DatasetFieldBinding;
import io.github.datagenplorix.commonbase.analytics.query.PhysicalColumnRef;
import io.github.datagenplorix.commonbase.market.common.MarketJson;

/**
 * Frozen delivery scope of one product version ({@code mkt_product_version.field_bindings}).
 *
 * <p>Schema version 2 is an envelope that freezes both the approved fields and
 * the execution binding that produced them:</p>
 * <ul>
 *   <li>{@code binding} — a stable digest of the resolved base binding
 *       ({@code assetType}/{@code assetId}, and for logical models the
 *       execution source plus normalized {@code definitionSql}; for wide
 *       tables the target configuration, materialized asset and target
 *       relation); and</li>
 *   <li>{@code fields} — in product field order, the existing
 *       {@code fieldId}/{@code fieldName}/{@code sourceColumnId}/{@code dataType}
 *       plus the ordered physical source columns and the resolved column names
 *       used by the generated SQL for model/wide-table bases.</li>
 * </ul>
 *
 * <p>The legacy format is a bare JSON array of field objects. Legacy
 * snapshots have no physical-source or execution-binding fingerprint and are
 * therefore fail-closed ({@code binding_snapshot_legacy}) until the product is
 * resubmitted and republished, which writes a schema-version-2 envelope. A
 * schema-version-2 snapshot missing any of the new structural data is also
 * fail-closed ({@code binding_snapshot_invalid}).</p>
 *
 * <p>Physical-table/view base behavior is unchanged: their base fingerprint
 * covers only {@code assetType}/{@code assetId}, their per-field
 * {@code physicalSources} list is empty and their resolved column names are
 * recorded but not compared. For model and wide-table bases the check fails
 * closed when the execution binding/target changes
 * ({@code model_binding_mismatch}) or when a field's physical sources/resolved
 * columns change ({@code physical_source_mismatch}).</p>
 *
 * <p>Name and description edits do not invalidate a snapshot: only the stable
 * identifiers, SQL digest, target configuration and physical bindings above
 * are part of the fingerprint. The snapshot is immutable: nothing updates it
 * after submit.</p>
 */
public record FieldBindingSnapshot(
        UUID fieldId,
        String fieldName,
        String sourceColumnId,
        String dataType,
        List<PhysicalSource> physicalSources,
        String resolvedColumnName,
        String resolvedColumnPhysicalName) {

    /** Current snapshot envelope schema version written by {@link #freeze}. */
    public static final int SCHEMA_VERSION = 2;

    public FieldBindingSnapshot {
        physicalSources = physicalSources == null ? null : List.copyOf(physicalSources);
    }

    /** One frozen physical governance column (asset UUID + column UUID). */
    public record PhysicalSource(String assetId, String columnId) {

        public PhysicalSource {
            if (assetId == null || assetId.isBlank() || columnId == null || columnId.isBlank()) {
                throw new IllegalArgumentException("physical source assetId and columnId are required");
            }
        }
    }

    /**
     * Stable base/execution binding of a long-lived product version. The
     * components are stored for diagnostics and audited review; the
     * {@code bindingFingerprint} is the SHA-256 digest compared by
     * {@link #check}.
     */
    public record BaseBinding(
            String assetType,
            String assetId,
            String sourceType,
            Long executionSourceId,
            String definitionSqlDigest,
            Long targetSourceId,
            String targetSchemaName,
            String targetTableName,
            String materializedAssetId,
            Long materializedSourceId,
            String materializedSchemaName,
            String materializedPhysicalName,
            String bindingFingerprint) {
    }

    /** Version-level envelope stored in {@code field_bindings}. */
    public record VersionSnapshot(
            int schemaVersion,
            BaseBinding binding,
            List<FieldBindingSnapshot> fields) {

        public VersionSnapshot {
            fields = fields == null ? null : List.copyOf(fields);
        }
    }

    /**
     * Result of checking a stored binding snapshot against the version's field
     * IDs and the current dataset definition.
     *
     * @param valid    whether the snapshot is present, well-formed and matches
     *                 the current dataset/binding
     * @param reason   stable reason code for audit details
     *                 ({@code binding_snapshot_missing},
     *                 {@code binding_snapshot_invalid},
     *                 {@code binding_snapshot_legacy},
     *                 {@code dataset_field_missing}, {@code binding_mismatch},
     *                 {@code physical_source_mismatch},
     *                 {@code model_binding_mismatch}); {@code null} when valid
     * @param message  human-readable explanation (safe: field IDs/aliases and
     *                 reason codes only, never physical column names or data
     *                 values) that includes the reason code and asks to
     *                 resubmit/republish; {@code null} when valid
     * @param bindings decoded field bindings in version order; empty when
     *                 invalid
     */
    public record Check(
            boolean valid,
            String reason,
            String message,
            List<FieldBindingSnapshot> bindings) {

        private static Check ok(List<FieldBindingSnapshot> bindings) {
            return new Check(true, null, null, List.copyOf(bindings));
        }

        private static Check invalid(String reason, String message) {
            return new Check(false, reason, message, List.of());
        }
    }

    /**
     * Freezes the current bindings of the allowed field IDs (in order), plus
     * the current resolved base/execution binding. The caller must already
     * have validated that every field exists and is usable.
     */
    public static VersionSnapshot freeze(DatasetDefinition definition, List<UUID> fieldIds) {
        List<FieldBindingSnapshot> bindings = new ArrayList<>(fieldIds.size());
        for (UUID fieldId : fieldIds) {
            DatasetFieldBinding field = definition.fieldsById().get(fieldId);
            if (field == null) {
                throw new IllegalArgumentException("field does not belong to dataset: " + fieldId);
            }
            List<PhysicalSource> physicalSources = new ArrayList<>();
            for (PhysicalColumnRef ref : field.physicalSourceColumns()) {
                physicalSources.add(new PhysicalSource(ref.assetId().toString(), ref.columnId().toString()));
            }
            bindings.add(new FieldBindingSnapshot(
                    field.fieldId(),
                    field.name(),
                    field.sourceColumnId(),
                    field.fieldDataType(),
                    List.copyOf(physicalSources),
                    field.sourceColumnName(),
                    field.sourceColumnPhysicalName()));
        }
        return new VersionSnapshot(SCHEMA_VERSION, baseBinding(definition), List.copyOf(bindings));
    }

    public static String encode(VersionSnapshot snapshot) {
        return MarketJson.encode(snapshot == null ? null : snapshot);
    }

    /**
     * Validates a stored snapshot for the version's allowed field IDs against
     * the current dataset definition and resolved execution binding.
     *
     * <p>Checks run in a stable order so the first reported reason identifies
     * the approved scope that changed:</p>
     * <ol>
     *   <li>legacy/malformed/missing structural data;</li>
     *   <li>base/execution binding fingerprint
     *       ({@code model_binding_mismatch} for model/wide-table bases,
     *       {@code physical_source_mismatch} for a changed physical base);</li>
     *   <li>field list order, membership and the original
     *       name/sourceColumnId/dataType checks ({@code binding_mismatch});</li>
     *   <li>ordered physical source columns and, for model/wide-table bases,
     *       the resolved column names ({@code physical_source_mismatch}).</li>
     * </ol>
     */
    public static Check check(String raw, List<UUID> expectedFieldIds, DatasetDefinition definition) {
        if (raw == null || raw.isBlank()) {
            return Check.invalid(
                    "binding_snapshot_missing",
                    "product version has no field binding snapshot (legacy or empty snapshot);"
                            + " reason=binding_snapshot_missing; resubmit and republish the product");
        }
        JsonNode tree;
        try {
            tree = MarketJson.decode(raw, new TypeReference<JsonNode>() {
            });
        } catch (RuntimeException exception) {
            return malformed("malformed");
        }
        if (tree == null || tree.isNull()) {
            return malformed("malformed");
        }
        if (tree.isArray()) {
            return checkLegacyArray(tree, expectedFieldIds);
        }
        if (!tree.isObject()) {
            return malformed("malformed");
        }
        VersionSnapshot snapshot;
        try {
            snapshot = MarketJson.decode(raw, new TypeReference<VersionSnapshot>() {
            });
        } catch (RuntimeException exception) {
            return malformed("malformed");
        }
        if (snapshot == null
                || snapshot.schemaVersion() != SCHEMA_VERSION
                || snapshot.binding() == null
                || isBlank(snapshot.binding().bindingFingerprint())
                || snapshot.fields() == null) {
            return invalidStructure();
        }
        for (FieldBindingSnapshot binding : snapshot.fields()) {
            if (binding == null
                    || binding.fieldId() == null
                    || binding.fieldName() == null
                    || binding.sourceColumnId() == null
                    || binding.physicalSources() == null
                    || binding.physicalSources().stream().anyMatch(Objects::isNull)) {
                return invalidStructure();
            }
        }

        List<UUID> expected = expectedFieldIds == null ? List.of() : expectedFieldIds;
        if (snapshot.fields().size() != expected.size()) {
            return Check.invalid(
                    "binding_snapshot_invalid",
                    "product version field binding snapshot does not match its field list;"
                            + " reason=binding_snapshot_invalid; resubmit and republish the product");
        }
        for (int index = 0; index < snapshot.fields().size(); index++) {
            if (!snapshot.fields().get(index).fieldId().equals(expected.get(index))) {
                return Check.invalid(
                        "binding_snapshot_invalid",
                        "product version field binding snapshot order does not match its field list;"
                                + " reason=binding_snapshot_invalid; resubmit and republish the product");
            }
        }

        BaseBinding currentBase = baseBinding(definition);
        if (!Objects.equals(snapshot.binding().bindingFingerprint(), currentBase.bindingFingerprint())) {
            boolean modelScoped = definition.isModelBased()
                    || isModelAssetType(snapshot.binding().assetType());
            if (modelScoped) {
                return Check.invalid(
                        "model_binding_mismatch",
                        "product version model/wide-table execution binding or target no longer matches"
                                + " the dataset; reason=model_binding_mismatch;"
                                + " resubmit and republish the product");
            }
            return Check.invalid(
                    "physical_source_mismatch",
                    "product version physical source binding no longer matches the dataset;"
                            + " reason=physical_source_mismatch; resubmit and republish the product");
        }

        for (FieldBindingSnapshot fieldSnapshot : snapshot.fields()) {
            DatasetFieldBinding current = definition.fieldsById().get(fieldSnapshot.fieldId());
            if (current == null) {
                return Check.invalid(
                        "dataset_field_missing",
                        "product version field '" + fieldSnapshot.fieldName()
                                + "' no longer belongs to the dataset; reason=dataset_field_missing;"
                                + " resubmit and republish the product");
            }
            boolean nameChanged = !Objects.equals(fieldSnapshot.fieldName(), current.name());
            boolean sourceChanged = !Objects.equals(fieldSnapshot.sourceColumnId(), current.sourceColumnId());
            boolean typeChanged = !Objects.equals(fieldSnapshot.dataType(), current.fieldDataType());
            if (nameChanged || sourceChanged || typeChanged) {
                return Check.invalid(
                        "binding_mismatch",
                        "product version field '" + fieldSnapshot.fieldName()
                                + "' binding no longer matches the dataset (name, source column or data type"
                                + " changed); reason=binding_mismatch; resubmit and republish the product");
            }
            if (!Objects.equals(fieldSnapshot.physicalSources(), currentPhysicalSources(current))) {
                return Check.invalid(
                        "physical_source_mismatch",
                        "product version field '" + fieldSnapshot.fieldName()
                                + "' physical source columns no longer match the dataset;"
                                + " reason=physical_source_mismatch; resubmit and republish the product");
            }
            if (definition.isModelBased()
                    && (!Objects.equals(fieldSnapshot.resolvedColumnName(), current.sourceColumnName())
                            || !Objects.equals(
                                    fieldSnapshot.resolvedColumnPhysicalName(),
                                    current.sourceColumnPhysicalName()))) {
                return Check.invalid(
                        "physical_source_mismatch",
                        "product version field '" + fieldSnapshot.fieldName()
                                + "' resolved column mapping no longer matches the dataset;"
                                + " reason=physical_source_mismatch; resubmit and republish the product");
            }
        }
        return Check.ok(snapshot.fields());
    }

    /**
     * Validates the field list of a legacy bare-array snapshot. A different
     * list/order keeps the historical {@code binding_snapshot_invalid}
     * result; a matching legacy snapshot is fail-closed as
     * {@code binding_snapshot_legacy} because it cannot prove physical source
     * or execution binding.
     */
    private static Check checkLegacyArray(JsonNode array, List<UUID> expectedFieldIds) {
        List<UUID> legacyFieldIds = new ArrayList<>();
        for (JsonNode entry : array) {
            if (entry == null || !entry.isObject()) {
                return malformed("invalid entry");
            }
            String fieldId;
            try {
                fieldId = text(entry, "fieldId");
            } catch (RuntimeException exception) {
                return malformed("invalid entry");
            }
            if (fieldId == null) {
                return malformed("invalid entry");
            }
            try {
                legacyFieldIds.add(UUID.fromString(fieldId));
            } catch (IllegalArgumentException exception) {
                return malformed("invalid entry");
            }
        }
        List<UUID> expected = expectedFieldIds == null ? List.of() : expectedFieldIds;
        if (legacyFieldIds.size() != expected.size()) {
            return Check.invalid(
                    "binding_snapshot_invalid",
                    "product version field binding snapshot does not match its field list;"
                            + " reason=binding_snapshot_invalid; resubmit and republish the product");
        }
        for (int index = 0; index < legacyFieldIds.size(); index++) {
            if (!legacyFieldIds.get(index).equals(expected.get(index))) {
                return Check.invalid(
                        "binding_snapshot_invalid",
                        "product version field binding snapshot order does not match its field list;"
                                + " reason=binding_snapshot_invalid; resubmit and republish the product");
            }
        }
        return Check.invalid(
                "binding_snapshot_legacy",
                "product version field binding snapshot uses the legacy format without physical source"
                        + " or execution binding fingerprint; reason=binding_snapshot_legacy;"
                        + " resubmit and republish the product");
    }

    private static Check malformed(String detail) {
        String suffix = "malformed".equals(detail) ? "malformed" : "malformed (" + detail + ")";
        return Check.invalid(
                "binding_snapshot_invalid",
                "product version field binding snapshot is " + suffix
                        + "; reason=binding_snapshot_invalid; resubmit and republish the product");
    }

    private static Check invalidStructure() {
        return Check.invalid(
                "binding_snapshot_invalid",
                "product version field binding snapshot is missing physical source or execution binding"
                        + " data; reason=binding_snapshot_invalid; resubmit and republish the product");
    }

    private static List<PhysicalSource> currentPhysicalSources(DatasetFieldBinding field) {
        List<PhysicalSource> sources = new ArrayList<>();
        for (PhysicalColumnRef ref : field.physicalSourceColumns()) {
            sources.add(new PhysicalSource(ref.assetId().toString(), ref.columnId().toString()));
        }
        return List.copyOf(sources);
    }

    private static BaseBinding baseBinding(DatasetDefinition definition) {
        String assetType = definition.assetType();
        boolean modelBased = isModelAssetType(assetType);
        boolean wide = "WIDE_TABLE".equals(assetType);
        BaseBinding components = new BaseBinding(
                assetType,
                definition.assetId() == null ? null : definition.assetId().toString(),
                modelBased ? definition.sourceType() : null,
                modelBased && !wide ? definition.executionSourceId() : null,
                modelBased ? sha256(definition.definitionSql()) : null,
                wide ? definition.targetSourceId() : null,
                wide ? definition.targetSchemaName() : null,
                wide ? definition.targetTableName() : null,
                wide && definition.materializedAssetId() != null
                        ? definition.materializedAssetId().toString()
                        : null,
                wide ? definition.sourceId() : null,
                wide ? definition.schemaName() : null,
                wide ? definition.physicalName() : null,
                null);
        return new BaseBinding(
                components.assetType(),
                components.assetId(),
                components.sourceType(),
                components.executionSourceId(),
                components.definitionSqlDigest(),
                components.targetSourceId(),
                components.targetSchemaName(),
                components.targetTableName(),
                components.materializedAssetId(),
                components.materializedSourceId(),
                components.materializedSchemaName(),
                components.materializedPhysicalName(),
                fingerprint(components));
    }

    /**
     * SHA-256 over a length-prefixed canonical form, so field boundaries are
     * unambiguous. Physical bases hash only assetType/assetId; model and
     * wide-table bases additionally hash the execution source, normalized
     * definition SQL digest, target configuration and materialized target.
     */
    private static String fingerprint(BaseBinding binding) {
        StringBuilder canonical = new StringBuilder("commonbase-product-binding-v2");
        append(canonical, binding.assetType());
        append(canonical, binding.assetId());
        append(canonical, binding.sourceType());
        append(canonical, binding.executionSourceId());
        append(canonical, binding.definitionSqlDigest());
        append(canonical, binding.targetSourceId());
        append(canonical, binding.targetSchemaName());
        append(canonical, binding.targetTableName());
        append(canonical, binding.materializedAssetId());
        append(canonical, binding.materializedSourceId());
        append(canonical, binding.materializedSchemaName());
        append(canonical, binding.materializedPhysicalName());
        return sha256(canonical.toString());
    }

    private static void append(StringBuilder canonical, Object value) {
        canonical.append('|');
        if (value == null) {
            canonical.append('-');
            return;
        }
        String text = String.valueOf(value);
        canonical.append(text.length()).append(':').append(text);
    }

    private static String sha256(String value) {
        if (value == null) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static boolean isModelAssetType(String assetType) {
        return "LOGICAL_MODEL".equals(assetType) || "WIDE_TABLE".equals(assetType);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
