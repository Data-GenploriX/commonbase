package io.github.datagenplorix.commonbase.governance.lineage;

/**
 * Origin of a lineage edge. {@code MODEL_MAPPING} and {@code WIDE_TABLE} edges
 * are generated from model field {@code sourceColumnIds}; {@code MANUAL} edges
 * are created and removed through the lineage management API.
 */
public enum LineageOrigin {
    MODEL_MAPPING,
    WIDE_TABLE,
    MANUAL
}
