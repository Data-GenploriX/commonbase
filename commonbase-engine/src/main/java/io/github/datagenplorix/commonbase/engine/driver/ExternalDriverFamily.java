package io.github.datagenplorix.commonbase.engine.driver;

import java.util.List;
import java.util.Set;

/**
 * Hard-coded allow-list of external JDBC driver families.
 *
 * <p>Driver class names are never read from configuration, a request or a
 * JDBC URL. Hive and Spark Thrift share the Hive JDBC driver and therefore
 * one isolated class loader; Impala uses the Cloudera JDBC driver. The newer
 * Cloudera driver class ({@code com.cloudera.impala.jdbc.Driver}, JDBC 4.2) is
 * preferred when a jar contains both names; the legacy JDBC 4.1 class name
 * ({@code com.cloudera.impala.jdbc41.Driver}) is accepted for older
 * operator-supplied drivers. Two jars that both provide an allowed driver
 * class are treated as an ambiguous installation and are not loaded.</p>
 */
public enum ExternalDriverFamily {

    HIVE(
            "HIVE/SPARK",
            List.of("HIVE", "SPARK"),
            List.of("org.apache.hive.jdbc.HiveDriver")),

    IMPALA(
            "IMPALA",
            List.of("IMPALA"),
            List.of(
                    "com.cloudera.impala.jdbc.Driver",
                    "com.cloudera.impala.jdbc41.Driver"));

    private final String displayName;
    private final List<String> sourceTypes;
    private final List<String> allowedDriverClasses;

    ExternalDriverFamily(String displayName, List<String> sourceTypes, List<String> allowedDriverClasses) {
        this.displayName = displayName;
        this.sourceTypes = List.copyOf(sourceTypes);
        this.allowedDriverClasses = List.copyOf(allowedDriverClasses);
    }

    public String displayName() {
        return displayName;
    }

    public List<String> sourceTypes() {
        return sourceTypes;
    }

    public List<String> allowedDriverClasses() {
        return allowedDriverClasses;
    }

    boolean matches(Set<String> jarEntries) {
        for (String className : allowedDriverClasses) {
            if (jarEntries.contains(classEntryName(className))) {
                return true;
            }
        }
        return false;
    }

    static String classEntryName(String className) {
        return className.replace('.', '/') + ".class";
    }
}
