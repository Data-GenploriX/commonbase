package io.github.datagenplorix.commonbase.engine.driver;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * External JDBC driver loading configuration, bound from
 * {@code commonbase.engine.external-drivers.*}. Every value is optional: an
 * empty directory disables external driver loading, so the default build and
 * the default startup behavior are unchanged.
 *
 * <p>The environment variable names are
 * {@code COMMONBASE_ENGINE_EXTERNAL_DRIVERS_DIRECTORY} and
 * {@code COMMONBASE_ENGINE_EXTERNAL_DRIVERS_FAIL_FAST}; a system property,
 * command-line argument or application property with the same dotted name
 * works as well.</p>
 */
@ConfigurationProperties(prefix = "commonbase.engine.external-drivers")
public class ExternalDriverProperties {

    /**
     * Directory that contains the operator-supplied driver jars. Blank or
     * unset disables external driver loading. The value is never required for
     * the PostgreSQL/MySQL core engines.
     */
    private String directory = "";

    /**
     * When {@code true}, configuration or loading errors abort application
     * startup. The default is {@code false} (warn-only diagnostics): an empty
     * directory or a missing optional driver never prevents the core engines
     * from starting.
     */
    private boolean failFast = false;

    public String getDirectory() {
        return directory;
    }

    public void setDirectory(String directory) {
        this.directory = directory;
    }

    public boolean isFailFast() {
        return failFast;
    }

    public void setFailFast(boolean failFast) {
        this.failFast = failFast;
    }
}
