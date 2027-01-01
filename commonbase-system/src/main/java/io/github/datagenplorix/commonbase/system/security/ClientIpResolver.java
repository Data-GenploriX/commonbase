package io.github.datagenplorix.commonbase.system.security;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;

/**
 * Resolves the client IP used for audit records and login throttling.
 *
 * <p>{@code X-Forwarded-For} is trusted only when the direct peer
 * ({@code request.getRemoteAddr()}) matches one of the configured trusted
 * proxies. The header is walked from right to left, skipping trusted proxy
 * hops, so a client-supplied prefix cannot override the address appended by a
 * trusted proxy. With no trusted proxies configured (the default) the header
 * is ignored entirely. Malformed entries fall back to the direct peer; the
 * result is normalized and capped to fit the audit column.</p>
 */
@Component
public class ClientIpResolver {

    /** Request attribute set by {@link ClientIpFilter} for all downstream callers. */
    public static final String REQUEST_ATTRIBUTE = ClientIpResolver.class.getName() + ".clientIp";

    private static final int MAX_IP_LENGTH = 64;
    private static final String IPV4_PATTERN = "\\d{1,3}(?:\\.\\d{1,3}){3}";
    private static final String IPV4_WITH_PORT_PATTERN = IPV4_PATTERN + ":\\d{1,5}";

    private final List<Cidr> trustedProxies;

    public ClientIpResolver(ClientIpProperties properties) {
        this.trustedProxies = properties.trustedProxies().stream()
                .map(ClientIpResolver::parseCidr)
                .toList();
    }

    /**
     * Registers the Spring-managed resolver for legacy two-argument
     * {@code AuditContext.from(authentication, request)} callers in other
     * modules. Tests that construct a resolver directly (for example with
     * custom trusted proxies) do not trigger registration; they should use the
     * three-argument overload or reset the static resolver explicitly.
     */
    @PostConstruct
    void registerAsDefault() {
        AuditContext.setClientIpResolver(this);
    }

    /**
     * @return normalized client IP, or {@code null} when the request is null
     *         and no address can be determined
     */
    public String resolve(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String remote = normalize(request.getRemoteAddr());
        if (remote == null) {
            return null;
        }
        if (trustedProxies.isEmpty() || !isTrustedProxy(remote)) {
            return limit(remote);
        }
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (forwardedFor == null || forwardedFor.isBlank()) {
            return limit(remote);
        }
        String[] hops = forwardedFor.split(",");
        String[] normalizedHops = new String[hops.length];
        for (int index = 0; index < hops.length; index++) {
            String candidate = normalize(hops[index]);
            if (candidate == null) {
                // Any malformed hop makes the forwarded chain untrustworthy.
                // Do not guess which entry is the client: fall back to the
                // direct peer for the whole header.
                return limit(remote);
            }
            normalizedHops[index] = candidate;
        }
        String leftmost = null;
        for (int index = normalizedHops.length - 1; index >= 0; index--) {
            String candidate = normalizedHops[index];
            leftmost = candidate;
            if (!isTrustedProxy(candidate)) {
                return limit(candidate);
            }
        }
        return limit(leftmost == null ? remote : leftmost);
    }

    private boolean isTrustedProxy(String ip) {
        byte[] address = toBytes(ip);
        if (address == null) {
            return false;
        }
        for (Cidr cidr : trustedProxies) {
            if (cidr.matches(address)) {
                return true;
            }
        }
        return false;
    }

    private static String limit(String value) {
        if (value == null || value.length() <= MAX_IP_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_IP_LENGTH);
    }

    /**
     * Normalizes an IPv4/IPv6 literal (optionally with a port or IPv6
     * brackets). Returns {@code null} for hostnames and malformed values so
     * callers can safely fall back.
     */
    static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || value.length() > MAX_IP_LENGTH * 2) {
            return null;
        }
        String candidate = value;
        if (candidate.startsWith("[")) {
            int closing = candidate.indexOf(']');
            if (closing <= 1) {
                return null;
            }
            candidate = candidate.substring(1, closing);
        } else if (candidate.matches(IPV4_WITH_PORT_PATTERN)) {
            candidate = candidate.substring(0, candidate.lastIndexOf(':'));
        }
        boolean ipv4 = candidate.matches(IPV4_PATTERN);
        boolean ipv6 = candidate.contains(":");
        if (!ipv4 && !ipv6) {
            return null;
        }
        // Only literal hex/decimal characters; hostnames must never trigger DNS.
        if (!candidate.matches("[0-9a-fA-F:.]+")) {
            return null;
        }
        try {
            InetAddress address = InetAddress.getByName(candidate);
            return address.getHostAddress();
        } catch (UnknownHostException exception) {
            return null;
        }
    }

    private static byte[] toBytes(String normalizedIp) {
        try {
            return InetAddress.getByName(normalizedIp).getAddress();
        } catch (UnknownHostException exception) {
            return null;
        }
    }

    private static Cidr parseCidr(String raw) {
        String value = raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("trusted proxy entry must not be blank");
        }
        String addressPart;
        String prefixPart = null;
        int slash = value.indexOf('/');
        if (slash >= 0) {
            addressPart = value.substring(0, slash);
            prefixPart = value.substring(slash + 1);
        } else {
            addressPart = value;
        }
        String normalized = normalize(addressPart);
        if (normalized == null) {
            throw new IllegalArgumentException("invalid trusted proxy entry: " + raw);
        }
        byte[] network = toBytes(normalized);
        if (network == null) {
            throw new IllegalArgumentException("invalid trusted proxy entry: " + raw);
        }
        int maxPrefix = network.length * 8;
        int prefix = maxPrefix;
        if (prefixPart != null) {
            try {
                prefix = Integer.parseInt(prefixPart);
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("invalid trusted proxy prefix: " + raw);
            }
            if (prefix < 0 || prefix > maxPrefix) {
                throw new IllegalArgumentException("invalid trusted proxy prefix: " + raw);
            }
        }
        return new Cidr(network, prefix);
    }

    private record Cidr(byte[] network, int prefix) {

        boolean matches(byte[] address) {
            if (address.length != network.length) {
                return false;
            }
            int fullBytes = prefix / 8;
            for (int index = 0; index < fullBytes; index++) {
                if (address[index] != network[index]) {
                    return false;
                }
            }
            int remainingBits = prefix % 8;
            if (remainingBits == 0) {
                return true;
            }
            int mask = 0xFF << (8 - remainingBits);
            return (address[fullBytes] & mask) == (network[fullBytes] & mask);
        }
    }
}
