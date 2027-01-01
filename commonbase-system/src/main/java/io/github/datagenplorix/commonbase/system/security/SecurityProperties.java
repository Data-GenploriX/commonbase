package io.github.datagenplorix.commonbase.system.security;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "commonbase.security")
public record SecurityProperties(Jwt jwt, Bootstrap bootstrap) {

    public SecurityProperties {
        if (jwt == null) {
            throw new IllegalStateException("commonbase.security.jwt must be configured");
        }
        if (bootstrap == null) {
            throw new IllegalStateException("commonbase.security.bootstrap must be configured");
        }
    }

    public record Jwt(String issuer, String secret, Duration ttl) {

        public Jwt {
            if (issuer == null || issuer.isBlank()) {
                issuer = "commonbase";
            }
            if (ttl == null) {
                ttl = Duration.ofHours(1);
            }
            if (ttl.isZero() || ttl.isNegative()) {
                throw new IllegalStateException("commonbase.security.jwt.ttl must be positive");
            }
        }
    }

    public record Bootstrap(String username, String password, String displayName, List<String> roles) {

        public Bootstrap {
            if (roles == null || roles.isEmpty()) {
                roles = List.of("ADMIN");
            }
        }
    }
}
