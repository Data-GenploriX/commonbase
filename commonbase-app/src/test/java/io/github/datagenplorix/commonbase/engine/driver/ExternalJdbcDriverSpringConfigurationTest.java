package io.github.datagenplorix.commonbase.engine.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.github.datagenplorix.commonbase.engine.EngineConfiguration;
import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverLoadReport.DirectoryStatus;
import io.github.datagenplorix.commonbase.engine.driver.ExternalDriverLoadReport.FamilyStatus;

/**
 * Verifies the Spring wiring of the external driver properties, loader and
 * startup reporter without starting the full application or a database.
 */
class ExternalJdbcDriverSpringConfigurationTest {

    @TempDir
    Path tempDir;

    private ApplicationContextRunner contextRunner() {
        return new ApplicationContextRunner()
                .withUserConfiguration(
                        EngineConfiguration.class,
                        ExternalJdbcDriverLoader.class,
                        ExternalDriverStartupReporter.class);
    }

    @Test
    void defaultsDisableExternalDrivers() {
        contextRunner().run(context -> {
            assertThat(context).hasNotFailed();
            ExternalJdbcDriverLoader loader = context.getBean(ExternalJdbcDriverLoader.class);
            assertThat(loader.report().directoryStatus()).isEqualTo(DirectoryStatus.DISABLED);
            assertThat(loader.report().hasErrors()).isFalse();
            assertThat(context).hasSingleBean(ExternalDriverStartupReporter.class);
        });
    }

    @Test
    void directoryPropertyBindsAndLoadsDriverUntilContextShutdown() throws Exception {
        Path directory = Files.createDirectories(tempDir.resolve("spring-drivers"));
        ExternalDriverTestJars.hiveJar(directory, "hive-stub.jar");

        contextRunner()
                .withPropertyValues("commonbase.engine.external-drivers.directory=" + directory)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ExternalJdbcDriverLoader loader = context.getBean(ExternalJdbcDriverLoader.class);
                    assertThat(loader.report().directoryStatus()).isEqualTo(DirectoryStatus.OK);
                    assertThat(loader.report().families()).anySatisfy(family -> {
                        assertThat(family.family()).isEqualTo(ExternalDriverFamily.HIVE);
                        assertThat(family.status()).isEqualTo(FamilyStatus.LOADED);
                    });
                    assertThat(DriverManager.getDriver("jdbc:hive2://hive:10000/default")).isNotNull();
                });

        assertThatThrownBy(() -> DriverManager.getDriver("jdbc:hive2://hive:10000/default"))
                .isInstanceOf(SQLException.class);
    }

    @Test
    void failFastPropertyAbortsContextStartup() throws Exception {
        Path directory = Files.createDirectories(tempDir.resolve("bad-spring-drivers"));
        Files.writeString(directory.resolve("broken.jar"), "not a jar");

        contextRunner()
                .withPropertyValues(
                        "commonbase.engine.external-drivers.directory=" + directory,
                        "commonbase.engine.external-drivers.fail-fast=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).isNotNull();
                    assertThat(rootMessage(context.getStartupFailure()))
                            .contains("external JDBC driver loading failed");
                });
    }

    private static String rootMessage(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? "" : current.getMessage();
    }
}
