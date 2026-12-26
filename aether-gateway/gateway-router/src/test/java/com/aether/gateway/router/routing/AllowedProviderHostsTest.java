package com.aether.gateway.router.routing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AllowedProviderHostsTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", " , ,"})
    void anUnsetOrBlankSettingAllowsNothing(String setting) throws UnknownHostException {
        AllowedProviderHosts allowed = AllowedProviderHosts.parse(setting);

        assertThat(allowed.trustsName("localhost")).isFalse();
        assertThat(allowed.permits(InetAddress.getByName("127.0.0.1"))).isFalse();
        assertThat(allowed.permits(InetAddress.getByName("8.8.8.8"))).isFalse();
    }

    @Test
    void namesAddressesAndRangesAreReadFromOneCommaSeparatedSetting() throws UnknownHostException {
        AllowedProviderHosts allowed = AllowedProviderHosts.parse("ollama, 10.0.0.5 ,192.168.0.0/16,fd00::/8");

        assertThat(allowed.trustsName("ollama")).isTrue();
        assertThat(allowed.trustsName("10.0.0.5")).isFalse();
        assertThat(allowed.permits(InetAddress.getByName("10.0.0.5"))).isTrue();
        assertThat(allowed.permits(InetAddress.getByName("192.168.44.1"))).isTrue();
        assertThat(allowed.permits(InetAddress.getByName("fd12:3456::1"))).isTrue();
        assertThat(allowed.permits(InetAddress.getByName("172.16.0.1"))).isFalse();
    }

    @Test
    void aListOfEntriesIsReadTheSameWayAsTheCommaSeparatedSetting() throws UnknownHostException {
        AllowedProviderHosts allowed = AllowedProviderHosts.of(List.of("Ollama", "10.0.0.0/8"));

        assertThat(allowed.trustsName("ollama")).isTrue();
        assertThat(allowed.permits(InetAddress.getByName("10.9.9.9"))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://ollama:11434", "ollama:11434", "10.0.0.0/33", "10.0.0", "10/8", "bad host", "*.internal", "ollama/", "my_ollama"})
    void anEntryThatIsNotAHostNameAddressOrRangeIsRejectedWithItsValueAndTheSettingName(String entry) {
        assertThatThrownBy(() -> AllowedProviderHosts.parse("ollama," + entry))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(entry)
                .hasMessageContaining("aether.security.allowed-provider-hosts");
    }
}
