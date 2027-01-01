package io.github.datagenplorix.commonbase.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnectionResolver;
import io.github.datagenplorix.commonbase.governance.source.DataSourceUnavailableException;
import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * Internal governance connection resolution API used by the engine: resolves
 * an enabled source with the decrypted password in memory, rejects disabled
 * or undecryptable sources and never exposes the password through
 * {@code toString()}.
 */
@EngineIntegrationTest
class DataSourceConnectionResolverIntegrationTest {

    private static final String SOURCE_PASSWORD = "resolver-source-secret-123";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSourceConnectionResolver resolver;

    @Autowired
    private PasswordCipher passwordCipher;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    @Test
    void resolvesEnabledSourceWithDecryptedPasswordInMemory() {
        long sourceId = EngineTestSupport.createDataSource(
                jdbcTemplate, passwordCipher, "POSTGRESQL",
                testJdbcUrl, testDbUsername, SOURCE_PASSWORD, true);
        try {
            DataSourceConnection connection = resolver.resolve(sourceId);

            assertThat(connection.sourceId()).isEqualTo(sourceId);
            assertThat(connection.code()).isNotBlank();
            assertThat(connection.sourceType()).isEqualTo("POSTGRESQL");
            assertThat(connection.jdbcUrl()).isEqualTo(testJdbcUrl);
            assertThat(connection.username()).isEqualTo(testDbUsername);
            assertThat(connection.password()).isEqualTo(SOURCE_PASSWORD);
            assertThat(connection.toString())
                    .contains("password=***")
                    .doesNotContain(SOURCE_PASSWORD);
        } finally {
            EngineTestSupport.deleteDataSource(jdbcTemplate, sourceId);
        }
    }

    @Test
    void missingSourceThrowsNotFound() {
        assertThatThrownBy(() -> resolver.resolve(2_147_483_000L))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining("data source not found");
    }

    @Test
    void disabledSourceIsUnavailable() {
        long sourceId = EngineTestSupport.createDataSource(
                jdbcTemplate, passwordCipher, "POSTGRESQL",
                testJdbcUrl, testDbUsername, SOURCE_PASSWORD, false);
        try {
            assertThatThrownBy(() -> resolver.resolve(sourceId))
                    .isInstanceOf(DataSourceUnavailableException.class)
                    .hasMessageContaining("disabled")
                    .hasMessageNotContaining(SOURCE_PASSWORD);
        } finally {
            EngineTestSupport.deleteDataSource(jdbcTemplate, sourceId);
        }
    }

    @Test
    void undecryptableStoredPasswordIsUnavailable() {
        long sourceId = EngineTestSupport.createDataSource(
                jdbcTemplate, passwordCipher, "POSTGRESQL",
                testJdbcUrl, testDbUsername, SOURCE_PASSWORD, true);
        try {
            jdbcTemplate.update(
                    "update gov_data_source set password_cipher = 'v1:not-a-valid-cipher' where id = ?",
                    sourceId);
            assertThatThrownBy(() -> resolver.resolve(sourceId))
                    .isInstanceOf(DataSourceUnavailableException.class)
                    .hasMessageContaining("could not be decrypted")
                    .hasMessageNotContaining(SOURCE_PASSWORD);
        } finally {
            EngineTestSupport.deleteDataSource(jdbcTemplate, sourceId);
        }
    }
}
