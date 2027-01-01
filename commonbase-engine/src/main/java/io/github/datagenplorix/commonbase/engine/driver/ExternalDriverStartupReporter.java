package io.github.datagenplorix.commonbase.engine.driver;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverLoadReport.FamilyReport;

/**
 * Logs the external JDBC driver startup diagnostics.
 *
 * <p>The report intentionally contains only display-only directory names, jar
 * file names, allowed driver class names, versions and sanitized reasons:
 * absolute paths, driver-supplied messages and credentials are never logged.
 * The reporter itself never fails startup; the optional {@code fail-fast}
 * behavior is enforced by {@link ExternalJdbcDriverLoader} before this runner
 * executes.</p>
 */
@Component
public class ExternalDriverStartupReporter implements ApplicationRunner {

    private static final Logger LOGGER = LoggerFactory.getLogger(ExternalDriverStartupReporter.class);

    private final ExternalJdbcDriverLoader loader;

    public ExternalDriverStartupReporter(ExternalJdbcDriverLoader loader) {
        this.loader = loader;
    }

    @Override
    public void run(ApplicationArguments args) {
        report(loader.report());
    }

    void report(ExternalDriverLoadReport report) {
        for (LogEntry entry : describe(report)) {
            switch (entry.level()) {
                case INFO -> LOGGER.info(entry.message());
                case WARN -> LOGGER.warn(entry.message());
                case ERROR -> LOGGER.error(entry.message());
            }
        }
    }

    static List<LogEntry> describe(ExternalDriverLoadReport report) {
        List<LogEntry> lines = new ArrayList<>();
        if (!report.configured()) {
            lines.add(new LogEntry(
                    Level.INFO,
                    "External JDBC drivers are disabled "
                            + "(commonbase.engine.external-drivers.directory is not configured)"));
            return lines;
        }
        String directory = report.directoryName() == null
                ? "configured directory"
                : report.directoryName();
        switch (report.directoryStatus()) {
            case INVALID -> lines.add(new LogEntry(
                    Level.ERROR,
                    "External JDBC drivers: directory '" + directory + "' is invalid: "
                            + String.join("; ", report.directoryErrors())));
            case EMPTY -> lines.add(new LogEntry(
                    Level.WARN,
                    "External JDBC drivers: directory '" + directory + "' contains no jar files"));
            case OK -> lines.add(new LogEntry(
                    Level.INFO,
                    "External JDBC drivers: directory '" + directory + "' scanned "
                            + report.families().size() + " driver families"));
            case DISABLED -> lines.add(new LogEntry(
                    Level.INFO,
                    "External JDBC drivers are disabled"));
        }
        for (FamilyReport family : report.families()) {
            String prefix = "External JDBC driver " + family.family().displayName() + ": ";
            switch (family.status()) {
                case LOADED -> lines.add(new LogEntry(
                        Level.INFO,
                        prefix + "loaded " + family.driverClass() + " " + family.driverVersion()
                                + " from " + family.jarFile()));
                case NOT_FOUND -> lines.add(new LogEntry(
                        Level.WARN,
                        prefix + "not installed (allowed classes: "
                                + String.join(", ", family.family().allowedDriverClasses()) + ")"));
                case SKIPPED -> lines.add(new LogEntry(
                        Level.INFO,
                        prefix + "skipped (" + family.reason() + ")"));
                case FAILED -> lines.add(new LogEntry(
                        Level.ERROR,
                        prefix + "failed (" + family.reason() + ")"
                                + (family.jarFile() == null ? "" : " [" + family.jarFile() + "]")));
                case AMBIGUOUS -> lines.add(new LogEntry(
                        Level.ERROR,
                        prefix + "ambiguous (" + family.reason() + ")"));
            }
        }
        return lines;
    }

    enum Level {
        INFO,
        WARN,
        ERROR
    }

    record LogEntry(Level level, String message) {
    }
}
