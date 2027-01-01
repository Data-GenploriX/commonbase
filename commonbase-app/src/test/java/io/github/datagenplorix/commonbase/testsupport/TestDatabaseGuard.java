package io.github.datagenplorix.commonbase.testsupport;

import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;

/**
 * Test-only startup gate that refuses to run Spring-based tests against the
 * development database or any other unapproved database.
 *
 * <p>This post-processor is registered only from the test classpath
 * ({@code src/test/resources/META-INF/spring.factories}), so it runs inside
 * every {@code @SpringBootTest} context but is never packaged into the
 * production application. It runs as the last environment post-processor,
 * after {@code application.yml} has been loaded and before any bean (including
 * Flyway and the datasource) is created. Plain unit tests do not start a Spring
 * application, so they are unaffected.</p>
 *
 * <p>The guard requires both of the following:</p>
 * <ul>
 *   <li>the test datasource URL was supplied explicitly through a test/system/
 *       command-line property source, not only through {@code application.yml};</li>
 *   <li>the JDBC URL is PostgreSQL and its database name is one of
 *       {@code commonbase_test}, {@code commonbase_*_test}, or
 *       {@code commonbase_v1_*}.</li>
 * </ul>
 *
 * <p>Error messages intentionally never contain the JDBC URL, so credentials
 * embedded in it cannot leak into logs.</p>
 */
public final class TestDatabaseGuard implements EnvironmentPostProcessor, Ordered {

    static final String DATASOURCE_URL_PROPERTY = "spring.datasource.url";
    static final String DATASOURCE_URL_ENV = "SPRING_DATASOURCE_URL";
    static final String JDBC_POSTGRESQL_PREFIX = "jdbc:postgresql://";

    static final Pattern ALLOWED_DATABASE =
            Pattern.compile("commonbase_(?:test|[a-z0-9_]+_test|v1_[a-z0-9_]+)");

    private static final String REQUIREMENT =
            "Test database guard: run tests with an explicit, disposable test database "
                    + "(SPRING_DATASOURCE_URL or -Dspring.datasource.url); "
                    + "allowed database names are commonbase_test, commonbase_*_test and commonbase_v1_*. "
                    + "Refusing to fall back to application.yml or to use the dev/production database.";

    @Override
    public int getOrder() {
        // Config data must be loaded before this guard can inspect
        // spring.datasource.url. Running last also keeps it after every other
        // environment post-processor.
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        enforce(environment);
    }

    static void enforce(ConfigurableEnvironment environment) {
        if (environment == null) {
            throw new IllegalStateException(REQUIREMENT);
        }
        String url = environment.getProperty(DATASOURCE_URL_PROPERTY);
        if (url == null || url.isBlank()) {
            throw new IllegalStateException(REQUIREMENT);
        }
        if (!hasExplicitDatasource(environment)) {
            throw new IllegalStateException(REQUIREMENT);
        }
        String database = databaseName(url);
        if (database == null) {
            throw new IllegalStateException(
                    "Test database guard: the test datasource must be a PostgreSQL JDBC URL containing a "
                            + "database name; allowed database names are commonbase_test, "
                            + "commonbase_*_test and commonbase_v1_*.");
        }
        if (!isAllowedDatabase(database)) {
            throw new IllegalStateException(
                    "Test database guard: database '" + safeDisplayName(database)
                            + "' is not allowed for tests; allowed database names are commonbase_test, "
                            + "commonbase_*_test and commonbase_v1_*. Refusing to touch dev/production data.");
        }
    }

    /**
     * A datasource counts as explicit only when a source that represents
     * runtime configuration or inlined test overrides supplies it. This keeps
     * an unset {@code SPRING_DATASOURCE_URL} from silently resolving to the
     * default in {@code application.yml}.
     */
    private static boolean hasExplicitDatasource(ConfigurableEnvironment environment) {
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (!isExplicitSource(source.getName())) {
                continue;
            }
            if (source.containsProperty(DATASOURCE_URL_PROPERTY)
                    || source.containsProperty(DATASOURCE_URL_ENV)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExplicitSource(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String normalized = name.toLowerCase(Locale.ROOT);
        return normalized.equals("systemenvironment")
                || normalized.equals("systemproperties")
                || normalized.equals("commandlineargs")
                || normalized.contains("test");
    }

    /**
     * Extracts the database name from a PostgreSQL JDBC URL without including
     * userinfo or query parameters. Returns {@code null} when the URL is not a
     * usable PostgreSQL URL with exactly one database path segment.
     */
    static String databaseName(String jdbcUrl) {
        if (jdbcUrl == null || !jdbcUrl.startsWith(JDBC_POSTGRESQL_PREFIX)) {
            return null;
        }
        String remainder = jdbcUrl.substring(JDBC_POSTGRESQL_PREFIX.length());
        int queryStart = remainder.indexOf('?');
        if (queryStart >= 0) {
            remainder = remainder.substring(0, queryStart);
        }
        int slash = remainder.indexOf('/');
        if (slash < 0 || slash == remainder.length() - 1) {
            return null;
        }
        String database = remainder.substring(slash + 1);
        if (database.isBlank() || database.indexOf('/') >= 0) {
            return null;
        }
        return database;
    }

    static boolean isAllowedDatabase(String database) {
        return database != null && ALLOWED_DATABASE.matcher(database).matches();
    }

    private static String safeDisplayName(String database) {
        // Never reflect unvalidated URL/query fragments back into logs. A
        // database name is normally a short identifier; keep the message
        // bounded and printable.
        String display = database.length() > 80 ? database.substring(0, 80) + "..." : database;
        return display.replaceAll("[^A-Za-z0-9_.-]", "?");
    }
}
