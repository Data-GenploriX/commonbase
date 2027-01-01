package io.github.datagenplorix.commonbase.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;

class TestDatabaseGuardTest {

    private static final String DEV_DEFAULT_URL =
            "jdbc:postgresql://localhost:55432/commonbase";

    @Test
    void rejectsMissingDatasource() {
        assertThatThrownBy(() -> TestDatabaseGuard.enforce(new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SPRING_DATASOURCE_URL")
                .hasMessageContaining("commonbase_test");
    }

    @Test
    void rejectsApplicationYamlFallbackEvenWhenDatabaseNameLooksTestLike() {
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(new MapPropertySource(
                "Config resource 'class path resource [application.yml]' via location 'optional:classpath:/'",
                Map.of("spring.datasource.url", "jdbc:postgresql://localhost:55432/commonbase_test")));

        assertThatThrownBy(() -> TestDatabaseGuard.enforce(environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SPRING_DATASOURCE_URL")
                .hasMessageContaining("application.yml");
    }

    @Test
    void rejectsDefaultDevDatabaseWhenNoExplicitSourceIsPresent() {
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(new MapPropertySource(
                "applicationConfig: [classpath:/application.yml]",
                Map.of("spring.datasource.url", DEV_DEFAULT_URL)));

        assertThatThrownBy(() -> TestDatabaseGuard.enforce(environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SPRING_DATASOURCE_URL");
    }

    @Test
    void rejectsDevDatabaseEvenWhenSuppliedExplicitly() {
        ConfigurableEnvironment environment = environmentWithEnvUrl(DEV_DEFAULT_URL);

        assertThatThrownBy(() -> TestDatabaseGuard.enforce(environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'commonbase'")
                .hasMessageContaining("not allowed");
    }

    @Test
    void rejectsSmokeAndOtherUnapprovedDatabases() {
        for (String database : new String[] {
                "commonbase_smoke", "commonbase", "postgres", "otherdb", "commonbase_v1_",
                "commonbase_verify", "COMMONBASE_TEST"}) {
            ConfigurableEnvironment environment = environmentWithEnvUrl(
                    "jdbc:postgresql://postgres:5432/" + database);
            assertThatThrownBy(() -> TestDatabaseGuard.enforce(environment))
                    .as("database %s", database)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("not allowed");
        }
    }

    @Test
    void allowsDedicatedTestDatabases() {
        for (String database : new String[] {
                "commonbase_test", "commonbase_iam_test", "commonbase_phase7_a_test",
                "commonbase_v1_sec", "commonbase_v1_m14_test", "commonbase_v1_boot4"}) {
            assertThatCode(() -> TestDatabaseGuard.enforce(
                    environmentWithEnvUrl("jdbc:postgresql://postgres:5432/" + database)))
                    .as("database %s", database)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void allowsExplicitUrlWithQueryParametersAndNoPort() {
        assertThatCode(() -> TestDatabaseGuard.enforce(environmentWithEnvUrl(
                "jdbc:postgresql://postgres/commonbase_test?currentSchema=public&sslmode=disable")))
                .doesNotThrowAnyException();
    }

    @Test
    void allowsExplicitDataSourceFromSystemPropertiesOrInlinedTestProperties() {
        MockEnvironment systemProperties = new MockEnvironment();
        systemProperties.getPropertySources().addFirst(new MapPropertySource(
                "systemProperties", Map.of("spring.datasource.url",
                        "jdbc:postgresql://postgres:5432/commonbase_test")));
        assertThatCode(() -> TestDatabaseGuard.enforce(systemProperties))
                .doesNotThrowAnyException();

        MockEnvironment inlined = new MockEnvironment();
        inlined.getPropertySources().addFirst(new MapPropertySource(
                "Inlined Test Properties", Map.of("spring.datasource.url",
                        "jdbc:postgresql://postgres:5432/commonbase_v1_inlined")));
        assertThatCode(() -> TestDatabaseGuard.enforce(inlined))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsMalformedAndNonPostgresUrls() {
        for (String url : new String[] {
                "jdbc:h2:mem:commonbase_test",
                "jdbc:postgresql://postgres:5432/",
                "jdbc:postgresql://postgres:5432",
                "jdbc:postgresql:commonbase_test",
                "jdbc:postgresql://postgres:5432/commonbase_test/extra",
                ""}) {
            assertThatThrownBy(() -> TestDatabaseGuard.enforce(environmentWithEnvUrl(url)))
                    .as("url %s", url)
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void errorMessagesNeverEchoCredentialsOrUrl() {
        String secret = "s3cr3t-password";
        String url = "jdbc:postgresql://tester:" + secret
                + "@postgres:5432/commonbase?password=" + secret + "&user=tester";
        ConfigurableEnvironment environment = environmentWithEnvUrl(url);

        assertThatThrownBy(() -> TestDatabaseGuard.enforce(environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(secret)
                .hasMessageNotContaining("password=")
                .hasMessageNotContaining("jdbc:postgresql")
                .hasMessageContaining("'commonbase'");
    }

    @Test
    void databaseNameParsingDoesNotIncludeQueryOrUserInfo() {
        assertThat(TestDatabaseGuard.databaseName(
                "jdbc:postgresql://user:pass@postgres:5432/commonbase_test?password=hidden"))
                .isEqualTo("commonbase_test");
        assertThat(TestDatabaseGuard.databaseName("jdbc:postgresql://postgres/commonbase_test"))
                .isEqualTo("commonbase_test");
        assertThat(TestDatabaseGuard.databaseName("jdbc:postgresql://postgres:5432/commonbase_test"))
                .isEqualTo("commonbase_test");
        assertThat(TestDatabaseGuard.databaseName("jdbc:postgresql://postgres:5432")).isNull();
        assertThat(TestDatabaseGuard.databaseName("not-a-jdbc-url")).isNull();
    }

    private static ConfigurableEnvironment environmentWithEnvUrl(String url) {
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                "systemEnvironment", Map.of("SPRING_DATASOURCE_URL", url)));
        return environment;
    }
}
