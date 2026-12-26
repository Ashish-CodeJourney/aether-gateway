package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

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
    void anAddressOutsideTheIpv4RangeIsNotAnAddress() {
        IpAllowlist allowlist = IpAllowlist.of(List.of("0.0.0.0/0"));

        assertThat(List.of("256.1.1.1", "1.2.3.4.5", "1.2.3.", "1..2", "4294967296", "0x7f.0.0.1",
                "1.2.3.4:80", "[1.2.3.4]", "0000000000000001"))
                .noneMatch(allowlist::permits);
    }

    @Test
    void theShortIpv4FormsAreReadTheWayTheJdkReadsThem() {
        IpAllowlist allowlist = IpAllowlist.of(List.of("10.0.0.1", "10.1.1.2"));

        assertThat(List.of("10.1", "167772161", "010.000.000.001", "10.1.258"))
                .allMatch(allowlist::permits);
        assertThat(allowlist.permits("10.2")).isFalse();
    }

    @Test
    void anIpv4MappedIpv6AddressMatchesItsIpv4Block() {
        IpAllowlist allowlist = IpAllowlist.of(List.of("10.0.0.0/8"));

        assertThat(allowlist.permits("::ffff:10.1.2.3")).isTrue();
        assertThat(allowlist.permits("::ffff:11.1.2.3")).isFalse();
    }

    @Test
    void ipv6AddressesAreReadInEveryFormTheJdkAccepts() {
        IpAllowlist allowlist = IpAllowlist.of(List.of("2001:db8::/32"));

        assertThat(List.of("[2001:db8::1]", "2001:DB8:0:0:0:0:0:1", "2001:db8::1%1", "2001:db8::10.0.0.1"))
                .allMatch(allowlist::permits);
        assertThat(List.of("2001:db8::1::", "2001:db8:::1", "[2001:db8::1", "2001:db8::1]", "g001:db8::1",
                "example.com:80", "2001:db8::1/64"))
                .noneMatch(allowlist::permits);
    }

    @Test
    void aTextThatIsNotAnAddressIsNeverLookedUpAsAHostName() {
        IpAllowlist allowlist = IpAllowlist.of(List.of("0.0.0.0/0", "::/0"));
        List<String> hostNames = List.of("never-looked-up.example.invalid", "999.888.777.666", "1.2.3.4.5.6",
                "cafe.invalid", "beef", "never-looked-up.example.invalid:443");

        assertThat(hostNames).noneMatch(allowlist::permits);
        assertThatThrownBy(() -> IpAllowlist.of(hostNames)).isInstanceOf(IllegalArgumentException.class);
        assertThat(RecordingResolverProvider.lookedUpHosts()).doesNotContainAnyElementsOf(hostNames);
    }

    @Test
    void theRecordingResolverSeesARealHostNameLookup() {
        catchThrowable(() -> InetAddress.getByName("recorded-control.example.invalid"));

        assertThat(RecordingResolverProvider.lookedUpHosts()).contains("recorded-control.example.invalid");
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
