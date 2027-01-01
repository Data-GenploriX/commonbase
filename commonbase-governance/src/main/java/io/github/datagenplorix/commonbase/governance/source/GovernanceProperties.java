package io.github.datagenplorix.commonbase.governance.source;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Governance module configuration bound from {@code commonbase.governance.*}.
 * The crypto key is a secret: keep it in an environment variable in shared and
 * production environments and never log it.
 */
@ConfigurationProperties(prefix = "commonbase.governance")
public record GovernanceProperties(String cryptoKey, Duration syncLockTimeout) {

    public static final Duration DEFAULT_SYNC_LOCK_TIMEOUT = Duration.ofSeconds(60);

    public GovernanceProperties {
        if (syncLockTimeout == null) {
            syncLockTimeout = DEFAULT_SYNC_LOCK_TIMEOUT;
        }
        if (syncLockTimeout.isZero() || syncLockTimeout.isNegative()) {
            throw new IllegalStateException(
                    "commonbase.governance.sync-lock-timeout must be a positive duration");
        }
    }

}
