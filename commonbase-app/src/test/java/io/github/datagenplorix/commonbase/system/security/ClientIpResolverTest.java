package io.github.datagenplorix.commonbase.system.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpResolverTest {

    @Test
    void defaultConfigurationNeverTrustsForwardedHeaders() {
        ClientIpResolver resolver = resolver();

        assertThat(resolver.resolve(request("203.0.113.5", "198.51.100.1")))
                .isEqualTo("203.0.113.5");
    }

    @Test
    void trustedProxyHeaderIsUsedForClientIp() {
        ClientIpResolver resolver = resolver("10.0.0.0/8");

        assertThat(resolver.resolve(request("10.0.0.5", "203.0.113.10"))).isEqualTo("203.0.113.10");
        assertThat(resolver.resolve(request("10.0.0.5", "203.0.113.10:5555"))).isEqualTo("203.0.113.10");
        assertThat(resolver.resolve(request("10.0.0.5", "[2001:db8::1]:443"))).contains("2001:db8:");
    }

    @Test
    void clientSuppliedPrefixCannotOverrideTrustedProxyAppendedAddress() {
        ClientIpResolver resolver = resolver("10.0.0.0/8");

        assertThat(resolver.resolve(request("10.0.0.5", "198.51.100.1, 203.0.113.10")))
                .isEqualTo("203.0.113.10");
        // A multi-hop chain of trusted proxies resolves to the first untrusted hop.
        assertThat(resolver.resolve(request("10.0.0.5", "198.51.100.7, 10.0.0.9"))).isEqualTo("198.51.100.7");
    }

    @Test
    void untrustedDirectPeerHeaderIsIgnored() {
        ClientIpResolver resolver = resolver("10.0.0.0/8");

        assertThat(resolver.resolve(request("203.0.113.5", "198.51.100.1"))).isEqualTo("203.0.113.5");
    }

    @Test
    void malformedHeaderFallsBackToDirectPeer() {
        ClientIpResolver resolver = resolver("10.0.0.0/8");

        assertThat(resolver.resolve(request("10.0.0.5", "evil.example, 10.0.0.9"))).isEqualTo("10.0.0.5");
        assertThat(resolver.resolve(request("10.0.0.5", "evil.example, 203.0.113.10"))).isEqualTo("10.0.0.5");
        assertThat(resolver.resolve(request("10.0.0.5", "not-an-ip"))).isEqualTo("10.0.0.5");
        assertThat(resolver.resolve(request("10.0.0.5", null))).isEqualTo("10.0.0.5");
    }

    @Test
    void invalidTrustedProxyConfigurationFailsFast() {
        assertThatThrownBy(() -> resolver("not-an-ip")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> resolver("10.0.0.0/33")).isInstanceOf(IllegalArgumentException.class);
    }

    private static ClientIpResolver resolver(String... trustedProxies) {
        return new ClientIpResolver(new ClientIpProperties(List.of(trustedProxies)));
    }

    private static MockHttpServletRequest request(String remoteAddr, String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) {
            request.addHeader("X-Forwarded-For", forwardedFor);
        }
        return request;
    }
}
