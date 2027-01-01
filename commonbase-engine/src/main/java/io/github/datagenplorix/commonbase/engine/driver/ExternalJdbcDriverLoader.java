package io.github.datagenplorix.commonbase.engine.driver;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverLoadReport.DirectoryStatus;
import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverLoadReport.FamilyReport;
import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverLoadReport.FamilyStatus;

/**
 * Startup-only loader for operator-supplied Hive, Spark Thrift and Impala JDBC
 * drivers.
 *
 * <p>The default build bundles no big-data JDBC driver. When
 * {@code commonbase.engine.external-drivers.directory} is configured, every
 * direct regular {@code .jar} child of that directory is validated and added
 * to one isolated {@link URLClassLoader} per {@link ExternalDriverFamily}.
 * The child loader's parent is the JDK platform class loader, so the external
 * driver and its dependencies cannot see or conflict with the application's
 * libraries; the driver must be self-contained (a vendor standalone/uber jar
 * or all runtime dependencies in the same directory).</p>
 *
 * <p>Only the hard-coded driver classes in {@link ExternalDriverFamily} are
 * ever loaded by name. A driver found in the external directory is wrapped in
 * an application-visible {@link ExternalDriverShim} and registered with
 * {@link DriverManager}; because that registration is JVM-wide, both the
 * query engines and the governance metadata connectors use the same external
 * driver. There is no ServiceLoader/class-name configuration, no remote
 * download, no recursive scan and no hot reload: the directory is read once
 * during bean creation and the drivers stay registered until shutdown.</p>
 *
 * <p>Safety limits: at most {@value #DEFAULT_MAX_JARS} jars, at most
 * {@value #DEFAULT_MAX_JAR_BYTES} bytes per jar and at most
 * {@value #DEFAULT_MAX_TOTAL_BYTES} bytes in total. Symlinks (both a
 * configured directory that is a symlink and symlinked jar entries), entries
 * that resolve outside the directory, non-regular jar entries and corrupt jars
 * make the whole directory invalid, in which case nothing is loaded.</p>
 */
@Component
public class ExternalJdbcDriverLoader implements DisposableBean, AutoCloseable {

    static final int DEFAULT_MAX_JARS = 32;
    static final long DEFAULT_MAX_JAR_BYTES = 256L * 1024L * 1024L;
    static final long DEFAULT_MAX_TOTAL_BYTES = 512L * 1024L * 1024L;

    private final ExternalDriverProperties properties;
    private final Limits limits;
    private final ExternalDriverLoadReport report;
    private final List<Registration> registrations = new ArrayList<>();
    private boolean closed;

    @Autowired
    public ExternalJdbcDriverLoader(ExternalDriverProperties properties) {
        this(properties, Limits.defaults());
    }

    /**
     * Test seam: allows tests to exercise the jar count and size limits with
     * tiny temporary files without producing hundreds of megabytes.
     */
    static ExternalJdbcDriverLoader create(ExternalDriverProperties properties, Limits limits) {
        return new ExternalJdbcDriverLoader(properties, limits);
    }

    private ExternalJdbcDriverLoader(ExternalDriverProperties properties, Limits limits) {
        this.properties = properties == null ? new ExternalDriverProperties() : properties;
        this.limits = limits == null ? Limits.defaults() : limits;
        this.report = load();
        if (this.properties.isFailFast() && this.report.hasErrors()) {
            close();
            throw new IllegalStateException(
                    "external JDBC driver loading failed: "
                            + String.join("; ", this.report.failureReasons()));
        }
    }

    /**
     * @return immutable diagnostic report of the single startup load attempt
     */
    public ExternalDriverLoadReport report() {
        return report;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (Registration registration : registrations) {
            try {
                DriverManager.deregisterDriver(registration.shim());
            } catch (SQLException ignored) {
                // The driver was already deregistered or the manager refused;
                // closing the isolated loader below is still safe.
            }
            try {
                registration.loader().close();
            } catch (IOException ignored) {
                // Closing a URLClassLoader should not fail; nothing to recover.
            }
        }
        registrations.clear();
    }

    @Override
    public void destroy() {
        close();
    }

    private ExternalDriverLoadReport load() {
        String configured = properties.getDirectory();
        boolean failFast = properties.isFailFast();
        if (configured == null || configured.isBlank()) {
            return new ExternalDriverLoadReport(
                    false,
                    null,
                    DirectoryStatus.DISABLED,
                    List.of(),
                    skippedFamilies("external driver directory is not configured"),
                    failFast);
        }
        String label = labelFor(configured);
        Path directory;
        try {
            directory = Paths.get(configured.trim()).toAbsolutePath().normalize();
        } catch (InvalidPathException exception) {
            return invalid(label, List.of("configured directory is not a valid path"), failFast);
        }
        if (Files.isSymbolicLink(directory)) {
            return invalid(label, List.of("configured directory is a symbolic link"), failFast);
        }
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return invalid(label, List.of("configured directory does not exist"), failFast);
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return invalid(label, List.of("configured path is not a directory"), failFast);
        }
        if (!Files.isReadable(directory)) {
            return invalid(label, List.of("configured directory is not readable"), failFast);
        }
        Path realDirectory;
        try {
            realDirectory = directory.toRealPath();
        } catch (IOException exception) {
            return invalid(label, List.of("configured directory could not be resolved"), failFast);
        }

        List<Path> jarEntries = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path entry : stream) {
                if (entry.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    jarEntries.add(entry);
                }
            }
        } catch (IOException | DirectoryIteratorException exception) {
            return invalid(label, List.of("configured directory could not be listed"), failFast);
        }
        jarEntries.sort(Comparator.comparing(path -> path.getFileName().toString()));
        if (jarEntries.size() > limits.maxJars()) {
            return invalid(
                    label,
                    List.of("too many jar files (limit " + limits.maxJars() + "): found " + jarEntries.size()),
                    failFast);
        }

        List<String> errors = new ArrayList<>();
        List<JarInfo> jars = new ArrayList<>();
        long totalBytes = 0;
        for (Path entry : jarEntries) {
            String name = entry.getFileName().toString();
            if (Files.isSymbolicLink(entry)) {
                errors.add("symbolic links are not allowed: " + name);
                continue;
            }
            if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                errors.add("not a regular jar file: " + name);
                continue;
            }
            try {
                Path realEntry = entry.toRealPath();
                if (!realEntry.startsWith(realDirectory)) {
                    errors.add("jar file resolves outside the configured directory: " + name);
                    continue;
                }
                long size = Files.size(entry);
                if (size > limits.maxJarBytes()) {
                    errors.add("jar file exceeds the size limit: " + name);
                    continue;
                }
                totalBytes += size;
                if (totalBytes > limits.maxTotalBytes()) {
                    errors.add("total jar size exceeds the limit");
                    continue;
                }
                jars.add(new JarInfo(entry, name, size, readJarEntries(entry)));
            } catch (IOException exception) {
                errors.add("invalid jar file: " + name);
            }
        }
        if (!errors.isEmpty()) {
            return invalid(label, errors, failFast);
        }
        if (jars.isEmpty()) {
            return new ExternalDriverLoadReport(
                    true,
                    label,
                    DirectoryStatus.EMPTY,
                    List.of(),
                    notFoundFamilies("no jar files found in the configured directory"),
                    failFast);
        }
        List<FamilyReport> families = new ArrayList<>();
        for (ExternalDriverFamily family : ExternalDriverFamily.values()) {
            families.add(loadFamily(family, jars));
        }
        return new ExternalDriverLoadReport(true, label, DirectoryStatus.OK, List.of(), families, failFast);
    }

    private FamilyReport loadFamily(ExternalDriverFamily family, List<JarInfo> jars) {
        List<JarInfo> matching = new ArrayList<>();
        for (JarInfo jar : jars) {
            if (family.matches(jar.entries())) {
                matching.add(jar);
            }
        }
        if (matching.isEmpty()) {
            return new FamilyReport(
                    family,
                    FamilyStatus.NOT_FOUND,
                    null,
                    null,
                    null,
                    "no allowed driver class found in the configured jars");
        }
        if (matching.size() > 1) {
            return new FamilyReport(
                    family,
                    FamilyStatus.AMBIGUOUS,
                    null,
                    null,
                    null,
                    "allowed driver classes found in multiple jars: "
                            + matching.stream().map(JarInfo::name).toList());
        }
        JarInfo hit = matching.get(0);
        String className = null;
        for (String candidate : family.allowedDriverClasses()) {
            if (hit.entries().contains(ExternalDriverFamily.classEntryName(candidate))) {
                className = candidate;
                break;
            }
        }
        if (className == null) {
            return new FamilyReport(
                    family,
                    FamilyStatus.NOT_FOUND,
                    hit.name(),
                    null,
                    null,
                    "no allowed driver class found in " + hit.name());
        }
        URLClassLoader loader = null;
        try {
            URL[] urls = new URL[jars.size()];
            for (int index = 0; index < jars.size(); index++) {
                urls[index] = jars.get(index).path().toUri().toURL();
            }
            loader = new URLClassLoader(
                    "external-jdbc-" + family.name(), urls, ClassLoader.getPlatformClassLoader());
            Class<?> driverType = Class.forName(className, true, loader);
            if (!Driver.class.isAssignableFrom(driverType)) {
                closeQuietly(loader);
                return new FamilyReport(
                        family,
                        FamilyStatus.FAILED,
                        hit.name(),
                        className,
                        null,
                        "class does not implement java.sql.Driver");
            }
            Driver delegate = (Driver) driverType.getDeclaredConstructor().newInstance();
            ExternalDriverShim shim = new ExternalDriverShim(delegate, loader);
            DriverManager.registerDriver(shim);
            registrations.add(new Registration(shim, loader));
            return new FamilyReport(
                    family,
                    FamilyStatus.LOADED,
                    hit.name(),
                    className,
                    versionOf(delegate),
                    null);
        } catch (MalformedURLException exception) {
            closeQuietly(loader);
            return new FamilyReport(
                    family,
                    FamilyStatus.FAILED,
                    hit.name(),
                    className,
                    null,
                    "driver jar URL could not be created");
        } catch (Exception | LinkageError failure) {
            closeQuietly(loader);
            return new FamilyReport(
                    family,
                    FamilyStatus.FAILED,
                    hit.name(),
                    className,
                    null,
                    "driver class could not be loaded (" + failure.getClass().getSimpleName() + ")");
        }
    }

    private static String versionOf(Driver driver) {
        try {
            return driver.getMajorVersion() + "." + driver.getMinorVersion();
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }

    private static Set<String> readJarEntries(Path jarPath) throws IOException {
        Set<String> entries = new LinkedHashSet<>();
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            Enumeration<JarEntry> jarEntries = jar.entries();
            while (jarEntries.hasMoreElements()) {
                entries.add(jarEntries.nextElement().getName());
            }
        }
        return entries;
    }

    private static void closeQuietly(URLClassLoader loader) {
        if (loader == null) {
            return;
        }
        try {
            loader.close();
        } catch (IOException ignored) {
            // Nothing can be recovered when closing a class loader fails.
        }
    }

    private static String labelFor(String configured) {
        try {
            Path fileName = Paths.get(configured.trim()).getFileName();
            return fileName == null ? "configured directory" : fileName.toString();
        } catch (InvalidPathException exception) {
            return "configured directory";
        }
    }

    private static ExternalDriverLoadReport invalid(String label, List<String> errors, boolean failFast) {
        return new ExternalDriverLoadReport(
                true,
                label,
                DirectoryStatus.INVALID,
                errors,
                skippedFamilies("driver directory is not usable"),
                failFast);
    }

    private static List<FamilyReport> skippedFamilies(String reason) {
        List<FamilyReport> families = new ArrayList<>();
        for (ExternalDriverFamily family : ExternalDriverFamily.values()) {
            families.add(new FamilyReport(family, FamilyStatus.SKIPPED, null, null, null, reason));
        }
        return families;
    }

    private static List<FamilyReport> notFoundFamilies(String reason) {
        List<FamilyReport> families = new ArrayList<>();
        for (ExternalDriverFamily family : ExternalDriverFamily.values()) {
            families.add(new FamilyReport(family, FamilyStatus.NOT_FOUND, null, null, null, reason));
        }
        return families;
    }

    /**
     * Safety limits for one external driver directory.
     *
     * @param maxJars       maximum number of direct {@code .jar} children
     * @param maxJarBytes   maximum size of one jar
     * @param maxTotalBytes maximum combined size of all jars
     */
    record Limits(int maxJars, long maxJarBytes, long maxTotalBytes) {

        Limits {
            if (maxJars <= 0 || maxJarBytes <= 0 || maxTotalBytes <= 0) {
                throw new IllegalArgumentException("external driver limits must be positive");
            }
        }

        static Limits defaults() {
            return new Limits(DEFAULT_MAX_JARS, DEFAULT_MAX_JAR_BYTES, DEFAULT_MAX_TOTAL_BYTES);
        }
    }

    private record JarInfo(Path path, String name, long size, Set<String> entries) {
    }

    private record Registration(Driver shim, URLClassLoader loader) {
    }
}
