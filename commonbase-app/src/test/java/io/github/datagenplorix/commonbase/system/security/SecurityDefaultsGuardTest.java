package io.github.datagenplorix.commonbase.system.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/**
 * Unit coverage for the production fail-fast gate on the JWT secret and
 * bootstrap administrator credentials (B2).
 */
class SecurityDefaultsGuardTest {

    private static final String CUSTOM_SECRET = "test-only-commonbase-jwt-secret-0123456789abcdef";
    private static final String CUSTOM_PASSWORD = "test-only-bootstrap-password";

    private static SecurityProperties properties(String secret, String username, String password) {
        return properties(secret, username, password, List.of("ADMIN"));
    }

    private static SecurityProperties properties(
            String secret, String username, String password, List<String> roles) {
        return new SecurityProperties(
                new SecurityProperties.Jwt("commonbase", secret, Duration.ofHours(1)),
                new SecurityProperties.Bootstrap(username, password, "Test Administrator", roles));
    }

    private static SecurityProperties developmentDefaults() {
        return properties(
                SecurityDefaultsGuard.DEV_DEFAULT_JWT_SECRET,
                "admin",
                SecurityDefaultsGuard.DEV_DEFAULT_BOOTSTRAP_PASSWORD);
    }

    private static SecurityProperties explicitCredentials() {
        return properties(CUSTOM_SECRET, "test-admin", CUSTOM_PASSWORD);
    }

    private static MockEnvironment environment(String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        if (profiles.length > 0) {
            environment.setActiveProfiles(profiles);
        }
        return environment;
    }

    @Test
    void publicDevelopmentDefaultsAreAllowedOnlyWithExplicitDevOrTestProfiles() {
        for (String profile : new String[] {"dev", "test", "unit-test", "DEV"}) {
            assertThat(SecurityDefaultsGuard.enforce(developmentDefaults(), environment(profile)))
                    .as("profile %s", profile)
                    .isTrue();
        }
    }

    @Test
    void defaultProfileRejectsPublicDevelopmentJwtSecret() {
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties(SecurityDefaultsGuard.DEV_DEFAULT_JWT_SECRET, "admin", CUSTOM_PASSWORD),
                environment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("public development default")
                .hasMessageContaining("COMMONBASE_SECURITY_JWT_SECRET")
                .hasMessageContaining("dev/test");
    }

    @Test
    void defaultProfileRejectsPublicDevelopmentBootstrapPassword() {
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "admin", SecurityDefaultsGuard.DEV_DEFAULT_BOOTSTRAP_PASSWORD),
                environment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("public development default")
                .hasMessageContaining("COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD")
                .hasMessageContaining("dev/test");
    }

    @Test
    void nonDevTestProfilesRejectPublicDevelopmentDefaults() {
        for (String profile : new String[] {"staging", "uat", "sandbox"}) {
            assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(developmentDefaults(), environment(profile)))
                    .as("profile %s", profile)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("public development default");
        }
    }

    @Test
    void productionProfileRejectsPublicDevelopmentDefaultsEvenWhenDevOrTestIsAlsoActive() {
        for (String profile : new String[] {"prod", "production", "cn-prod"}) {
            assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                    developmentDefaults(), environment("dev", profile)))
                    .as("profiles dev,%s", profile)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("production profile");
            assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                    developmentDefaults(), environment("test", profile)))
                    .as("profiles test,%s", profile)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("production profile");
        }
    }

    @Test
    void explicitNonDefaultCredentialsAreAcceptedInDefaultProductionAndOtherProfiles() {
        assertThat(SecurityDefaultsGuard.enforce(explicitCredentials(), environment())).isFalse();
        assertThat(SecurityDefaultsGuard.enforce(explicitCredentials(), environment("prod"))).isFalse();
        assertThat(SecurityDefaultsGuard.enforce(explicitCredentials(), environment("staging"))).isFalse();
        assertThat(SecurityDefaultsGuard.enforce(explicitCredentials(), environment("dev"))).isFalse();
    }

    @Test
    void missingCredentialsAreRejectedEvenWithDevOrTestProfile() {
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties("", "admin", CUSTOM_PASSWORD), environment("dev")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("COMMONBASE_SECURITY_JWT_SECRET");
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "", CUSTOM_PASSWORD), environment("test")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("COMMONBASE_SECURITY_BOOTSTRAP_USERNAME");
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "admin", "  "), environment("dev")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD");
    }

    @Test
    void blankCredentialsAreRejectedWithDefaultProfile() {
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties("", "", ""), environment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("commonbase.security.jwt.secret must be configured");
    }

    @Test
    void bootstrapPasswordMustMeetPasswordPolicyInEveryEnvironment() {
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "admin", "short-pass1"), environment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 12 characters")
                .hasMessageContaining("COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD");
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "admin", "short-pass1"), environment("dev")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 12 characters");
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "admin", "password1234"), environment("prod")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("too common");
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "administrator", "administrator"), environment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must not be the same as the username");
    }

    @Test
    void bootstrapRolesMustIncludeAdmin() {
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "admin", CUSTOM_PASSWORD, List.of("ANALYST")), environment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("commonbase.security.bootstrap.roles must include ADMIN");
        assertThatThrownBy(() -> SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "admin", CUSTOM_PASSWORD, List.of("ANALYST")), environment("dev")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must include ADMIN");
        assertThat(SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "admin", CUSTOM_PASSWORD, List.of("role_admin")), environment()))
                .isFalse();
        assertThat(SecurityDefaultsGuard.enforce(
                properties(CUSTOM_SECRET, "admin", CUSTOM_PASSWORD, List.of("ROLE_ADMIN", "ANALYST")),
                environment("prod")))
                .isFalse();
    }

    @Test
    void baseConfigurationShipsNoPublicAuthenticationDefaults() throws IOException {
        PropertySource<?> base = loadYaml("application.yml");

        assertThat(String.valueOf(base.getProperty("commonbase.security.jwt.secret")))
                .contains("COMMONBASE_SECURITY_JWT_SECRET")
                .doesNotContain(SecurityDefaultsGuard.DEV_DEFAULT_JWT_SECRET);
        assertThat(String.valueOf(base.getProperty("commonbase.security.bootstrap.username")))
                .contains("COMMONBASE_SECURITY_BOOTSTRAP_USERNAME");
        assertThat(String.valueOf(base.getProperty("commonbase.security.bootstrap.password")))
                .contains("COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD")
                .doesNotContain(SecurityDefaultsGuard.DEV_DEFAULT_BOOTSTRAP_PASSWORD);
    }

    @Test
    void developmentProfileDefaultsMatchTheGuardedPublicDefaults() throws IOException {
        PropertySource<?> dev = loadYaml("application-dev.yml");

        assertThat(dev.getProperty("commonbase.security.jwt.secret"))
                .isEqualTo(SecurityDefaultsGuard.DEV_DEFAULT_JWT_SECRET);
        assertThat(dev.getProperty("commonbase.security.bootstrap.password"))
                .isEqualTo(SecurityDefaultsGuard.DEV_DEFAULT_BOOTSTRAP_PASSWORD);
    }

    private static PropertySource<?> loadYaml(String resource) throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load(resource, new ClassPathResource(resource));
        assertThat(sources).as("property sources from %s", resource).hasSize(1);
        return sources.get(0);
    }
}
