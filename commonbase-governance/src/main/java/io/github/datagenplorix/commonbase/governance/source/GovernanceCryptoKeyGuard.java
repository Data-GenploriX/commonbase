package io.github.datagenplorix.commonbase.governance.source;

import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Startup guard for the governance encryption key.
 *
 * <p>The development default keeps local runs convenient, but it must never be
 * used in production: when any active/default profile contains {@code prod} and
 * the default key is still configured, application startup fails with an
 * explicit error. In other environments the default key is allowed but logged
 * as a prominent warning.</p>
 */
@Component
public class GovernanceCryptoKeyGuard {

    /** Must stay in sync with the development default in application.yml. */
    static final String DEV_DEFAULT_KEY = "commonbase-dev-only-governance-crypto-key-change-me-0123456789";

    private static final Logger log = LoggerFactory.getLogger(GovernanceCryptoKeyGuard.class);

    public GovernanceCryptoKeyGuard(GovernanceProperties properties, Environment environment) {
        enforce(properties, environment);
    }

    /**
     * @return {@code true} when the development default key is in use
     * @throws IllegalStateException when a production profile uses the
     *         development default key
     */
    static boolean enforce(GovernanceProperties properties, Environment environment) {
        String key = properties == null ? null : properties.cryptoKey();
        if (!DEV_DEFAULT_KEY.equals(key)) {
            return false;
        }
        if (isProductionProfile(environment)) {
            throw new IllegalStateException(
                    "commonbase.governance.crypto-key is still the development default key; "
                            + "set COMMONBASE_GOVERNANCE_CRYPTO_KEY (at least 32 UTF-8 bytes) "
                            + "when running with a production profile");
        }
        log.warn("commonbase.governance.crypto-key is using the development default key. "
                + "Set COMMONBASE_GOVERNANCE_CRYPTO_KEY before running in shared or production environments.");
        return true;
    }

    static boolean isProductionProfile(Environment environment) {
        if (environment == null) {
            return false;
        }
        for (String profile : environment.getActiveProfiles()) {
            if (profile != null && profile.toLowerCase(Locale.ROOT).contains("prod")) {
                return true;
            }
        }
        for (String profile : environment.getDefaultProfiles()) {
            if (profile != null && profile.toLowerCase(Locale.ROOT).contains("prod")) {
                return true;
            }
        }
        return false;
    }
}
