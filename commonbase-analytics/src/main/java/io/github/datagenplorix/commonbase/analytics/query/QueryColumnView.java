package io.github.datagenplorix.commonbase.analytics.query;

/**
 * One result column of a controlled query. {@code masked} comes from the
 * engine after applying column-level masking policies.
 */
public record QueryColumnView(String name, String typeName, int jdbcType, boolean masked) {
}
