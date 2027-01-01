package io.github.datagenplorix.commonbase.system.security;

import java.util.List;
import java.util.Objects;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Trusted reverse-proxy configuration for resolving the audit/client IP.
 *
 * @param trustedProxies IP or CIDR entries of reverse proxies whose
 *        {@code X-Forwarded-For} header is trusted. Empty by default: the
 *        header is ignored and the direct peer address is used.
 */
@ConfigurationProperties(prefix = "commonbase.security.client-ip")
public record ClientIpProperties(List<String> trustedProxies) {

    public ClientIpProperties {
        trustedProxies = trustedProxies == null
                ? List.of()
                : trustedProxies.stream()
                        .filter(Objects::nonNull)
                        .map(String::trim)
                        .filter(value -> !value.isEmpty())
                        .toList();
    }
}
