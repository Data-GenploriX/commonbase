package io.github.datagenplorix.commonbase.system.security;

import java.util.Locale;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Startup gate for the built-in authentication credentials.
 *
 * <p>The base configuration ships neither a JWT secret nor bootstrap
 * administrator credentials. Development-only public defaults live in
 * {@code application-dev.yml} and are loaded only when an explicit {@code dev}
 * or {@code test} profile is active. Production and default-profile starts
 * must provide real values through {@code COMMONBASE_SECURITY_*} environment
 * variables; otherwise the application refuses to start.</p>
 *
 * <p>The gate fails fast regardless of whether {@code sys_user} already has
 * rows when:</p>
 * <ul>
 *   <li>the JWT secret, bootstrap username or bootstrap password is missing;</li>
 *   <li>the public development JWT secret or bootstrap password is in use and
 *       no dev/test profile is active, or any active/default profile contains
 *       {@code prod}.</li>
 * </ul>
 */
@Component
public class SecurityDefaultsGuard {

    /** Must stay in sync with the development defaults in application-dev.yml. */
    static final String DEV_DEFAULT_JWT_SECRET = "commonbase-dev-only-jwt-secret-change-me-0123456789";
    static final String DEV_DEFAULT_BOOTSTRAP_PASSWORD = "admin-dev-password";

    public SecurityDefaultsGuard(SecurityProperties properties, Environment environment) {
        enforce(properties, environment);
    }

    /**
     * @return {@code true} when a development-default secret or password is in
     *         use (only possible with an explicit dev/test profile)
     * @throws IllegalStateException when credentials are missing or public
     *         development defaults would be used outside dev/test
     */
    static boolean enforce(SecurityProperties properties, Environment environment) {
        boolean devDefaultsAllowed = allowsDevelopmentDefaults(environment);
        String secret = properties.jwt().secret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "commonbase.security.jwt.secret must be configured; set COMMONBASE_SECURITY_JWT_SECRET "
                            + "(at least 32 UTF-8 bytes) or run with an explicit dev/test profile");
        }
        boolean defaultSecret = DEV_DEFAULT_JWT_SECRET.equals(secret);
        if (defaultSecret && !devDefaultsAllowed) {
            throw new IllegalStateException(
                    "commonbase.security.jwt.secret is still the public development default; set "
                            + "COMMONBASE_SECURITY_JWT_SECRET (at least 32 UTF-8 bytes). The development "
                            + "default is only allowed with an explicit dev/test profile and is never "
                            + "allowed with a production profile");
        }
        SecurityProperties.Bootstrap bootstrap = properties.bootstrap();
        String username = bootstrap.username();
        if (username == null || username.isBlank()) {
            throw new IllegalStateException(
                    "commonbase.security.bootstrap.username must be configured; set "
                            + "COMMONBASE_SECURITY_BOOTSTRAP_USERNAME or run with an explicit dev/test profile");
        }
        String password = bootstrap.password();
        if (password == null || password.isBlank()) {
            throw new IllegalStateException(
                    "commonbase.security.bootstrap.password must be configured; set "
                            + "COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD or run with an explicit dev/test profile");
        }
        boolean defaultPassword = DEV_DEFAULT_BOOTSTRAP_PASSWORD.equals(password);
        if (defaultPassword && !devDefaultsAllowed) {
            throw new IllegalStateException(
                    "commonbase.security.bootstrap.password is still the public development default; set "
                            + "COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD. The development default is only allowed "
                            + "with an explicit dev/test profile and is never allowed with a production profile");
        }
        try {
            PasswordPolicy.validate(password, username, "commonbase.security.bootstrap.password");
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(
                    exception.getMessage()
                            + "; set COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD to a stronger password",
                    exception);
        }
        try {
            BootstrapRoles.requireAdmin(bootstrap.roles());
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(exception.getMessage(), exception);
        }
        return defaultSecret || defaultPassword;
    }

    private static boolean allowsDevelopmentDefaults(Environment environment) {
        if (environment == null) {
            return false;
        }
        return isDevelopmentOrTestProfile(environment) && !isProductionProfile(environment);
    }

    private static boolean isProductionProfile(Environment environment) {
        return hasProfileContaining(environment, "prod");
    }

    private static boolean isDevelopmentOrTestProfile(Environment environment) {
        return hasProfileContaining(environment, "dev") || hasProfileContaining(environment, "test");
    }

    private static boolean hasProfileContaining(Environment environment, String fragment) {
        for (String profile : environment.getActiveProfiles()) {
            if (profile != null && profile.toLowerCase(Locale.ROOT).contains(fragment)) {
                return true;
            }
        }
        for (String profile : environment.getDefaultProfiles()) {
            if (profile != null && profile.toLowerCase(Locale.ROOT).contains(fragment)) {
                return true;
            }
        }
        return false;
    }
}
