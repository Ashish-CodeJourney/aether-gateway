package com.aether.gateway.proxy.web;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    private static ClientIpResolver trusting(String... proxies) {
        return new ClientIpResolver(List.of(proxies));
    }

    @Test
    void withNoTrustedProxiesTheForwardedHeaderIsIgnored() {
        assertThat(trusting().resolve("198.51.100.7", "203.0.113.9")).isEqualTo("198.51.100.7");
    }

    @Test
    void aRequestFromAnUntrustedPeerCannotSpoofItsAddress() {
        assertThat(trusting("10.0.0.0/8").resolve("198.51.100.7", "203.0.113.9")).isEqualTo("198.51.100.7");
    }

    @Test
    void aRequestFromATrustedProxyUsesTheAddressItForwarded() {
        assertThat(trusting("10.0.0.0/8").resolve("10.0.0.5", "203.0.113.9")).isEqualTo("203.0.113.9");
    }

    @Test
    void theRightmostUntrustedHopIsTheClientSoAPrependedFakeIsIgnored() {
        assertThat(trusting("10.0.0.0/8").resolve("10.0.0.5", "1.2.3.4, 203.0.113.9, 10.0.0.7"))
                .isEqualTo("203.0.113.9");
    }

    @Test
    void whenEveryHopIsTrustedTheFirstOneIsTheClient() {
        assertThat(trusting("10.0.0.0/8").resolve("10.0.0.5", "10.1.1.1, 10.0.0.7")).isEqualTo("10.1.1.1");
    }

    @Test
    void aTrustedProxyThatSentNoHeaderIsItselfTheClient() {
        assertThat(trusting("10.0.0.0/8").resolve("10.0.0.5", null)).isEqualTo("10.0.0.5");
        assertThat(trusting("10.0.0.0/8").resolve("10.0.0.5", " ")).isEqualTo("10.0.0.5");
    }

    @Test
    void theStandardForwardedHeaderIsHonouredFromATrustedProxy() {
        assertThat(trusting("10.0.0.0/8").resolveForwarded("10.0.0.5", "for=1.2.3.4, for=203.0.113.9;proto=https, for=10.0.0.7"))
                .isEqualTo("203.0.113.9");
    }

    @Test
    void forwardedValuesMayBeQuotedWithPortsAndIpv6Brackets() {
        assertThat(trusting("10.0.0.0/8").resolveForwarded("10.0.0.5", "for=\"[2001:db8::1]:4711\""))
                .isEqualTo("2001:db8::1");
        assertThat(trusting("10.0.0.0/8").resolveForwarded("10.0.0.5", "proto=https;For=\"203.0.113.9:80\""))
                .isEqualTo("203.0.113.9");
    }

    @Test
    void theForwardedHeaderFromAnUntrustedPeerIsIgnored() {
        assertThat(trusting("10.0.0.0/8").resolveForwarded("198.51.100.7", "for=203.0.113.9")).isEqualTo("198.51.100.7");
    }
}
