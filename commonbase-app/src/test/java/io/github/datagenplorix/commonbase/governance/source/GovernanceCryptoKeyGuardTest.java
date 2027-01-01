package io.github.datagenplorix.commonbase.governance.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * Unit coverage for the production gate on the governance crypto key.
 */
class GovernanceCryptoKeyGuardTest {

    private static GovernanceProperties properties(String cryptoKey) {
        return new GovernanceProperties(cryptoKey, Duration.ofSeconds(60));
    }

    @Test
    void developmentDefaultIsAllowedOutsideProduction() {
        MockEnvironment environment = new MockEnvironment();
        assertThat(GovernanceCryptoKeyGuard.enforce(
                properties(GovernanceCryptoKeyGuard.DEV_DEFAULT_KEY), environment))
                .isTrue();
    }

    @Test
    void productionProfilesRejectTheDevelopmentDefault() {
        GovernanceProperties dev = properties(GovernanceCryptoKeyGuard.DEV_DEFAULT_KEY);
        for (String profile : new String[] {"prod", "production", "cn-prod"}) {
            MockEnvironment environment = new MockEnvironment();
            environment.setActiveProfiles(profile);
            assertThatThrownBy(() -> GovernanceCryptoKeyGuard.enforce(dev, environment))
                    .as("profile %s", profile)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("COMMONBASE_GOVERNANCE_CRYPTO_KEY");
        }
    }

    @Test
    void customKeyIsAcceptedInProduction() {
        GovernanceProperties custom = properties("production-governance-key-0123456789-abcdefgh");
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        assertThat(GovernanceCryptoKeyGuard.enforce(custom, environment)).isFalse();
    }

    @Test
    void nonProductionProfilesAllowTheDefault() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("dev", "test");
        assertThat(GovernanceCryptoKeyGuard.enforce(
                properties(GovernanceCryptoKeyGuard.DEV_DEFAULT_KEY), environment))
                .isTrue();
    }
}
