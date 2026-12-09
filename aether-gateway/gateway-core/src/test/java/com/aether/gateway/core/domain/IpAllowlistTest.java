package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IpAllowlistTest {

    @Test
    void anEmptyAllowlistPermitsEveryAddress() {
        assertThat(IpAllowlist.of(List.of()).permits("203.0.113.9")).isTrue();
        assertThat(IpAllowlist.NONE.permits("unknown")).isTrue();
    }

    @Test
    void aSingleAddressPermitsOnlyThatAddress() {
        IpAllowlist allowlist = IpAllowlist.of(List.of("203.0.113.9"));

        assertThat(allowlist.permits("203.0.113.9")).isTrue();
        assertThat(allowlist.permits("203.0.113.10")).isFalse();
    }

    @Test
    void anIpv4CidrPermitsEveryAddressInsideTheBlock() {
        IpAllowlist allowlist = IpAllowlist.of(List.of("10.20.0.0/16"));

        assertThat(allowlist.permits("10.20.0.1")).isTrue();
        assertThat(allowlist.permits("10.20.255.254")).isTrue();
        assertThat(allowlist.permits("10.21.0.1")).isFalse();
    }

    @Test
    void anIpv6CidrPermitsEveryAddressInsideTheBlock() {
        IpAllowlist allowlist = IpAllowlist.of(List.of("2001:db8::/32"));

        assertThat(allowlist.permits("2001:db8:1::5")).isTrue();
        assertThat(allowlist.permits("2001:db9::1")).isFalse();
    }

    @Test
    void ipv4AndIpv6NeverMatchEachOther() {
        assertThat(IpAllowlist.of(List.of("0.0.0.0/0")).permits("::1")).isFalse();
    }

    @Test
    void anAddressThatCannotBeParsedIsRefusedByANonEmptyList() {
        IpAllowlist allowlist = IpAllowlist.of(List.of("0.0.0.0/0"));

        assertThat(allowlist.permits("unknown")).isFalse();
        assertThat(allowlist.permits("example.com")).isFalse();
    }

    @Test
    void theEntriesAreKeptInTheirCanonicalForm() {
        assertThat(IpAllowlist.of(List.of(" 10.0.0.0/8 ", "2001:db8::/32")).entries())
                .containsExactly("10.0.0.0/8", "2001:db8::/32");
    }

    @Test
    void anInvalidEntryIsRejectedWithItsValue() {
        assertThatThrownBy(() -> IpAllowlist.of(List.of("10.0.0.0/33")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("10.0.0.0/33");
        assertThatThrownBy(() -> IpAllowlist.of(List.of("not-an-ip")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not-an-ip");
        assertThatThrownBy(() -> IpAllowlist.of(List.of("example.com")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("example.com");
    }
}
