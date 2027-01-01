package io.github.datagenplorix.commonbase.engine.driver;

import java.util.ArrayList;
import java.util.List;

/**
 * Immutable outcome of one external JDBC driver discovery attempt. It holds
 * diagnostics only: file names, driver class names, versions and sanitized
 * reasons. It never holds a full filesystem path or driver-supplied text.
 *
 * @param configured      whether {@code commonbase.engine.external-drivers.directory}
 *                        was configured
 * @param directoryName   display-only name (the last path segment) of the
 *                        configured directory, or {@code null} when disabled
 * @param directoryStatus result of validating and scanning the directory
 * @param directoryErrors sanitized directory-level error reasons
 * @param families        per-family load results, in declaration order
 * @param failFast        configured fail-fast flag (diagnostic only)
 */
public record ExternalDriverLoadReport(
        boolean configured,
        String directoryName,
        DirectoryStatus directoryStatus,
        List<String> directoryErrors,
        List<FamilyReport> families,
        boolean failFast) {

    public enum DirectoryStatus {
        /** No directory configured; external driver loading is disabled. */
        DISABLED,
        /** Directory scanned and at least one jar inspected. */
        OK,
        /** Directory configured but contains no jar files. */
        EMPTY,
        /** Directory or jar validation failed; nothing was loaded. */
        INVALID
    }

    public enum FamilyStatus {
        LOADED,
        NOT_FOUND,
        FAILED,
        AMBIGUOUS,
        SKIPPED
    }

    /**
     * Result of loading one driver family.
     *
     * @param family        driver family
     * @param status        load status
     * @param jarFile       display-only jar file name that provides the driver
     *                      (only populated for loaded/failed attempts)
     * @param driverClass   allowed driver class name that was attempted
     * @param driverVersion driver major.minor version when it could be read
     * @param reason        sanitized failure/skip reason
     */
    public record FamilyReport(
            ExternalDriverFamily family,
            FamilyStatus status,
            String jarFile,
            String driverClass,
            String driverVersion,
            String reason) {

        public FamilyReport {
            if (family == null) {
                throw new IllegalArgumentException("family must not be null");
            }
            if (status == null) {
                throw new IllegalArgumentException("status must not be null");
            }
        }
    }

    public ExternalDriverLoadReport {
        directoryErrors = directoryErrors == null ? List.of() : List.copyOf(directoryErrors);
        families = families == null ? List.of() : List.copyOf(families);
    }

    /**
     * @return whether directory validation failed or a driver family failed to
     *         load (ambiguous/duplicate jars and class loading errors count;
     *         an optional driver that is simply not installed does not)
     */
    public boolean hasErrors() {
        if (directoryStatus == DirectoryStatus.INVALID) {
            return true;
        }
        return families.stream().anyMatch(family -> family.status() == FamilyStatus.FAILED
                || family.status() == FamilyStatus.AMBIGUOUS);
    }

    /**
     * @return sanitized reasons suitable for the fail-fast exception message
     */
    public List<String> failureReasons() {
        List<String> reasons = new ArrayList<>(directoryErrors);
        for (FamilyReport family : families) {
            if (family.status() == FamilyStatus.FAILED || family.status() == FamilyStatus.AMBIGUOUS) {
                String detail = family.reason() == null ? family.status().name().toLowerCase(java.util.Locale.ROOT)
                        : family.reason();
                reasons.add(family.family().displayName() + ": " + detail);
            }
        }
        return List.copyOf(reasons);
    }
}
