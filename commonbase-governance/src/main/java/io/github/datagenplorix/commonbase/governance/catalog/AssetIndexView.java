package io.github.datagenplorix.commonbase.governance.catalog;

import java.util.List;

/**
 * Primary key / index metadata of a physical asset.
 */
public record AssetIndexView(String name, boolean primaryKey, boolean unique, List<String> columnNames) {
}
