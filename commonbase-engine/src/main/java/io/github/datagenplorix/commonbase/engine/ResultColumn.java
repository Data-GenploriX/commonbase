package io.github.datagenplorix.commonbase.engine;

/**
 * Metadata of one result column.
 *
 * @param name     result column label
 * @param typeName vendor type name reported by the driver
 * @param jdbcType {@link java.sql.Types} constant
 * @param masked   whether a masking policy applies to the column values
 */
public record ResultColumn(String name, String typeName, int jdbcType, boolean masked) {

    public ResultColumn {
        name = name == null ? "" : name;
        typeName = typeName == null ? "" : typeName;
    }

    public ResultColumn withMasked(boolean masked) {
        return new ResultColumn(name, typeName, jdbcType, masked);
    }
}
